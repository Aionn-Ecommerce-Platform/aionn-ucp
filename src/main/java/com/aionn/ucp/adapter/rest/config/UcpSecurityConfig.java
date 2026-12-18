package com.aionn.ucp.adapter.rest.config;

import com.aionn.ucp.adapter.rest.filter.UcpAgentAuthenticationFilter;
import com.aionn.ucp.adapter.rest.filter.UcpBuyerAuthenticationFilter;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;

@Configuration
@EnableWebSecurity
@EnableMethodSecurity
@RequiredArgsConstructor
public class UcpSecurityConfig {

    private final UcpBuyerAuthenticationFilter buyerAuthenticationFilter;
    private final UcpAgentAuthenticationFilter agentAuthenticationFilter;

    @Bean
    public SecurityFilterChain ucpSecurityFilterChain(HttpSecurity http) throws Exception {
        http
                .csrf(AbstractHttpConfigurer::disable)
                .httpBasic(AbstractHttpConfigurer::disable)
                .formLogin(AbstractHttpConfigurer::disable)
                .sessionManagement(session -> session
                        .sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(auth -> auth
                        .requestMatchers(
                                "/.well-known/ucp",
                                "/ucp/v1/catalog/**",
                                "/ucp/schemas/**",
                                "/actuator/health",
                                "/actuator/health/**",
                                "/actuator/info",
                                "/actuator/prometheus",
                                "/internal/**")
                        .permitAll()
                        .anyRequest().authenticated())
                .addFilterBefore(buyerAuthenticationFilter, UsernamePasswordAuthenticationFilter.class)
                .addFilterAfter(agentAuthenticationFilter, UcpBuyerAuthenticationFilter.class);
        return http.build();
    }
}
