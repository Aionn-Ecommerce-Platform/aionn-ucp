package com.aionn.ucp.application.oauth;

import com.aionn.ucp.adapter.rest.dto.identity.UcpIdentityModels.UcpIdentityLinkRequest;
import com.aionn.ucp.adapter.rest.dto.identity.UcpIdentityModels.UcpIdentityLinkResponse;
import com.aionn.ucp.application.port.out.UcpIdentityLinkPort;
import com.aionn.ucp.application.port.out.UcpOAuthClientPort;
import com.aionn.ucp.application.port.out.UcpOAuthClientPort.OAuthClient;
import com.aionn.ucp.application.port.out.UcpOAuthStorePort;
import com.aionn.ucp.application.port.out.UcpOAuthStorePort.AuthorizationCode;
import com.aionn.ucp.application.port.out.UcpOAuthStorePort.TokenRecord;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.net.URI;
import java.net.URISyntaxException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Authorization server for the UCP identity-linking capability: OAuth 2.0 Authorization Code
 * flow with mandatory PKCE (S256), RFC 9207 {@code iss} in authorization responses, opaque
 * bearer tokens and RFC 7009 revocation.
 *
 * Each successful code redemption creates (or re-activates) an identity link between the
 * platform and the customer. Tokens are bound to that link: revoking the link — from the
 * customer's account page, by the platform, or by revoking the refresh token — invalidates
 * every token issued under it.
 */
@Slf4j
@Service
public class UcpOAuthApplicationService {

    public static final String ACCESS_TOKEN_PREFIX = "ucpat_";
    public static final String REFRESH_TOKEN_PREFIX = "ucprt_";
    public static final String LINK_TYPE_OAUTH = "oauth";

    private static final Pattern PKCE_VERIFIER = Pattern.compile("^[A-Za-z0-9\\-._~]{43,128}$");
    private static final Pattern PKCE_CHALLENGE = Pattern.compile("^[A-Za-z0-9\\-_]{43}$");
    private static final int MAX_STATE_LENGTH = 4096;

    private final UcpOAuthClientPort clientPort;
    private final UcpOAuthStorePort storePort;
    private final UcpIdentityLinkPort identityLinkPort;
    private final UcpOAuthSettings settings;
    private final Clock clock;
    private final SecureRandom random = new SecureRandom();

    public UcpOAuthApplicationService(UcpOAuthClientPort clientPort, UcpOAuthStorePort storePort,
            UcpIdentityLinkPort identityLinkPort, UcpOAuthSettings settings, Clock clock) {
        this.clientPort = clientPort;
        this.storePort = storePort;
        this.identityLinkPort = identityLinkPort;
        this.settings = settings;
        this.clock = clock != null ? clock : Clock.systemUTC();
    }

    // ---------------------------------------------------------------- models

    public record AuthorizeRequest(
            String responseType,
            String clientId,
            String redirectUri,
            String scope,
            String state,
            String codeChallenge,
            String codeChallengeMethod) {
    }

    public record ValidatedAuthorization(OAuthClient client, String redirectUri, List<String> scopes,
            String state, String codeChallenge) {
    }

    public record ConsentInfo(String clientId, String clientName, List<UcpOAuthScopes.ScopeDefinition> scopes) {
    }

    /** Client credentials as presented at the token or revocation endpoint. */
    public record ClientCredentials(String clientId, String clientSecret) {
    }

    public record TokenResponse(String accessToken, long expiresIn, String refreshToken, String scope) {
    }

    /** Result of validating a bearer access token on a resource request. */
    public record AccessGrant(String customerId, String clientId, String platformId, String linkId,
            List<String> scopes, Set<String> permissions) {
    }

    // ------------------------------------------------- authorization endpoint

