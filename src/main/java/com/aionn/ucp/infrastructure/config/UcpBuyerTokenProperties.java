package com.aionn.ucp.infrastructure.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Local verification of storefront buyer access tokens ({@code aionn.ucp.buyer-token.*}).
 *
 * @param secret HMAC secret shared with the identity service and the gateway; empty disables
 *               local verification and falls back to the commerce service lookup
 * @param issuer expected {@code iss} claim
 */
@ConfigurationProperties(prefix = "aionn.ucp.buyer-token")
public record UcpBuyerTokenProperties(
        @DefaultValue("") String secret,
        @DefaultValue("aionn-identity") String issuer) {
}
