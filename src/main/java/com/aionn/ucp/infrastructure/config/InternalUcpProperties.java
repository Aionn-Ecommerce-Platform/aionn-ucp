package com.aionn.ucp.infrastructure.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Shared secret used by the commerce backend when calling the internal UCP
 * endpoints.
 */
@ConfigurationProperties(prefix = "internal.ucp")
public record InternalUcpProperties(
        @DefaultValue("") String token) {
}