    /**
     * Validates an authorization request. Errors about the client or redirect URI are thrown
     * as non-redirectable; every other problem is thrown as redirectable.
     */
    public ValidatedAuthorization validate(AuthorizeRequest req) {
        if (isBlank(req.clientId())) {
            throw UcpOAuthException.badRequest("invalid_request", "client_id is required");
        }
        OAuthClient client = clientPort.findClient(req.clientId())
                .orElseThrow(() -> UcpOAuthException.badRequest("invalid_client", "Unknown client_id"));
        if (isBlank(req.redirectUri()) || client.redirectUris().stream()
                .noneMatch(registered -> redirectMatches(registered, req.redirectUri()))) {
            throw UcpOAuthException.badRequest("invalid_request",
                    "redirect_uri is not registered for this client");
        }
        if (req.state() != null && req.state().length() > MAX_STATE_LENGTH) {
            throw UcpOAuthException.redirectable("invalid_request", "state is too long");
        }
        if (!"code".equals(req.responseType())) {
            throw UcpOAuthException.redirectable("unsupported_response_type",
                    "Only response_type=code is supported");
        }
        if (isBlank(req.codeChallenge()) || !"S256".equals(req.codeChallengeMethod())) {
            throw UcpOAuthException.redirectable("invalid_request",
                    "PKCE is required: send code_challenge with code_challenge_method=S256");
        }
        if (!PKCE_CHALLENGE.matcher(req.codeChallenge()).matches()) {
            throw UcpOAuthException.redirectable("invalid_request", "code_challenge is malformed");
        }
        List<String> scopes = UcpOAuthScopes.parse(req.scope());
        if (scopes.isEmpty()) {
            // Some MCP clients (notably Gemini/Google) omit scope and expect the full set
            // advertised by scopes_supported. Grant everything the client is allowed.
            scopes = defaultScopesFor(client);
            if (scopes.isEmpty()) {
                throw UcpOAuthException.redirectable("invalid_scope", "Scope not available for this client");
            }
        }
        for (String scope : scopes) {
            if (!UcpOAuthScopes.isSupported(scope) || !clientAllows(client, scope)) {
                throw UcpOAuthException.redirectable("invalid_scope", "Scope not available: " + scope);
            }
        }
        return new ValidatedAuthorization(client, req.redirectUri(), scopes, req.state(), req.codeChallenge());
    }

    /** Redirect from the authorization endpoint to the storefront consent screen. */
    public String consentRedirect(Map<String, String> originalQuery) {
        return appendQuery(settings.consentUrl(), originalQuery);
    }

    /** Redirect that reports a redirectable authorization error back to the client. */
    public String errorRedirect(String redirectUri, String error, String description, String state) {
        Map<String, String> params = new LinkedHashMap<>();
        params.put("error", error);
        if (description != null) {
            params.put("error_description", description);
        }
        if (state != null) {
            params.put("state", state);
        }
        params.put("iss", settings.issuer());
        return appendQuery(redirectUri, params);
    }

    public ConsentInfo consentInfo(AuthorizeRequest req) {
        ValidatedAuthorization v = validate(req);
        List<UcpOAuthScopes.ScopeDefinition> defs = v.scopes().stream().map(UcpOAuthScopes::definition).toList();
        return new ConsentInfo(v.client().clientId(), v.client().clientName(), defs);
    }

    /**
     * Records the signed-in customer's decision and returns where to send the browser: the
     * client's redirect URI carrying either {@code code, state, iss} or {@code error=access_denied}.
     */
    public String decide(AuthorizeRequest req, String customerId, boolean approve) {
        ValidatedAuthorization v;
        try {
            v = validate(req);
        } catch (UcpOAuthException ex) {
            if (ex.isRedirectable()) {
                return errorRedirect(req.redirectUri(), ex.getError(), ex.getMessage(), req.state());
            }
            throw ex;
        }
        if (!approve) {
            log.info("Customer denied OAuth consent for client '{}'", v.client().clientId());
            return errorRedirect(v.redirectUri(), "access_denied", "The user denied the request", v.state());
        }
        if (isBlank(customerId)) {
            throw UcpOAuthException.badRequest("access_denied", "A signed-in customer is required");
        }
        String code = randomToken("");
        Instant now = clock.instant();
        storePort.saveCode(new AuthorizationCode(sha256(code), v.client().clientId(), customerId,
                v.redirectUri(), v.scopes(), v.codeChallenge(), now.plus(settings.codeTtl())));
        Map<String, String> params = new LinkedHashMap<>();
        params.put("code", code);
        if (v.state() != null) {
            params.put("state", v.state());
        }
        params.put("iss", settings.issuer());
        log.info("Issued authorization code to client '{}' for customer '{}' scopes {}",
                v.client().clientId(), customerId, v.scopes());
        return appendQuery(v.redirectUri(), params);
    }

    // --------------------------------------------------------- token endpoint

