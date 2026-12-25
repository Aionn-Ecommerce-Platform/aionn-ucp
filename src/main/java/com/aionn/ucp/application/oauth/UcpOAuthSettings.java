package com.aionn.ucp.application.oauth;

import java.net.URI;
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

    /** RFC 7591 dynamic client registration endpoint. */
    public String registrationEndpoint() {
        return issuer + "/ucp/oauth2/register";
    }

    /** Resource identifier of the protected MCP server advertised in RFC 9728 metadata. */
    public String resourceIdentifier() {
        return issuer + "/ucp/mcp";
    }

    public String protectedResourceMetadataUrl() {
        return issuer + "/.well-known/oauth-protected-resource";
    }

    /**
     * RFC 9728 3.1 metadata URL of a resource on the issuer's origin: the well-known segment is
     * inserted before the resource path, e.g. {@code /.well-known/oauth-protected-resource/ucp/mcp}.
     */
    public String protectedResourceMetadataUrl(String resourcePath) {
        if (resourcePath == null || resourcePath.isBlank() || "/".equals(resourcePath)) {
            return protectedResourceMetadataUrl();
        }
        return protectedResourceMetadataUrl() + (resourcePath.startsWith("/") ? "" : "/") + resourcePath;
    }

    /** The protected resource a request path belongs to: the MCP endpoint or the REST base path. */
    public static String resourcePathFor(String requestPath) {
        return requestPath != null && requestPath.startsWith("/ucp/mcp") ? "/ucp/mcp" : "/ucp/v1";
    }

    /**
     * Scheme + authority of a public REST endpoint, e.g. {@code https://api.example.com/ucp/v1}
     * becomes {@code https://api.example.com}; empty when the endpoint is missing or malformed.
     */
    public static String originOf(String restEndpoint) {
        if (restEndpoint == null || restEndpoint.isBlank()) {
            return "";
        }
        try {
            URI uri = URI.create(restEndpoint.trim());
            if (uri.getScheme() == null || uri.getRawAuthority() == null) {
                return "";
            }
            return uri.getScheme() + "://" + uri.getRawAuthority();
        } catch (IllegalArgumentException ex) {
            return "";
        }
    }
}
