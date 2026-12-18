package com.aionn.ucp.infrastructure.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;





@ConfigurationProperties(prefix = "internal.ucp")
public record InternalUcpProperties(
        @DefaultValue("") String token) {
}