    public TokenResponse token(ClientCredentials credentials, Map<String, String> form) {
        OAuthClient client = authenticateClient(credentials);
        String grantType = form.get("grant_type");
        if ("authorization_code".equals(grantType)) {
            return redeemCode(client, form);
        }
        if ("refresh_token".equals(grantType)) {
            return refresh(client, form);
        }
        throw UcpOAuthException.badRequest("unsupported_grant_type",
                "Supported grant types: authorization_code, refresh_token");
    }

    private TokenResponse redeemCode(OAuthClient client, Map<String, String> form) {
        String code = form.get("code");
        String redirectUri = form.get("redirect_uri");
        String verifier = form.get("code_verifier");
        if (isBlank(code) || isBlank(redirectUri)) {
            throw UcpOAuthException.badRequest("invalid_request", "code and redirect_uri are required");
        }
        if (isBlank(verifier) || !PKCE_VERIFIER.matcher(verifier).matches()) {
            throw UcpOAuthException.badRequest("invalid_grant", "A valid code_verifier is required");
        }
        Instant now = clock.instant();
        AuthorizationCode stored = storePort.consumeCode(sha256(code), now)
                .orElseThrow(() -> UcpOAuthException.badRequest("invalid_grant",
                        "Authorization code is invalid or already used"));
        if (!stored.clientId().equals(client.clientId())) {
            throw UcpOAuthException.badRequest("invalid_grant", "Authorization code was issued to another client");
        }
        if (!stored.expiresAt().isAfter(now)) {
            throw UcpOAuthException.badRequest("invalid_grant", "Authorization code has expired");
        }
        if (!stored.redirectUri().equals(redirectUri)) {
            throw UcpOAuthException.badRequest("invalid_grant", "redirect_uri does not match the authorization request");
        }
        if (!MessageDigest.isEqual(s256(verifier).getBytes(StandardCharsets.US_ASCII),
                stored.codeChallenge().getBytes(StandardCharsets.US_ASCII))) {
            throw UcpOAuthException.badRequest("invalid_grant", "PKCE verification failed");
        }

        UcpIdentityLinkResponse link = activateLink(client, stored.customerId(), stored.scopes());
        String refresh = randomToken(REFRESH_TOKEN_PREFIX);
        storePort.saveToken(new TokenRecord(sha256(refresh), UcpOAuthStorePort.TYPE_REFRESH, client.clientId(),
                stored.customerId(), link.linkId(), stored.scopes(), null, now,
                now.plus(settings.refreshTokenTtl()), null));
        String access = issueAccessToken(client, stored.customerId(), link.linkId(), stored.scopes(),
                sha256(refresh), now);
        log.info("Linked customer '{}' to platform '{}' via OAuth client '{}'",
                stored.customerId(), client.platformId(), client.clientId());
        return new TokenResponse(access, settings.accessTokenTtl().toSeconds(), refresh,
                String.join(" ", stored.scopes()));
    }

    private TokenResponse refresh(OAuthClient client, Map<String, String> form) {
        String raw = form.get("refresh_token");
        if (isBlank(raw)) {
            throw UcpOAuthException.badRequest("invalid_request", "refresh_token is required");
        }
        Instant now = clock.instant();
        TokenRecord refresh = storePort.findToken(sha256(raw))
                .filter(t -> UcpOAuthStorePort.TYPE_REFRESH.equals(t.tokenType()))
                .filter(t -> t.clientId().equals(client.clientId()))
                .filter(t -> t.isActive(now))
                .filter(t -> linkIsActive(t.linkId(), now))
                .orElseThrow(() -> UcpOAuthException.badRequest("invalid_grant",
                        "Refresh token is invalid, expired or revoked"));
        List<String> scopes = refresh.scopes();
        List<String> requested = UcpOAuthScopes.parse(form.get("scope"));
        if (!requested.isEmpty()) {
            if (!scopes.containsAll(requested)) {
                throw UcpOAuthException.badRequest("invalid_scope", "Requested scope exceeds the original grant");
            }
            scopes = requested;
        }
        String access = issueAccessToken(client, refresh.customerId(), refresh.linkId(), scopes,
                refresh.tokenHash(), now);
        return new TokenResponse(access, settings.accessTokenTtl().toSeconds(), null, String.join(" ", scopes));
    }

    // ---------------------------------------------------- revocation endpoint

