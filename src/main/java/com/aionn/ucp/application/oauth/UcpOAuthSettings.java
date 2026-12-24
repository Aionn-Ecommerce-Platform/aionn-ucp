package com.aionn.ucp.application.oauth;

import java.time.Duration;

/**
 * Runtime settings of the identity-linking authorization server.
 *
 * @param issuer          issuer identifier (RFC 8414), also returned as {@code iss} in authorization responses
 * @param consentUrl      storefront page that renders the consent screen
 * @param accessTokenTtl  lifetime of access tokens
 * @param refreshTokenTtl lifetime of refresh tokens
 * @param codeTtl         lifetime of authorization codes
 */
public record UcpOAuthSettings(
        String issuer,
        String consentUrl,
        Duration accessTokenTtl,
        Duration refreshTokenTtl,
        Duration codeTtl) {

    public String authorizationEndpoint() {
        return issuer + "/ucp/oauth2/authorize";
    }

    public String tokenEndpoint() {
        return issuer + "/ucp/oauth2/token";
    }

    public String revocationEndpoint() {
        return issuer + "/ucp/oauth2/revoke";
    }

    public String protectedResourceMetadataUrl() {
        return issuer + "/.well-known/oauth-protected-resource";
    }
}
