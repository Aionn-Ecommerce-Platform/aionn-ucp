package com.aionn.ucp.application.oauth;

import com.aionn.ucp.application.port.out.UcpOAuthClientPort;
import com.aionn.ucp.application.port.out.UcpOAuthClientPort.NewOAuthClient;
import com.aionn.ucp.application.port.out.UcpOAuthClientPort.OAuthClient;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.net.URI;
import java.net.URISyntaxException;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Deque;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Dynamic Client Registration (RFC 7591) for MCP / identity-linking clients.
 *
 * <p>Any MCP client (Gemini, ChatGPT, Claude, a CLI agent…) can register itself without an
 * administrator pre-provisioning credentials: it posts its redirect URIs and metadata, receives
 * a {@code client_id} (plus a one-time {@code client_secret} for confidential clients) and then
 * runs the normal Authorization Code + PKCE flow. The customer still has to sign in and approve
 * the consent screen, which is the control that protects their account.
 *
 * <p>Registration is hardened for a public endpoint: redirect URIs must be HTTPS (HTTP is only
 * accepted for loopback callbacks of native clients), must not carry fragments or user info,
 * and the number of redirect URIs / metadata size is bounded. Confidential secrets are stored
 * only as SHA-256 hashes. A dynamically registered client is its own platform namespace
 * ({@code platform_id = client_id}), so its identity links are isolated from other clients.
 */
@Slf4j
@Service
public class UcpOAuthClientRegistrationService {

    public static final String CLIENT_ID_PREFIX = "ucpdcr_";
    public static final String CLIENT_SECRET_PREFIX = "ucpcs_";

    private static final String DEFAULT_CLIENT_NAME = "MCP client";
    private static final int MAX_REDIRECT_URIS = 10;
    private static final int MAX_CLIENT_NAME_LENGTH = 120;
    private static final int MAX_REDIRECT_URI_LENGTH = 1000;
    /** Admission control for the anonymous registration endpoint. */
    static final int MAX_REGISTRATIONS_PER_HOUR = 100;
    static final int MAX_DYNAMIC_CLIENTS = 2000;
    private static final int MAX_RATE_LIMIT_KEYS = 10_000;

    private static final Set<String> AUTH_METHODS = Set.of(
            UcpOAuthClientPort.AUTH_NONE,
            UcpOAuthClientPort.AUTH_CLIENT_SECRET_BASIC,
            UcpOAuthClientPort.AUTH_CLIENT_SECRET_POST);
    private static final Set<String> GRANT_TYPES = Set.of("authorization_code", "refresh_token");
    private static final Set<String> LOOPBACK_HOSTS = Set.of("127.0.0.1", "[::1]", "::1", "localhost");

    private final UcpOAuthClientPort clientPort;
    private final Clock clock;
    private final SecureRandom random = new SecureRandom();
    private final Map<String, Deque<Instant>> registrationWindows = new ConcurrentHashMap<>();

    public UcpOAuthClientRegistrationService(UcpOAuthClientPort clientPort, Clock clock) {
        this.clientPort = clientPort;
        this.clock = clock != null ? clock : Clock.systemUTC();
    }

    /** Registration answer returned once to the client; the raw secret is never stored. */
    public record RegisteredClient(
            String clientId,
            String clientSecret,
            String clientName,
            String platformId,
            List<String> redirectUris,
            List<String> grantTypes,
            List<String> responseTypes,
            String tokenEndpointAuthMethod,
            String scope,
            Instant issuedAt) {

        public boolean isPublic() {
            return clientSecret == null;
        }
    }

    /**
     * Validates the RFC 7591 client metadata and persists the new client.
     *
     * @throws UcpOAuthException with {@code invalid_redirect_uri} or {@code invalid_client_metadata}
     */
    public RegisteredClient register(Map<String, Object> metadata) {
        return register(metadata, "default");
    }

