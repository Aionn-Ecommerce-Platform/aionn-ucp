package com.aionn.ucp.infrastructure.integration.aionn;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;

@Getter
@Setter
@ConfigurationProperties(prefix = "commerce")
public class CommerceClientProperties {

    private String baseUrl = "http://localhost:8080";
    private String internalToken = "dev-internal-token";
    private int connectTimeoutMs = 3000;
    private int readTimeoutMs = 10000;
}
