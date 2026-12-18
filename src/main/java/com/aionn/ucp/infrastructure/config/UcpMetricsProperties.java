package com.aionn.ucp.infrastructure.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;





@ConfigurationProperties(prefix = "ucp.metrics")
public record UcpMetricsProperties(
        @DefaultValue("") String scrapeToken) {
}