    /**
     * RFC 7009 revocation. Unknown tokens and tokens of other clients are ignored (the endpoint
     * still answers 200). Revoking a refresh token unlinks the account: the identity link and
     * every token issued under it are revoked.
     */
    public void revoke(ClientCredentials credentials, String token) {
        OAuthClient client = authenticateClient(credentials);
        if (isBlank(token)) {
            throw UcpOAuthException.badRequest("invalid_request", "token is required");
        }
        Optional<TokenRecord> found = storePort.findToken(sha256(token))
                .filter(t -> t.clientId().equals(client.clientId()));
        if (found.isEmpty()) {
            return;
        }
        TokenRecord record = found.get();
        Instant now = clock.instant();
        boolean currentGrant = record.isActive(now);
        storePort.revokeToken(record.tokenHash(), now);
        // Only a live refresh token may end its grant. Retries with an already revoked or
        // expired credential (for example after the customer re-linked) are acknowledged
        // without touching the replacement grant.
        if (currentGrant && UcpOAuthStorePort.TYPE_REFRESH.equals(record.tokenType())) {
            identityLinkPort.findByLinkId(record.linkId()).ifPresent(link -> {
                identityLinkPort.revokeLink(link.platformId(), link.platformSubject());
                storePort.revokeByLink(link.linkId(), now);
            });
            log.info("Client '{}' revoked its refresh token; identity link {} revoked",
                    client.clientId(), record.linkId());
        }
    }

    // ------------------------------------------------------ resource requests

    /** Validates a bearer access token presented to a UCP endpoint. */
    public Optional<AccessGrant> authenticate(String rawToken) {
        if (rawToken == null || !rawToken.startsWith(ACCESS_TOKEN_PREFIX)) {
            return Optional.empty();
        }
        Instant now = clock.instant();
        return storePort.findToken(sha256(rawToken))
                .filter(t -> UcpOAuthStorePort.TYPE_ACCESS.equals(t.tokenType()))
                .filter(t -> t.isActive(now))
                .filter(t -> parentRefreshIsActive(t, now))
                .flatMap(t -> clientPort.findClient(t.clientId())
                        .filter(client -> linkIsActive(t.linkId(), now))
                        .map(client -> new AccessGrant(t.customerId(), client.clientId(), client.platformId(),
                                t.linkId(), t.scopes(), UcpOAuthScopes.permissionsFor(t.scopes()))));
    }

    public UcpOAuthSettings settings() {
        return settings;
    }

    // ---------------------------------------------------------------- helpers

    private OAuthClient authenticateClient(ClientCredentials credentials) {
        if (credentials == null || isBlank(credentials.clientId())) {
            throw UcpOAuthException.invalidClient("Client authentication is required");
        }
        OAuthClient client = clientPort.findClient(credentials.clientId())
                .orElseThrow(() -> UcpOAuthException.invalidClient("Unknown client"));
        if (client.isPublic()) {
            if (!isBlank(credentials.clientSecret())) {
                throw UcpOAuthException.invalidClient("Public clients must not send a client_secret");
            }
            return client;
        }
        if (isBlank(credentials.clientSecret()) || !MessageDigest.isEqual(
                sha256(credentials.clientSecret()).getBytes(StandardCharsets.US_ASCII),
                client.clientSecretSha256().toLowerCase().getBytes(StandardCharsets.US_ASCII))) {
            throw UcpOAuthException.invalidClient("Client authentication failed");
        }
        return client;
    }

    private UcpIdentityLinkResponse activateLink(OAuthClient client, String customerId, List<String> scopes) {
        String subject = "oauth_" + client.clientId() + "_" + customerId;
        Instant now = clock.instant();
        Optional<UcpIdentityLinkResponse> existing =
                identityLinkPort.findByPlatformAndSubject(client.platformId(), subject);
        if (existing.isPresent()) {
            if (!existing.get().customerId().equals(customerId)) {
                // Same ownership rule as the legacy linking service: a platform subject bound
                // to one customer must never be reassigned to another through OAuth.
                throw UcpOAuthException.badRequest("invalid_grant",
                        "This identity is already linked to another customer account");
            }
            // Every new authorization starts a new grant: tokens from the previous grant
            // (including refresh tokens) are retired even when the link was still active.
            storePort.revokeByLink(existing.get().linkId(), now);
        }
        Map<String, Object> metadata = new LinkedHashMap<>();
        metadata.put("link_type", LINK_TYPE_OAUTH);
        metadata.put("client_id", client.clientId());
        metadata.put("client_name", client.clientName());
        return identityLinkPort.saveLink(new UcpIdentityLinkRequest(
                client.platformId(), subject, customerId, scopes, metadata));
    }

