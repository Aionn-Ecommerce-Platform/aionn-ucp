package com.aionn.ucp.infrastructure.integration.aionn;

import com.aionn.ucp.commerce.v1.UcpCommerceServiceGrpc;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.grpc.ManagedChannel;
import io.grpc.ManagedChannelBuilder;
import io.opentelemetry.api.OpenTelemetry;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

@Configuration
@EnableConfigurationProperties(CommerceClientProperties.class)
public class CommerceClientConfiguration {

    @Bean
    public RestClient commerceRestClient(CommerceClientProperties properties) {
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(properties.getConnectTimeoutMs());
        factory.setReadTimeout(properties.getReadTimeoutMs());
        return RestClient.builder()
                .baseUrl(properties.getBaseUrl())
                .defaultHeader("X-Internal-Token", properties.getInternalToken())
                .requestFactory(factory)
                .build();
    }

    @Bean
    @ConditionalOnProperty(prefix = "commerce", name = "transport", havingValue = "http", matchIfMissing = true)
    public CommerceTransport httpCommerceTransport(RestClient commerceRestClient) {
        return new HttpCommerceTransport(commerceRestClient);
    }

    @Bean(destroyMethod = "close")
    @ConditionalOnProperty(prefix = "commerce", name = "transport", havingValue = "grpc")
    public GrpcCommerceTransport grpcCommerceTransport(CommerceClientProperties properties,
            ObjectMapper objectMapper,
            ObjectProvider<OpenTelemetry> openTelemetry) {
        ManagedChannel channel = ManagedChannelBuilder.forTarget(properties.getGrpcTarget())
                .usePlaintext()
                .build();
        UcpCommerceServiceGrpc.UcpCommerceServiceBlockingStub stub =
                UcpCommerceServiceGrpc.newBlockingStub(channel);
        return new GrpcCommerceTransport(channel, stub, objectMapper, properties,
                openTelemetry.getIfAvailable(OpenTelemetry::noop));
    }
}
