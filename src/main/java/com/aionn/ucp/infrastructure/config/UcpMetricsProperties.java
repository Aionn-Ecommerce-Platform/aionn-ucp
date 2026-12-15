package com.aionn.ucp.infrastructure.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Protects the Prometheus scrape endpoint with the same shared-secret pattern
 * used by the commerce backend ({@code X-Metrics-Token}).
 */
@ConfigurationProperties(prefix = "ucp.metrics")
public record UcpMetricsProperties(
        @DefaultValue("") String scrapeToken) {
}
