package com.aionn.ucp.infrastructure.webhook;

import com.aionn.ucp.application.port.out.UcpMetricsPort;
import com.aionn.ucp.application.port.out.UcpSigningPort;
import com.aionn.ucp.infrastructure.config.UcpPolicyProperties;
import com.aionn.ucp.infrastructure.support.OutboundUrlGuard;
import java.net.URI;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;

import com.aionn.ucp.application.port.out.UcpWebhookDispatcherPort;
import com.aionn.ucp.application.port.out.UcpWebhookEvent;
import com.aionn.ucp.infrastructure.config.UcpProperties;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.InvalidKeyException;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Duration;
import java.util.HexFormat;







@Slf4j
@Component
public class RestClientUcpWebhookDispatcher implements UcpWebhookDispatcherPort {

    static final String HEADER_SIGNATURE = "X-UCP-Signature";
    static final String HEADER_TIMESTAMP = "X-UCP-Timestamp";
    static final String HEADER_WEBHOOK_ID = "Webhook-Id";
    static final String HEADER_WEBHOOK_TIMESTAMP = "Webhook-Timestamp";
    static final String HEADER_UCP_AGENT = "UCP-Agent";
    private static final String HMAC_ALGORITHM = "HmacSHA256";
    private static final String SIGNATURE_SCHEME = "v1";

    private final RestClient restClient;
    private final UcpMetricsPort metricsPort;
    private final ObjectMapper objectMapper;
    private final Clock clock;
    private final byte[] signingSecret; // null when unsigned
    private final UcpSigningPort signingPort; // null when unsigned
    private final String businessProfileUrl; // null when the REST endpoint is not configured
    private final boolean allowPrivateHosts;

    public RestClientUcpWebhookDispatcher(
            Optional<RestClient.Builder> restClientBuilder,
            Optional<UcpMetricsPort> metricsPort,
            Optional<UcpProperties> properties,
            Optional<Clock> clock) {
        this(restClientBuilder, metricsPort, properties, clock, Optional.empty());
    }

    public RestClientUcpWebhookDispatcher(
            Optional<RestClient.Builder> restClientBuilder,
            Optional<UcpMetricsPort> metricsPort,
            Optional<UcpProperties> properties,
            Optional<Clock> clock,
            Optional<UcpSigningPort> signingPort) {
        this(restClientBuilder, metricsPort, properties, clock, signingPort, Optional.empty());
    }

    @Autowired
    public RestClientUcpWebhookDispatcher(
            Optional<RestClient.Builder> restClientBuilder,
            Optional<UcpMetricsPort> metricsPort,
            Optional<UcpProperties> properties,
            Optional<Clock> clock,
            Optional<UcpSigningPort> signingPort,
            Optional<UcpPolicyProperties> policy) {
        SimpleClientHttpRequestFactory requestFactory = new SimpleClientHttpRequestFactory();
        requestFactory.setConnectTimeout(Duration.ofSeconds(3));
        requestFactory.setReadTimeout(Duration.ofSeconds(5));

        RestClient.Builder builder = restClientBuilder.orElseGet(RestClient::builder);
        this.restClient = builder
                .requestFactory(requestFactory)
                .build();
        this.metricsPort = metricsPort.orElse(null);
        this.objectMapper = new ObjectMapper().findAndRegisterModules();
        this.clock = clock.orElseGet(Clock::systemUTC);
        this.signingSecret = resolveSecret(properties.map(UcpProperties::webhookSecret).orElse(null));
        this.signingPort = signingPort.orElse(null);
        this.businessProfileUrl = properties.map(UcpProperties::restEndpoint)
                .map(RestClientUcpWebhookDispatcher::profileUrlFor).orElse(null);
        this.allowPrivateHosts = policy.map(UcpPolicyProperties::allowPrivateCallbackHosts).orElse(false);
    }

