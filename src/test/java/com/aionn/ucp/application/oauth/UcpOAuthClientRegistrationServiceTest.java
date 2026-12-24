package com.aionn.ucp.application.oauth;

import com.aionn.ucp.adapter.rest.dto.identity.UcpIdentityModels.UcpIdentityLinkResponse;
import com.aionn.ucp.application.oauth.UcpOAuthApplicationService.AccessGrant;
import com.aionn.ucp.application.oauth.UcpOAuthApplicationService.AuthorizeRequest;
import com.aionn.ucp.application.oauth.UcpOAuthApplicationService.ClientCredentials;
import com.aionn.ucp.application.oauth.UcpOAuthApplicationService.TokenResponse;
import com.aionn.ucp.application.oauth.UcpOAuthClientRegistrationService.RegisteredClient;
import com.aionn.ucp.application.policy.UcpScopePolicy;
import com.aionn.ucp.application.port.out.UcpOAuthClientPort;
import com.aionn.ucp.application.port.out.UcpOAuthClientPort.NewOAuthClient;
import com.aionn.ucp.application.port.out.UcpOAuthClientPort.OAuthClient;
import com.aionn.ucp.application.port.out.UcpOAuthStorePort;
import com.aionn.ucp.infrastructure.adapter.InMemoryUcpIdentityLinkAdapter;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class UcpOAuthClientRegistrationServiceTest {

    private static final Instant NOW = Instant.parse("2026-12-24T08:00:00Z");
    private static final String ISSUER = "https://shop.example";
    private static final String REDIRECT = "https://gemini.google.com/callback";
    private static final String VERIFIER = "dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk";
    private static final String CHALLENGE = UcpOAuthApplicationService.s256(VERIFIER);

    private InMemoryClientPort clients;
    private UcpOAuthClientRegistrationService service;

    @BeforeEach
    void setUp() {
        clients = new InMemoryClientPort();
        service = new UcpOAuthClientRegistrationService(clients, Clock.fixed(NOW, ZoneOffset.UTC));
    }

    // ------------------------------------------------------------ happy path

    @Test
    void publicClientRegistrationReturnsClientIdAndNoSecret() {
        Map<String, Object> metadata = metadata(REDIRECT, "http://localhost:8765/oauth/callback");
        metadata.put("client_name", "  Gemini   App ");
        metadata.put("token_endpoint_auth_method", "none");
        metadata.put("grant_types", List.of("authorization_code", "refresh_token"));
        metadata.put("response_types", List.of("code"));
        metadata.put("scope", UcpOAuthScopes.CHECKOUT_MANAGE + " " + UcpOAuthScopes.ORDER_READ);

        RegisteredClient registered = service.register(metadata);

        assertThat(registered.clientId()).startsWith(UcpOAuthClientRegistrationService.CLIENT_ID_PREFIX);
        assertThat(registered.clientSecret()).isNull();
        assertThat(registered.isPublic()).isTrue();
        assertThat(registered.clientName()).isEqualTo("Gemini App");
        assertThat(registered.platformId()).isEqualTo(registered.clientId());
        assertThat(registered.redirectUris()).containsExactly(REDIRECT, "http://localhost:8765/oauth/callback");
        assertThat(registered.grantTypes()).containsExactly("authorization_code", "refresh_token");
        assertThat(registered.responseTypes()).containsExactly("code");
        assertThat(registered.tokenEndpointAuthMethod()).isEqualTo("none");
        assertThat(registered.scope()).isEqualTo(UcpOAuthScopes.CHECKOUT_MANAGE + " " + UcpOAuthScopes.ORDER_READ);
        assertThat(registered.issuedAt()).isEqualTo(NOW);

        OAuthClient stored = clients.findClient(registered.clientId()).orElseThrow();
        assertThat(stored.clientName()).isEqualTo("Gemini App");
        assertThat(stored.platformId()).isEqualTo(registered.clientId());
        assertThat(stored.isPublic()).isTrue();
        assertThat(stored.redirectUris()).containsExactly(REDIRECT, "http://localhost:8765/oauth/callback");
        assertThat(stored.allowedScopes())
                .containsExactly(UcpOAuthScopes.CHECKOUT_MANAGE, UcpOAuthScopes.ORDER_READ);
        assertThat(clients.lastRegistration.tokenEndpointAuthMethod()).isEqualTo("none");
        assertThat(clients.lastRegistration.createdAt()).isEqualTo(NOW);
    }

    @Test
    void confidentialClientGetsAOneTimeSecretStoredOnlyAsHash() {
        RegisteredClient registered = service.register(metadata("https://agent.example/callback"));

        assertThat(registered.tokenEndpointAuthMethod()).isEqualTo("client_secret_basic");
        assertThat(registered.clientSecret()).startsWith(UcpOAuthClientRegistrationService.CLIENT_SECRET_PREFIX);
        assertThat(registered.grantTypes()).containsExactly("authorization_code");
        assertThat(registered.responseTypes()).containsExactly("code");
        assertThat(registered.clientName()).isEqualTo("MCP client");
        assertThat(registered.scope()).isEqualTo(String.join(" ", UcpOAuthScopes.supported()));

        OAuthClient stored = clients.findClient(registered.clientId()).orElseThrow();
        assertThat(stored.isPublic()).isFalse();
        assertThat(stored.clientSecretSha256())
                .isEqualTo(UcpOAuthApplicationService.sha256(registered.clientSecret()))
                .isNotEqualTo(registered.clientSecret());
        assertThat(stored.allowedScopes()).isEmpty();
    }

    @Test
    void acceptsLoopbackHttpRedirectsAndUnknownMetadataFields() {
        Map<String, Object> metadata = metadata("http://127.0.0.1/callback", "http://localhost:5000/cb",
                "http://[::1]:9000/callback");
        metadata.put("client_uri", "https://agent.example");
        metadata.put("contacts", List.of("dev@agent.example"));
        metadata.put("software_id", "agent-cli");
        metadata.put("scope", List.of(UcpOAuthScopes.CART_MANAGE, UcpOAuthScopes.ORDER_READ));

        RegisteredClient registered = service.register(metadata);

        assertThat(registered.redirectUris()).hasSize(3);
        assertThat(registered.scope()).isEqualTo(UcpOAuthScopes.CART_MANAGE + " " + UcpOAuthScopes.ORDER_READ);
    }

    @Test
    void registeredClientCanLinkCustomerAndUseScopedTokens() {
        RegisteredClient registered = service.register(Map.of(
                "redirect_uris", List.of(REDIRECT),
                "client_name", "Gemini",
                "token_endpoint_auth_method", "none",
                "grant_types", List.of("authorization_code", "refresh_token"),
                "scope", UcpOAuthScopes.CHECKOUT_MANAGE + " " + UcpOAuthScopes.ORDER_READ));

        Clock clock = Clock.fixed(NOW, ZoneOffset.UTC);
        InMemoryStore store = new InMemoryStore();
        InMemoryUcpIdentityLinkAdapter links = new InMemoryUcpIdentityLinkAdapter(clock);
        UcpOAuthSettings settings = new UcpOAuthSettings(ISSUER, "https://shop.example/oauth/consent",
                Duration.ofHours(1), Duration.ofDays(30), Duration.ofMinutes(5));
        UcpOAuthApplicationService oauth = new UcpOAuthApplicationService(clients, store, links, settings, clock);

        String redirect = oauth.decide(new AuthorizeRequest("code", registered.clientId(), REDIRECT,
                registered.scope(), "xyz", CHALLENGE, "S256"), "cust-1", true);
        String code = query(redirect).get("code");
        Map<String, String> form = new HashMap<>();
        form.put("grant_type", "authorization_code");
        form.put("code", code);
        form.put("redirect_uri", REDIRECT);
        form.put("code_verifier", VERIFIER);
        TokenResponse tokens = oauth.token(new ClientCredentials(registered.clientId(), null), form);

        AccessGrant grant = oauth.authenticate(tokens.accessToken()).orElseThrow();
        assertThat(grant.customerId()).isEqualTo("cust-1");
        assertThat(grant.platformId()).isEqualTo(registered.clientId());
        assertThat(grant.permissions()).contains(UcpScopePolicy.CHECKOUT_COMPLETE, UcpScopePolicy.ORDER_READ)
                .doesNotContain(UcpScopePolicy.CART_WRITE);

        UcpIdentityLinkResponse link = links.findAllByCustomerId("cust-1").get(0);
        assertThat(link.status()).isEqualTo("ACTIVE");
        assertThat(link.metadata()).containsEntry("link_type", "oauth")
                .containsEntry("client_id", registered.clientId())
                .containsEntry("client_name", "Gemini");
    }

    // ------------------------------------------------------------ validation

    @Test
    void rejectsRedirectUrisThatAreNotHttpsOrLoopback() {
        for (String bad : List.of(
                "http://agent.example/callback",
                "https://agent.example/callback#fragment",
                "https://user:secret@agent.example/callback",
                "javascript:alert(1)",
                "ftp://agent.example/callback",
                "not-a-uri",
                "/relative/callback",
                "https://agent.example/" + "a".repeat(1000))) {
            assertThatThrownBy(() -> service.register(metadata(bad)))
                    .as("redirect_uri %s", bad)
                    .isInstanceOfSatisfying(UcpOAuthException.class, ex -> {
                        assertThat(ex.getError()).isEqualTo("invalid_redirect_uri");
                        assertThat(ex.getStatus()).isEqualTo(400);
                        assertThat(ex.isRedirectable()).isFalse();
                    });
        }
    }

    @Test
    void rejectsMissingEmptyOrOversizedRedirectUriLists() {
        Map<String, Object> missing = new LinkedHashMap<>();
        assertInvalidRedirect(missing);
        assertInvalidRedirect(Map.of("redirect_uris", List.of()));
        assertInvalidRedirect(Map.of("redirect_uris", "https://agent.example/callback"));
        assertInvalidRedirect(Map.of("redirect_uris", List.of(42)));
        List<String> tooMany = new ArrayList<>();
        for (int i = 0; i < 11; i++) {
            tooMany.add("https://agent.example/cb/" + i);
        }
        assertInvalidRedirect(Map.of("redirect_uris", tooMany));
    }

    @Test
    void rejectsUnsupportedScopeAuthMethodGrantTypeAndResponseType() {
        Map<String, Object> badScope = metadata(REDIRECT);
        badScope.put("scope", "dev.ucp.shopping.order:manage");
        assertInvalidMetadata(badScope);

        Map<String, Object> badAuth = metadata(REDIRECT);
        badAuth.put("token_endpoint_auth_method", "private_key_jwt");
        assertInvalidMetadata(badAuth);

        Map<String, Object> clientCredentials = metadata(REDIRECT);
        clientCredentials.put("grant_types", List.of("client_credentials"));
        assertInvalidMetadata(clientCredentials);

        Map<String, Object> noCodeGrant = metadata(REDIRECT);
        noCodeGrant.put("grant_types", List.of("refresh_token"));
        assertInvalidMetadata(noCodeGrant);

        Map<String, Object> badResponseType = metadata(REDIRECT);
        badResponseType.put("response_types", List.of("token"));
        assertInvalidMetadata(badResponseType);

        Map<String, Object> nonStringGrant = metadata(REDIRECT);
        nonStringGrant.put("grant_types", "authorization_code");
        assertInvalidMetadata(nonStringGrant);
    }

    @Test
    void rejectsInvalidClientNamesAndNullBody() {
        Map<String, Object> tooLong = metadata(REDIRECT);
        tooLong.put("client_name", "x".repeat(121));
        assertInvalidMetadata(tooLong);

        Map<String, Object> notString = metadata(REDIRECT);
        notString.put("client_name", 123);
        assertInvalidMetadata(notString);

        assertThatThrownBy(() -> service.register(null))
                .isInstanceOfSatisfying(UcpOAuthException.class,
                        ex -> assertThat(ex.getError()).isEqualTo("invalid_client_metadata"));
    }

    // --------------------------------------------------------------- helpers

    private static void assertInvalidRedirect(Map<String, Object> metadata) {
        assertThatThrownBy(() -> new UcpOAuthClientRegistrationService(
                new InMemoryClientPort(), Clock.systemUTC()).register(metadata))
                .isInstanceOfSatisfying(UcpOAuthException.class,
                        ex -> assertThat(ex.getError()).isEqualTo("invalid_redirect_uri"));
    }

    private static void assertInvalidMetadata(Map<String, Object> metadata) {
        assertThatThrownBy(() -> new UcpOAuthClientRegistrationService(
                new InMemoryClientPort(), Clock.systemUTC()).register(metadata))
                .isInstanceOfSatisfying(UcpOAuthException.class,
                        ex -> assertThat(ex.getError()).isEqualTo("invalid_client_metadata"));
    }

    private static Map<String, Object> metadata(String... redirectUris) {
        Map<String, Object> metadata = new LinkedHashMap<>();
        metadata.put("redirect_uris", List.of(redirectUris));
        return metadata;
    }

    private static Map<String, String> query(String url) {
        Map<String, String> out = new LinkedHashMap<>();
        for (String pair : URI.create(url).getRawQuery().split("&")) {
            int eq = pair.indexOf('=');
            out.put(URLDecoder.decode(pair.substring(0, eq), StandardCharsets.UTF_8),
                    URLDecoder.decode(pair.substring(eq + 1), StandardCharsets.UTF_8));
        }
        return out;
    }

    private static final class InMemoryClientPort implements UcpOAuthClientPort {
        private final Map<String, OAuthClient> clients = new LinkedHashMap<>();
        private NewOAuthClient lastRegistration;

        @Override
        public Optional<OAuthClient> findClient(String clientId) {
            return Optional.ofNullable(clients.get(clientId));
        }

        @Override
        public Optional<OAuthClient> findByPlatformId(String platformId) {
            return clients.values().stream().filter(c -> platformId.equals(c.platformId())).findFirst();
        }

        @Override
        public OAuthClient registerClient(NewOAuthClient client) {
            lastRegistration = client;
            OAuthClient stored = new OAuthClient(client.clientId(), client.clientName(), client.platformId(),
                    client.clientSecretSha256(), List.copyOf(client.redirectUris()),
                    List.copyOf(client.allowedScopes()));
            clients.put(stored.clientId(), stored);
            return stored;
        }
    }

    /** Minimal in-memory store with the same semantics as the JPA adapter. */
    private static final class InMemoryStore implements UcpOAuthStorePort {
        private final Map<String, AuthorizationCode> codes = new HashMap<>();
        private final Map<String, Instant> consumed = new HashMap<>();
        private final Map<String, TokenRecord> tokens = new HashMap<>();

        @Override
        public void saveCode(AuthorizationCode code) {
            codes.put(code.codeHash(), code);
        }

        @Override
        public Optional<AuthorizationCode> consumeCode(String codeHash, Instant now) {
            if (!codes.containsKey(codeHash) || consumed.containsKey(codeHash)) {
                return Optional.empty();
            }
            consumed.put(codeHash, now);
            return Optional.of(codes.get(codeHash));
        }

        @Override
        public void saveToken(TokenRecord token) {
            tokens.put(token.tokenHash(), token);
        }

        @Override
        public Optional<TokenRecord> findToken(String tokenHash) {
            return Optional.ofNullable(tokens.get(tokenHash));
        }

        @Override
        public void revokeToken(String tokenHash, Instant now) {
            tokens.replaceAll((k, t) -> (k.equals(tokenHash) || tokenHash.equals(t.refreshHash()))
                    && t.revokedAt() == null ? revoked(t, now) : t);
        }

        @Override
        public void revokeByLink(String linkId, Instant now) {
            tokens.replaceAll((k, t) -> linkId.equals(t.linkId()) && t.revokedAt() == null ? revoked(t, now) : t);
        }

        private static TokenRecord revoked(TokenRecord t, Instant now) {
            return new TokenRecord(t.tokenHash(), t.tokenType(), t.clientId(), t.customerId(), t.linkId(),
                    t.scopes(), t.refreshHash(), t.issuedAt(), t.expiresAt(), now);
        }
    }
}
