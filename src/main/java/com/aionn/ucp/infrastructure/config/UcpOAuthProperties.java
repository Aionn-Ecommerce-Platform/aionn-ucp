package com.aionn.ucp.infrastructure.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

import java.time.Duration;

/**
 * Identity-linking authorization server settings ({@code aionn.ucp.oauth.*}).
 *
 * @param issuer          issuer URL; empty derives the origin of {@code aionn.ucp.rest-endpoint}
 * @param consentUrl      consent page; empty uses {@code <storefront-base-url>/oauth/consent}
 * @param accessTokenTtl  access token lifetime
 * @param refreshTokenTtl refresh token lifetime
 * @param codeTtl         authorization code lifetime
 * @param clients         JSON array of registered clients, e.g.
 *                        {@code [{"client_id":"...","client_name":"...","platform_id":"...",
 *                        "client_secret_sha256":"<hex, omit for public clients>",
 *                        "redirect_uris":["..."],"scopes":["..."]}]}
 */
@ConfigurationProperties(prefix = "aionn.ucp.oauth")
public record UcpOAuthProperties(
        @DefaultValue("") String issuer,
        @DefaultValue("") String consentUrl,
        @DefaultValue("PT1H") Duration accessTokenTtl,
        @DefaultValue("P30D") Duration refreshTokenTtl,
        @DefaultValue("PT5M") Duration codeTtl,
        @DefaultValue("") String clients) {
}