    /** The business profile ({@code /.well-known/ucp}) on the origin that serves the REST API. */
    static String profileUrlFor(String restEndpoint) {
        if (restEndpoint == null || restEndpoint.isBlank()) {
            return null;
        }
        try {
            URI uri = URI.create(restEndpoint.trim());
            if (uri.getScheme() == null || uri.getRawAuthority() == null) {
                return null;
            }
            return uri.getScheme() + "://" + uri.getRawAuthority() + "/.well-known/ucp";
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }

    public RestClientUcpWebhookDispatcher(RestClient restClient) {
        this(restClient, null, null, Clock.systemUTC());
    }

    public RestClientUcpWebhookDispatcher(RestClient restClient,
            UcpMetricsPort metricsPort) {
        this(restClient, metricsPort, null, Clock.systemUTC());
    }

    public RestClientUcpWebhookDispatcher(RestClient restClient,
            UcpMetricsPort metricsPort,
            String webhookSecret, Clock clock) {
        this.restClient = restClient;
        this.metricsPort = metricsPort;
        this.objectMapper = new ObjectMapper().findAndRegisterModules();
        this.clock = clock != null ? clock : Clock.systemUTC();
        this.signingSecret = resolveSecret(webhookSecret);
        this.signingPort = null;
        this.businessProfileUrl = null;
        this.allowPrivateHosts = false;
    }

    private static byte[] resolveSecret(String secret) {
        return (secret != null && !secret.isBlank())
                ? secret.getBytes(StandardCharsets.UTF_8)
                : null;
    }

    @Override
    public boolean dispatch(String webhookUrl, UcpWebhookEvent event) {
        if (webhookUrl == null || webhookUrl.isBlank() || event == null) {
            log.warn("Skipping webhook dispatch due to missing URL or event payload");
            return false;
        }

        if (!OutboundUrlGuard.isSafe(webhookUrl, allowPrivateHosts)) {
            log.warn("Rejecting webhook dispatch to prohibited destination: {}", webhookUrl);
            return false;
        }

        try {
            log.info("Dispatching UCP webhook event '{}' for order '{}' to {}",
                    event.eventType(), event.orderId(), webhookUrl);

            // The body is the order entity itself (order.md Events: a full current-state snapshot,
            // never a delta). Serialize once: the signatures cover exactly the bytes on the wire.
            String body = objectMapper.writeValueAsString(event.data() != null ? event.data() : Map.of());
            // Webhook-Id and Webhook-Timestamp identify the event, so retries repeat them.
            String webhookTimestamp = String.valueOf(
                    (event.occurredAt() != null ? event.occurredAt() : clock.instant()).getEpochSecond());
            Map<String, String> eventHeaders = new LinkedHashMap<>();
            eventHeaders.put("Content-Type", MediaType.APPLICATION_JSON_VALUE);
            if (businessProfileUrl != null) {
                eventHeaders.put(HEADER_UCP_AGENT, "profile=\"" + businessProfileUrl + "\"");
            }
            eventHeaders.put(HEADER_WEBHOOK_ID, event.eventId());
            eventHeaders.put(HEADER_WEBHOOK_TIMESTAMP, webhookTimestamp);

            var requestSpec = restClient.post()
                    .uri(webhookUrl)
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(body);
            // The request spec is a mutable builder: header() adds to it in place.
            for (Map.Entry<String, String> header : eventHeaders.entrySet()) {
                if (!"Content-Type".equals(header.getKey())) {
                    requestSpec.header(header.getKey(), header.getValue());
                }
            }

            if (signingSecret != null) {
                long timestamp = clock.instant().getEpochSecond();
                String signature = sign(timestamp, body);
                requestSpec.header(HEADER_TIMESTAMP, String.valueOf(timestamp));
                requestSpec.header(HEADER_SIGNATURE, "t=" + timestamp + "," + SIGNATURE_SCHEME + "=" + signature);
            }
            if (signingPort != null) {
                // RFC 9421 signature over the body digest and the event headers, so platforms can
                // verify it against the signing keys published in the business profile.
                URI target = URI.create(webhookUrl);
                String authority = target.getPort() == -1
                        ? target.getHost()
                        : target.getHost() + ":" + target.getPort();
                String path = target.getRawPath() == null || target.getRawPath().isEmpty()
                        ? "/"
                        : target.getRawPath();
                signingPort.signRequest("POST", authority, path, body.getBytes(StandardCharsets.UTF_8), eventHeaders)
                        .forEach(requestSpec::header);
            }

            var response = requestSpec.retrieve().toBodilessEntity();

            boolean success = response.getStatusCode().is2xxSuccessful();
            if (metricsPort != null) {
                metricsPort.recordWebhookDispatch(event.eventType(), success);
            }
            if (success) {
                log.debug("Successfully delivered UCP webhook event '{}' to {}", event.eventId(), webhookUrl);
            } else {
                log.warn("Webhook endpoint returned status {} for event '{}'", response.getStatusCode(),
                        event.eventId());
            }
            return success;
        } catch (Exception e) {
            log.warn("Failed to deliver UCP webhook event '{}' to {}: {}",
                    event.eventId(), webhookUrl, e.getMessage());
            if (metricsPort != null) {
                metricsPort.recordWebhookDispatch(event.eventType(), false);
            }
            return false;
        }
    }

    static boolean isSafeWebhookUrl(String webhookUrl) {
        return OutboundUrlGuard.isSafe(webhookUrl, false);
    }

    private String sign(long timestamp, String body) {
        try {
            Mac mac = Mac.getInstance(HMAC_ALGORITHM);
            mac.init(new SecretKeySpec(signingSecret, HMAC_ALGORITHM));
            byte[] digest = mac.doFinal((timestamp + "." + body).getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException | InvalidKeyException e) {
            // HmacSHA256 is a JDK-required algorithm; a null/empty key was filtered
            // at construction. Reaching here is a programming error.
            throw new IllegalStateException("Cannot sign UCP webhook payload", e);
        }
    }
}
