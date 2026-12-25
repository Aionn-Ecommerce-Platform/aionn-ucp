package com.aionn.ucp.infrastructure.profile;

import com.aionn.ucp.application.port.out.UcpPlatformProfilePort;
import com.aionn.ucp.infrastructure.config.UcpPolicyProperties;
import com.aionn.ucp.infrastructure.support.OutboundUrlGuard;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.InputStream;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import java.net.http.HttpClient;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

/**
 * Fetches platform profiles over HTTP with short timeouts, a size cap and the outbound URL guard,
 * and caches them (successes for five minutes, failures for thirty seconds) so a platform's
 * requests do not each pay for a profile download. Redirects are never followed (a redirect could
 * lead past the URL guard to an internal address), and the number of new downloads per minute is
 * capped so public traffic naming fresh profile URLs cannot use the adapter to fan out requests.
 */
@Slf4j
@Component
public class HttpUcpPlatformProfileClient implements UcpPlatformProfilePort {

    static final String ORDER_CAPABILITY = "dev.ucp.shopping.order";
    private static final int MAX_PROFILE_BYTES = 256 * 1024;
    private static final int MAX_CACHE_ENTRIES = 512;
    private static final Duration TTL_FOUND = Duration.ofMinutes(5);
    private static final Duration TTL_MISSING = Duration.ofSeconds(30);
    static final int MAX_NEW_LOADS_PER_MINUTE = 120;

    private final RestClient restClient;
    private final ObjectMapper objectMapper = new ObjectMapper();
    private final boolean allowPrivateHosts;
    private final Clock clock;
    private final Map<String, Cached> cache = new ConcurrentHashMap<>();
    private final AtomicLong loadWindowStart = new AtomicLong();
    private final AtomicInteger loadsInWindow = new AtomicInteger();

    private record Cached(Optional<PlatformProfile> profile, Instant expiresAt) {
    }

    @Autowired
    public HttpUcpPlatformProfileClient(Optional<UcpPolicyProperties> policy, Optional<Clock> clock) {
        this(buildClient(), policy.map(UcpPolicyProperties::allowPrivateCallbackHosts).orElse(false),
                clock.orElseGet(Clock::systemUTC));
    }

    HttpUcpPlatformProfileClient(RestClient restClient, boolean allowPrivateHosts, Clock clock) {
        this.restClient = restClient;
        this.allowPrivateHosts = allowPrivateHosts;
        this.clock = clock;
    }

    private static RestClient buildClient() {
        HttpClient httpClient = HttpClient.newBuilder()
                .followRedirects(HttpClient.Redirect.NEVER)
                .connectTimeout(Duration.ofSeconds(2))
                .build();
        JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(httpClient);
        factory.setReadTimeout(Duration.ofSeconds(3));
        return RestClient.builder().requestFactory(factory).build();
    }

    @Override
    public Optional<PlatformProfile> fetch(String profileUrl) {
        if (profileUrl == null || profileUrl.isBlank()) {
            return Optional.empty();
        }
        Instant now = clock.instant();
        Cached cached = cache.get(profileUrl);
        if (cached != null && cached.expiresAt().isAfter(now)) {
            return cached.profile();
        }
        if (!allowNewLoad(now)) {
            log.debug("Platform profile download budget exhausted for this minute; skipping {}", profileUrl);
            return Optional.empty();
        }
        Optional<PlatformProfile> profile = load(profileUrl);
        if (cache.size() >= MAX_CACHE_ENTRIES) {
            cache.clear();
        }
        cache.put(profileUrl, new Cached(profile, now.plus(profile.isPresent() ? TTL_FOUND : TTL_MISSING)));
        return profile;
    }

    /** Fixed-window cap on profile downloads; cached profiles are still served while it is spent. */
    private synchronized boolean allowNewLoad(Instant now) {
        long windowStart = loadWindowStart.get();
        if (now.getEpochSecond() - windowStart >= 60) {
            loadWindowStart.set(now.getEpochSecond());
            loadsInWindow.set(0);
        }
        return loadsInWindow.incrementAndGet() <= MAX_NEW_LOADS_PER_MINUTE;
    }

    private Optional<PlatformProfile> load(String profileUrl) {
        if (!OutboundUrlGuard.isSafe(profileUrl, allowPrivateHosts)) {
            log.debug("Not fetching platform profile from a prohibited destination: {}", profileUrl);
            return Optional.empty();
        }
        try {
            byte[] body = restClient.get()
                    .uri(profileUrl)
                    .accept(MediaType.APPLICATION_JSON)
                    .exchange((request, response) -> {
                        if (!response.getStatusCode().is2xxSuccessful()) {
                            return null;
                        }
                        try (InputStream in = response.getBody()) {
                            byte[] bytes = in.readNBytes(MAX_PROFILE_BYTES + 1);
                            return bytes.length > MAX_PROFILE_BYTES ? null : bytes;
                        }
                    });
            if (body == null) {
                return Optional.empty();
            }
            return parse(profileUrl, objectMapper.readTree(body));
        } catch (Exception ex) {
            log.debug("Platform profile {} could not be read: {}", profileUrl, ex.getMessage());
            return Optional.empty();
        }
    }

    static Optional<PlatformProfile> parse(String profileUrl, JsonNode root) {
        JsonNode ucp = root == null ? null : root.get("ucp");
        if (ucp == null || !ucp.isObject()) {
            return Optional.empty();
        }
        String version = text(ucp.get("version"));
        return Optional.of(new PlatformProfile(profileUrl, version, orderWebhookUrl(ucp.get("capabilities"))));
    }

    /** {@code capabilities} is keyed by name in 2026-08-25; older profiles list entries with a name. */
    private static String orderWebhookUrl(JsonNode capabilities) {
        if (capabilities == null) {
            return null;
        }
        JsonNode entries = capabilities.isObject() ? capabilities.get(ORDER_CAPABILITY) : capabilities;
        if (entries == null) {
            return null;
        }
        Iterable<JsonNode> list = entries.isArray() ? entries : java.util.List.of(entries);
        for (JsonNode entry : list) {
            if (capabilities.isArray() && !ORDER_CAPABILITY.equals(text(entry.get("name")))) {
                continue;
            }
            JsonNode config = entry.get("config");
            String url = config == null ? null : text(config.get("webhook_url"));
            if (url != null) {
                return url;
            }
        }
        return null;
    }

    private static String text(JsonNode node) {
        return node != null && node.isTextual() && !node.asText().isBlank() ? node.asText().trim() : null;
    }
}
