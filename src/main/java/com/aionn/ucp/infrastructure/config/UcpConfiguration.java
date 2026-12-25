package com.aionn.ucp.infrastructure.config;

import com.aionn.ucp.adapter.rest.filter.UcpAgentAuthenticationFilter;
import com.aionn.ucp.adapter.rest.filter.UcpOAuthBearerFilter;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
@EnableConfigurationProperties({ UcpProperties.class, UcpSessionCleanupProperties.class, UcpServingProperties.class,
        UcpWebhookProperties.class, InternalUcpProperties.class, UcpMetricsProperties.class,
        UcpOAuthProperties.class, UcpBuyerTokenProperties.class, UcpPolicyProperties.class })
public class UcpConfiguration {

    @Bean
    public FilterRegistrationBean<UcpAgentAuthenticationFilter> ucpAgentAuthContainerRegistration(
            UcpAgentAuthenticationFilter filter) {
        FilterRegistrationBean<UcpAgentAuthenticationFilter> registration = new FilterRegistrationBean<>(filter);
        registration.setEnabled(false);
        return registration;
    }

    @Bean
    public FilterRegistrationBean<UcpOAuthBearerFilter> ucpOAuthBearerContainerRegistration(
            UcpOAuthBearerFilter filter) {
        FilterRegistrationBean<UcpOAuthBearerFilter> registration = new FilterRegistrationBean<>(filter);
        registration.setEnabled(false);
        return registration;
    }
}
