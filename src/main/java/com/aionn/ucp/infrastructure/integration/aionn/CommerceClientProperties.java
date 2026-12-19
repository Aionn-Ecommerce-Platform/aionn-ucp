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

    /** http (default legacy) or grpc. */
    private String transport = "http";
    /** target host:port of the commerce gRPC boundary. */
    private String grpcTarget = "localhost:9091";
    private long grpcDeadlineMs = 10000;
}