    private boolean linkIsActive(String linkId, Instant now) {
        return identityLinkPort.findByLinkId(linkId)
                .filter(link -> "ACTIVE".equalsIgnoreCase(link.status()))
                .filter(link -> link.expiresAt() == null || link.expiresAt().isAfter(now))
                .isPresent();
    }

    /**
     * Access tokens are children of the refresh token they were issued from. Checking the
     * parent's state on every request means a token inserted by an in-flight refresh after
     * the grant was revoked (or re-linked) can never become usable again.
     */
    private boolean parentRefreshIsActive(TokenRecord accessToken, Instant now) {
        if (accessToken.refreshHash() == null) {
            return true;
        }
        return storePort.findToken(accessToken.refreshHash())
                .filter(parent -> UcpOAuthStorePort.TYPE_REFRESH.equals(parent.tokenType()))
                .filter(parent -> parent.isActive(now))
                .isPresent();
    }

    private String issueAccessToken(OAuthClient client, String customerId, String linkId, List<String> scopes,
            String refreshHash, Instant now) {
        String access = randomToken(ACCESS_TOKEN_PREFIX);
        storePort.saveToken(new TokenRecord(sha256(access), UcpOAuthStorePort.TYPE_ACCESS, client.clientId(),
                customerId, linkId, scopes, refreshHash, now, now.plus(settings.accessTokenTtl()), null));
        return access;
    }

    private static boolean clientAllows(OAuthClient client, String scope) {
        return client.allowedScopes() == null || client.allowedScopes().isEmpty()
                || client.allowedScopes().contains(scope);
    }

    private static List<String> defaultScopesFor(OAuthClient client) {
        if (client.allowedScopes() == null || client.allowedScopes().isEmpty()) {
            return UcpOAuthScopes.supported();
        }
        return client.allowedScopes().stream().filter(UcpOAuthScopes::isSupported).toList();
    }

    /**
     * Exact string match, except for loopback redirect URIs (127.0.0.1 / [::1] / localhost)
     * where the port is ignored, as required for native clients (RFC 8252 §7.3).
     */
    static boolean redirectMatches(String registered, String requested) {
        if (registered.equals(requested)) {
            return true;
        }
        try {
            URI a = new URI(registered);
            URI b = new URI(requested);
            String host = a.getHost();
            if (host == null || !(host.equals("127.0.0.1") || host.equals("[::1]") || host.equalsIgnoreCase("localhost"))) {
                return false;
            }
            return Objects.equals(a.getScheme(), b.getScheme())
                    && Objects.equals(host, b.getHost())
                    && Objects.equals(a.getRawPath(), b.getRawPath())
                    && Objects.equals(a.getRawQuery(), b.getRawQuery())
                    && b.getRawFragment() == null;
        } catch (URISyntaxException ex) {
            return false;
        }
    }

    private String randomToken(String prefix) {
        byte[] bytes = new byte[32];
        random.nextBytes(bytes);
        return prefix + Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    static String sha256(String value) {
        return HexFormat.of().formatHex(digest(value.getBytes(StandardCharsets.UTF_8)));
    }

    /** PKCE S256 transform: BASE64URL(SHA256(ASCII(code_verifier))). */
    static String s256(String verifier) {
        return Base64.getUrlEncoder().withoutPadding()
                .encodeToString(digest(verifier.getBytes(StandardCharsets.US_ASCII)));
    }

    private static byte[] digest(byte[] input) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(input);
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 unavailable", ex);
        }
    }

    private static String appendQuery(String base, Map<String, String> params) {
        List<String> parts = new ArrayList<>();
        for (Map.Entry<String, String> e : params.entrySet()) {
            if (e.getValue() != null) {
                parts.add(URLEncoder.encode(e.getKey(), StandardCharsets.UTF_8) + "="
                        + URLEncoder.encode(e.getValue(), StandardCharsets.UTF_8));
            }
        }
        if (parts.isEmpty()) {
            return base;
        }
        return base + (base.contains("?") ? "&" : "?") + String.join("&", parts);
    }

    private static boolean isBlank(String s) {
        return s == null || s.isBlank();
    }
}