    /**
     * Validates the RFC 7591 client metadata, applies admission control and persists the new client.
     *
     * @param callerKey opaque caller identifier (for example the remote address) used for rate limiting
     */
    public RegisteredClient register(Map<String, Object> metadata, String callerKey) {
        if (metadata == null) {
            throw invalidMetadata("A JSON object describing the client is required");
        }
        enforceRegistrationLimits(callerKey);
        List<String> redirectUris = parseRedirectUris(metadata.get("redirect_uris"));
        String authMethod = parseAuthMethod(metadata.get("token_endpoint_auth_method"));
        List<String> grantTypes = parseGrantTypes(metadata.get("grant_types"));
        List<String> responseTypes = parseResponseTypes(metadata.get("response_types"));
        List<String> allowedScopes = parseScopes(metadata.get("scope"));
        String clientName = parseClientName(metadata.get("client_name"));

        String clientId = nextClientId();
        String rawSecret = UcpOAuthClientPort.AUTH_NONE.equals(authMethod)
                ? null
                : randomToken(CLIENT_SECRET_PREFIX);
        String secretHash = rawSecret != null ? UcpOAuthApplicationService.sha256(rawSecret) : null;
        Instant now = clock.instant();

        clientPort.registerClient(new NewOAuthClient(clientId, clientName, clientId, secretHash, authMethod,
                redirectUris, allowedScopes, now));

        String scope = allowedScopes.isEmpty()
                ? String.join(" ", UcpOAuthScopes.supported())
                : String.join(" ", allowedScopes);
        log.info("Dynamic OAuth client registered: id='{}' name='{}' auth_method={} redirect_hosts={} scopes={}",
                clientId, clientName, authMethod,
                redirectUris.stream().map(UcpOAuthClientRegistrationService::hostOf).toList(),
                allowedScopes.isEmpty() ? "all supported" : allowedScopes);
        return new RegisteredClient(clientId, rawSecret, clientName, clientId, redirectUris, grantTypes,
                responseTypes, authMethod, scope, now);
    }

    // ------------------------------------------------------- admission control

    private void enforceRegistrationLimits(String callerKey) {
        Instant now = clock.instant();
        if (clientPort.countDynamicClients() >= MAX_DYNAMIC_CLIENTS) {
            throw new UcpOAuthException("temporarily_unavailable",
                    "Dynamic client registration capacity reached; try again later", 429, false);
        }
        if (registrationWindows.size() > MAX_RATE_LIMIT_KEYS) {
            registrationWindows.clear();
        }
        String key = callerKey == null || callerKey.isBlank() ? "unknown" : callerKey;
        Deque<Instant> window = registrationWindows.computeIfAbsent(key, k -> new ArrayDeque<>());
        Instant cutoff = now.minus(Duration.ofHours(1));
        synchronized (window) {
            while (!window.isEmpty() && !window.peekFirst().isAfter(cutoff)) {
                window.pollFirst();
            }
            if (window.size() >= MAX_REGISTRATIONS_PER_HOUR) {
                throw new UcpOAuthException("temporarily_unavailable",
                        "Too many client registrations; try again later", 429, false);
            }
            window.addLast(now);
        }
    }

    // ------------------------------------------------------------ validation

    private static List<String> parseRedirectUris(Object raw) {
        if (!(raw instanceof List<?> list)) {
            throw invalidRedirect("redirect_uris must be a non-empty array of absolute URIs");
        }
        if (list.isEmpty()) {
            throw invalidRedirect("At least one redirect_uri is required");
        }
        if (list.size() > MAX_REDIRECT_URIS) {
            throw invalidRedirect("At most " + MAX_REDIRECT_URIS + " redirect_uris are allowed");
        }
        Set<String> out = new LinkedHashSet<>();
        for (Object entry : list) {
            if (!(entry instanceof String text) || text.isBlank()) {
                throw invalidRedirect("redirect_uris must contain only non-empty strings");
            }
            String uri = text.trim();
            validateRedirectUri(uri);
            out.add(uri);
        }
        return List.copyOf(out);
    }

    static void validateRedirectUri(String value) {
        if (value.length() > MAX_REDIRECT_URI_LENGTH) {
            throw invalidRedirect("redirect_uri is too long");
        }
        URI uri;
        try {
            uri = new URI(value);
        } catch (URISyntaxException ex) {
            throw invalidRedirect("redirect_uri is not a valid URI");
        }
        if (!uri.isAbsolute() || uri.getRawAuthority() == null || uri.getHost() == null) {
            throw invalidRedirect("redirect_uri must be an absolute URI with a host");
        }
        if (uri.getRawFragment() != null) {
            throw invalidRedirect("redirect_uri must not contain a fragment");
        }
        if (uri.getRawUserInfo() != null) {
            throw invalidRedirect("redirect_uri must not contain user info");
        }
        String scheme = uri.getScheme().toLowerCase(Locale.ROOT);
        if ("https".equals(scheme)) {
            return;
        }
        String host = uri.getHost().toLowerCase(Locale.ROOT);
        if ("http".equals(scheme) && LOOPBACK_HOSTS.contains(host)) {
            return;
        }
        throw invalidRedirect("redirect_uri must use https (http is only allowed for loopback addresses)");
    }

