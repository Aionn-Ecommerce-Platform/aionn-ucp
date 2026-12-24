package com.aionn.ucp.application.oauth;

import com.aionn.ucp.adapter.rest.dto.identity.UcpIdentityModels.UcpIdentityLinkRequest;
import com.aionn.ucp.adapter.rest.dto.identity.UcpIdentityModels.UcpIdentityLinkResponse;
import com.aionn.ucp.application.oauth.UcpOAuthApplicationService.AccessGrant;
import com.aionn.ucp.application.oauth.UcpOAuthApplicationService.AuthorizeRequest;
import com.aionn.ucp.application.oauth.UcpOAuthApplicationService.ClientCredentials;
import com.aionn.ucp.application.oauth.UcpOAuthApplicationService.TokenResponse;
import com.aionn.ucp.application.policy.UcpScopePolicy;
import com.aionn.ucp.application.port.out.UcpOAuthClientPort;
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
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class UcpOAuthApplicationServiceTest {

    private static final String ISSUER = "https://shop.example";
    private static final String REDIRECT = "https://agent.example/callback";
    private static final String VERIFIER = "dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk";
    private static final String CHALLENGE = UcpOAuthApplicationService.s256(VERIFIER);
    private static final String SCOPES = UcpOAuthScopes.CHECKOUT_MANAGE + " " + UcpOAuthScopes.ORDER_READ;

    private final MutableClock clock = new MutableClock(Instant.parse("2026-12-24T08:00:00Z"));
    private InMemoryStore store;
    private InMemoryUcpIdentityLinkAdapter links;
    private UcpOAuthApplicationService service;

    private final OAuthClient publicClient = new OAuthClient("demo-agent", "Demo Agent", "devplat", null,
            List.of(REDIRECT, "http://127.0.0.1/callback"), List.of());
    private final OAuthClient confidentialClient = new OAuthClient("server-agent", "Server Agent", "partner",
            UcpOAuthApplicationService.sha256("s3cret"), List.of(REDIRECT), List.of(UcpOAuthScopes.ORDER_READ));

    @BeforeEach
    void setUp() {
        store = new InMemoryStore();
        links = new InMemoryUcpIdentityLinkAdapter(clock);
        UcpOAuthClientPort clients = new UcpOAuthClientPort() {
            @Override
            public Optional<OAuthClient> findClient(String clientId) {
                return List.of(publicClient, confidentialClient).stream()
                        .filter(c -> c.clientId().equals(clientId)).findFirst();
            }

            @Override
            public Optional<OAuthClient> findByPlatformId(String platformId) {
                return Optional.empty();
            }

            @Override
            public OAuthClient registerClient(com.aionn.ucp.application.port.out.UcpOAuthClientPort.NewOAuthClient client) {
                throw new UnsupportedOperationException("not used by this test");
            }
        };
        UcpOAuthSettings settings = new UcpOAuthSettings(ISSUER, "https://shop.example/oauth/consent",
                Duration.ofHours(1), Duration.ofDays(30), Duration.ofMinutes(5));
        service = new UcpOAuthApplicationService(clients, store, links, settings, clock);
    }

    // ------------------------------------------------------------ happy path

    @Test
    void authorizationCodeFlowLinksCustomerAndIssuesScopedTokens() {
        String redirect = service.decide(request(publicClient.clientId(), REDIRECT, SCOPES), "cust-1", true);
        Map<String, String> params = query(redirect);
        assertThat(redirect).startsWith(REDIRECT + "?");
        assertThat(params).containsEntry("state", "xyz").containsEntry("iss", ISSUER).containsKey("code");

        TokenResponse tokens = exchange(publicClient.clientId(), null, params.get("code"), VERIFIER);
        assertThat(tokens.accessToken()).startsWith(UcpOAuthApplicationService.ACCESS_TOKEN_PREFIX);
        assertThat(tokens.refreshToken()).startsWith(UcpOAuthApplicationService.REFRESH_TOKEN_PREFIX);
        assertThat(tokens.expiresIn()).isEqualTo(3600);
        assertThat(tokens.scope()).isEqualTo(SCOPES);

        AccessGrant grant = service.authenticate(tokens.accessToken()).orElseThrow();
        assertThat(grant.customerId()).isEqualTo("cust-1");
        assertThat(grant.platformId()).isEqualTo("devplat");
        assertThat(grant.permissions()).contains(UcpScopePolicy.CHECKOUT_COMPLETE, UcpScopePolicy.ORDER_READ)
                .doesNotContain(UcpScopePolicy.CART_WRITE, UcpScopePolicy.IDENTITY_LINK);

        UcpIdentityLinkResponse link = links.findAllByCustomerId("cust-1").get(0);
        assertThat(link.status()).isEqualTo("ACTIVE");
        assertThat(link.platformId()).isEqualTo("devplat");
        assertThat(link.scopes()).containsExactly(UcpOAuthScopes.CHECKOUT_MANAGE, UcpOAuthScopes.ORDER_READ);
        assertThat(link.metadata()).containsEntry("link_type", "oauth").containsEntry("client_name", "Demo Agent");
    }

    @Test
    void consentRedirectForwardsTheOriginalRequestToTheStorefront() {
        Map<String, String> q = new LinkedHashMap<>();
        q.put("client_id", "demo-agent");
        q.put("scope", SCOPES);
        assertThat(service.consentRedirect(q)).isEqualTo("https://shop.example/oauth/consent?client_id=demo-agent"
                + "&scope=dev.ucp.shopping.checkout%3Amanage+dev.ucp.shopping.order%3Aread");
    }

    // ------------------------------------------------------ request checks

    @Test
    void unknownRedirectUriIsNeverRedirected() {
        assertThatThrownBy(() -> service.validate(request("demo-agent", "https://evil.example/cb", SCOPES)))
                .isInstanceOfSatisfying(UcpOAuthException.class, ex -> {
                    assertThat(ex.isRedirectable()).isFalse();
                    assertThat(ex.getError()).isEqualTo("invalid_request");
                });
    }

    @Test
    void missingPkceIsReportedToTheClient() {
        AuthorizeRequest noPkce = new AuthorizeRequest("code", "demo-agent", REDIRECT, SCOPES, "xyz", null, null);
        assertThatThrownBy(() -> service.validate(noPkce))
                .isInstanceOfSatisfying(UcpOAuthException.class, ex -> {
                    assertThat(ex.isRedirectable()).isTrue();
                    assertThat(ex.getError()).isEqualTo("invalid_request");
                });
    }

    @Test
    void unsupportedOrDisallowedScopesAreRejected() {
        assertThatThrownBy(() -> service.validate(request("demo-agent", REDIRECT, "dev.ucp.shopping.order:manage")))
                .isInstanceOfSatisfying(UcpOAuthException.class,
                        ex -> assertThat(ex.getError()).isEqualTo("invalid_scope"));
        // The confidential client is restricted to order:read.
        assertThatThrownBy(() -> service.validate(request("server-agent", REDIRECT, SCOPES)))
                .isInstanceOfSatisfying(UcpOAuthException.class,
                        ex -> assertThat(ex.getError()).isEqualTo("invalid_scope"));
    }

    @Test
    void loopbackRedirectIgnoresThePort() {
        assertThat(UcpOAuthApplicationService.redirectMatches("http://127.0.0.1/callback",
                "http://127.0.0.1:53817/callback")).isTrue();
        assertThat(UcpOAuthApplicationService.redirectMatches("http://127.0.0.1/callback",
                "http://127.0.0.1:53817/other")).isFalse();
        assertThat(UcpOAuthApplicationService.redirectMatches("http://localhost/callback",
                "http://localhost:53817/callback")).isTrue();
        assertThat(UcpOAuthApplicationService.redirectMatches("https://agent.example/callback",
                "https://agent.example:8443/callback")).isFalse();
    }

    @Test
    void denyingConsentRedirectsWithAccessDenied() {
        String redirect = service.decide(request("demo-agent", REDIRECT, SCOPES), "cust-1", false);
        assertThat(query(redirect)).containsEntry("error", "access_denied").containsEntry("state", "xyz")
                .containsEntry("iss", ISSUER);
        assertThat(links.findAllByCustomerId("cust-1")).isEmpty();
    }

    // ------------------------------------------------------- code exchange

    @Test
    void wrongCodeVerifierFailsPkce() {
        String code = query(service.decide(request("demo-agent", REDIRECT, SCOPES), "cust-1", true)).get("code");
        assertThatThrownBy(() -> exchange("demo-agent", null, code, VERIFIER.replace('d', 'e')))
                .isInstanceOfSatisfying(UcpOAuthException.class,
                        ex -> assertThat(ex.getError()).isEqualTo("invalid_grant"));
    }

    @Test
    void codeCanBeRedeemedOnlyOnceAndNotAfterExpiry() {
        String code = query(service.decide(request("demo-agent", REDIRECT, SCOPES), "cust-1", true)).get("code");
        exchange("demo-agent", null, code, VERIFIER);
        assertThatThrownBy(() -> exchange("demo-agent", null, code, VERIFIER))
                .isInstanceOfSatisfying(UcpOAuthException.class,
                        ex -> assertThat(ex.getError()).isEqualTo("invalid_grant"));

        String late = query(service.decide(request("demo-agent", REDIRECT, SCOPES), "cust-1", true)).get("code");
        clock.advance(Duration.ofMinutes(6));
        assertThatThrownBy(() -> exchange("demo-agent", null, late, VERIFIER))
                .isInstanceOfSatisfying(UcpOAuthException.class,
                        ex -> assertThat(ex.getError()).isEqualTo("invalid_grant"));
    }

    @Test
    void confidentialClientMustAuthenticate() {
        String code = query(service.decide(request("server-agent", REDIRECT, UcpOAuthScopes.ORDER_READ),
                "cust-2", true)).get("code");
        assertThatThrownBy(() -> exchange("server-agent", "wrong", code, VERIFIER))
                .isInstanceOfSatisfying(UcpOAuthException.class, ex -> {
                    assertThat(ex.getError()).isEqualTo("invalid_client");
                    assertThat(ex.getStatus()).isEqualTo(401);
                });
        assertThat(exchange("server-agent", "s3cret", code, VERIFIER).accessToken()).isNotBlank();
    }

    // ---------------------------------------------------- refresh / revoke

    @Test
    void refreshTokenIssuesNewAccessTokensWithinTheOriginalScopes() {
        TokenResponse tokens = linkCustomer("cust-1");
        Map<String, String> form = new HashMap<>();
        form.put("grant_type", "refresh_token");
        form.put("refresh_token", tokens.refreshToken());
        form.put("scope", UcpOAuthScopes.ORDER_READ);
        TokenResponse refreshed = service.token(new ClientCredentials("demo-agent", null), form);
        assertThat(refreshed.scope()).isEqualTo(UcpOAuthScopes.ORDER_READ);
        assertThat(service.authenticate(refreshed.accessToken())).isPresent();

        form.put("scope", UcpOAuthScopes.CART_MANAGE);
        assertThatThrownBy(() -> service.token(new ClientCredentials("demo-agent", null), form))
                .isInstanceOfSatisfying(UcpOAuthException.class,
                        ex -> assertThat(ex.getError()).isEqualTo("invalid_scope"));
    }

    @Test
    void accessTokenExpires() {
        TokenResponse tokens = linkCustomer("cust-1");
        clock.advance(Duration.ofMinutes(61));
        assertThat(service.authenticate(tokens.accessToken())).isEmpty();
    }

    @Test
    void customerRevokingTheLinkInvalidatesItsTokens() {
        TokenResponse tokens = linkCustomer("cust-1");
        UcpIdentityLinkResponse link = links.findAllByCustomerId("cust-1").get(0);
        links.revokeLink(link.platformId(), link.platformSubject());
        assertThat(service.authenticate(tokens.accessToken())).isEmpty();
    }

    @Test
    void revokingTheRefreshTokenUnlinksTheAccount() {
        TokenResponse tokens = linkCustomer("cust-1");
        service.revoke(new ClientCredentials("demo-agent", null), tokens.refreshToken());
        assertThat(links.findAllByCustomerId("cust-1").get(0).status()).isEqualTo("REVOKED");
        assertThat(service.authenticate(tokens.accessToken())).isEmpty();
        // Unknown tokens are ignored per RFC 7009.
        service.revoke(new ClientCredentials("demo-agent", null), "ucprt_unknown");
    }

    @Test
    void relinkingDoesNotResurrectTokensFromARevokedGrant() {
        TokenResponse first = linkCustomer("cust-1");
        UcpIdentityLinkResponse link = links.findAllByCustomerId("cust-1").get(0);
        links.revokeLink(link.platformId(), link.platformSubject());

        TokenResponse second = linkCustomer("cust-1");
        assertThat(service.authenticate(second.accessToken())).isPresent();
        assertThat(service.authenticate(first.accessToken())).isEmpty();
    }

    @Test
    void foreignBearerTokensAreIgnored() {
        assertThat(service.authenticate("eyJhbGciOiJIUzI1NiJ9.payload.sig")).isEmpty();
        assertThat(service.authenticate(null)).isEmpty();
    }

    @Test
    void reauthorizingAnActiveLinkRetiresThePreviousGrant() {
        TokenResponse first = linkCustomer("cust-1");
        String code = query(service.decide(request("demo-agent", REDIRECT, UcpOAuthScopes.ORDER_READ),
                "cust-1", true)).get("code");
        TokenResponse second = exchange("demo-agent", null, code, VERIFIER);

        assertThat(service.authenticate(first.accessToken())).isEmpty();
        assertThat(service.authenticate(second.accessToken())).isPresent();
        assertThat(service.authenticate(second.accessToken()).orElseThrow().scopes())
                .containsExactly(UcpOAuthScopes.ORDER_READ);

        Map<String, String> form = new HashMap<>();
        form.put("grant_type", "refresh_token");
        form.put("refresh_token", first.refreshToken());
        assertThatThrownBy(() -> service.token(new ClientCredentials("demo-agent", null), form))
                .isInstanceOfSatisfying(UcpOAuthException.class,
                        ex -> assertThat(ex.getError()).isEqualTo("invalid_grant"));

        UcpIdentityLinkResponse link = links.findAllByCustomerId("cust-1").get(0);
        assertThat(link.status()).isEqualTo("ACTIVE");
        assertThat(link.scopes()).containsExactly(UcpOAuthScopes.ORDER_READ);
    }

    @Test
    void retiredRefreshTokenCannotRevokeTheReplacementGrant() {
        TokenResponse first = linkCustomer("cust-1");
        TokenResponse second = linkCustomer("cust-1");

        // A retry with the credential from the retired grant is acknowledged without touching
        // the replacement consent.
        service.revoke(new ClientCredentials("demo-agent", null), first.refreshToken());
        assertThat(links.findAllByCustomerId("cust-1").get(0).status()).isEqualTo("ACTIVE");
        assertThat(service.authenticate(second.accessToken())).isPresent();

        // The current refresh token still ends the current grant.
        service.revoke(new ClientCredentials("demo-agent", null), second.refreshToken());
        assertThat(links.findAllByCustomerId("cust-1").get(0).status()).isEqualTo("REVOKED");
        assertThat(service.authenticate(second.accessToken())).isEmpty();
    }

    @Test
    void accessTokenIsRejectedOnceItsParentRefreshTokenIsRevoked() {
        TokenResponse tokens = linkCustomer("cust-1");
        // Even if the access-token row survives (for example an in-flight refresh inserted it
        // after the grant was revoked), the parent refresh state invalidates it.
        store.revokeToken(UcpOAuthApplicationService.sha256(tokens.refreshToken()), clock.instant());
        assertThat(service.authenticate(tokens.accessToken())).isEmpty();
    }

    @Test
    void oauthCannotTakeOverALinkOwnedByAnotherCustomer() {
        // A legacy integration already bound the platform subject OAuth would derive for
        // cust-2 to cust-1: redeeming cust-2's consent must not reassign that link.
        links.saveLink(new UcpIdentityLinkRequest("devplat", "oauth_demo-agent_cust-2", "cust-1",
                List.of("legacy"), java.util.Map.of()));
        String code = query(service.decide(request("demo-agent", REDIRECT, SCOPES), "cust-2", true)).get("code");
        assertThatThrownBy(() -> exchange("demo-agent", null, code, VERIFIER))
                .isInstanceOfSatisfying(UcpOAuthException.class,
                        ex -> assertThat(ex.getError()).isEqualTo("invalid_grant"));
        assertThat(links.findByPlatformAndSubject("devplat", "oauth_demo-agent_cust-2").orElseThrow()
                .customerId()).isEqualTo("cust-1");
        assertThat(links.findAllByCustomerId("cust-2")).isEmpty();
    }

    // ------------------------------------------------------------- helpers

    private TokenResponse linkCustomer(String customerId) {
        String code = query(service.decide(request("demo-agent", REDIRECT, SCOPES), customerId, true)).get("code");
        return exchange("demo-agent", null, code, VERIFIER);
    }

    private TokenResponse exchange(String clientId, String secret, String code, String verifier) {
        Map<String, String> form = new HashMap<>();
        form.put("grant_type", "authorization_code");
        form.put("code", code);
        form.put("redirect_uri", REDIRECT);
        form.put("code_verifier", verifier);
        return service.token(new ClientCredentials(clientId, secret), form);
    }

    private static AuthorizeRequest request(String clientId, String redirectUri, String scope) {
        return new AuthorizeRequest("code", clientId, redirectUri, scope, "xyz", CHALLENGE, "S256");
    }

    private static Map<String, String> query(String url) {
        Map<String, String> out = new LinkedHashMap<>();
        String raw = URI.create(url).getRawQuery();
        for (String pair : raw.split("&")) {
            int eq = pair.indexOf('=');
            out.put(URLDecoder.decode(pair.substring(0, eq), StandardCharsets.UTF_8),
                    URLDecoder.decode(pair.substring(eq + 1), StandardCharsets.UTF_8));
        }
        return out;
    }

    private static final class MutableClock extends Clock {
        private Instant now;

        MutableClock(Instant now) {
            this.now = now;
        }

        void advance(Duration d) {
            now = now.plus(d);
        }

        @Override
        public ZoneOffset getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(java.time.ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }
    }

    /** In-memory {@link UcpOAuthStorePort} with the same semantics as the JPA adapter. */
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