    private static String parseAuthMethod(Object raw) {
        if (raw == null) {
            return UcpOAuthClientPort.AUTH_CLIENT_SECRET_BASIC;
        }
        if (!(raw instanceof String text) || !AUTH_METHODS.contains(text.trim())) {
            throw invalidMetadata("token_endpoint_auth_method must be one of: none, client_secret_basic, "
                    + "client_secret_post");
        }
        return text.trim();
    }

    private static List<String> parseGrantTypes(Object raw) {
        if (raw == null) {
            return List.of("authorization_code", "refresh_token");
        }
        List<String> requested = stringList(raw, "grant_types");
        if (requested.isEmpty()) {
            throw invalidMetadata("grant_types must not be empty");
        }
        for (String grant : requested) {
            if (!GRANT_TYPES.contains(grant)) {
                throw invalidMetadata("Unsupported grant type: " + grant);
            }
        }
        if (!requested.contains("authorization_code")) {
            throw invalidMetadata("grant_types must include authorization_code");
        }
        // The authorization code exchange always issues a refresh token, and the token endpoint
        // always accepts it; report the full set this server actually registers and enforces.
        return List.of("authorization_code", "refresh_token");
    }

    private static List<String> parseResponseTypes(Object raw) {
        if (raw == null) {
            return List.of("code");
        }
        List<String> requested = stringList(raw, "response_types");
        if (requested.isEmpty()) {
            throw invalidMetadata("response_types must not be empty");
        }
        Set<String> out = new LinkedHashSet<>();
        for (String type : requested) {
            if (!"code".equals(type)) {
                throw invalidMetadata("Unsupported response type: " + type);
            }
            out.add(type);
        }
        return List.copyOf(out);
    }

    private static List<String> parseScopes(Object raw) {
        String joined;
        if (raw == null) {
            return List.of();
        } else if (raw instanceof String text) {
            joined = text.trim();
        } else if (raw instanceof List<?> list) {
            // Some clients send scope as an array instead of the RFC 7591 space-delimited string.
            List<String> parts = new ArrayList<>();
            for (Object entry : list) {
                if (!(entry instanceof String text)) {
                    throw invalidMetadata("scope must be a space-delimited string");
                }
                parts.add(text);
            }
            joined = String.join(" ", parts).trim();
        } else {
            throw invalidMetadata("scope must be a space-delimited string");
        }
        if (joined.isEmpty()) {
            return List.of();
        }
        List<String> scopes = UcpOAuthScopes.parse(joined);
        for (String scope : scopes) {
            if (!UcpOAuthScopes.isSupported(scope)) {
                throw invalidMetadata("Unsupported scope: " + scope);
            }
        }
        return scopes;
    }

    private static String parseClientName(Object raw) {
        if (raw == null) {
            return DEFAULT_CLIENT_NAME;
        }
        if (!(raw instanceof String text)) {
            throw invalidMetadata("client_name must be a string");
        }
        String name = text.replaceAll("[\\s\\p{Cntrl}]+", " ").trim();
        if (name.isEmpty()) {
            return DEFAULT_CLIENT_NAME;
        }
        if (name.length() > MAX_CLIENT_NAME_LENGTH) {
            throw invalidMetadata("client_name must be at most " + MAX_CLIENT_NAME_LENGTH + " characters");
        }
        return name;
    }

    private static List<String> stringList(Object raw, String field) {
        if (!(raw instanceof List<?> list)) {
            throw invalidMetadata(field + " must be an array of strings");
        }
        List<String> out = new ArrayList<>();
        for (Object entry : list) {
            if (!(entry instanceof String text) || text.isBlank()) {
                throw invalidMetadata(field + " must contain only non-empty strings");
            }
            out.add(text.trim());
        }
        return out;
    }

    // --------------------------------------------------------------- helpers

    private String nextClientId() {
        for (int attempt = 0; attempt < 5; attempt++) {
            String candidate = randomToken(CLIENT_ID_PREFIX);
            if (clientPort.findClient(candidate).isEmpty()) {
                return candidate;
            }
        }
        throw new IllegalStateException("Could not allocate a unique OAuth client_id");
    }

    private String randomToken(String prefix) {
        byte[] bytes = new byte[24];
        random.nextBytes(bytes);
        return prefix + Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    private static String hostOf(String uri) {
        try {
            return new URI(uri).getHost();
        } catch (URISyntaxException ex) {
            return "?";
        }
    }

    private static UcpOAuthException invalidRedirect(String description) {
        return UcpOAuthException.badRequest("invalid_redirect_uri", description);
    }

    private static UcpOAuthException invalidMetadata(String description) {
        return UcpOAuthException.badRequest("invalid_client_metadata", description);
    }
}
