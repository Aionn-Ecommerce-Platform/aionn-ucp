package com.aionn.ucp.infrastructure.config;

import com.aionn.ucp.application.oauth.UcpOAuthSettings;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.net.URI;

@Configuration
public class UcpOAuthConfiguration {

    @Bean
    public UcpOAuthSettings ucpOAuthSettings(UcpOAuthProperties oauth, UcpProperties ucp,
            UcpServingProperties serving) {
        String issuer = trimSlash(oauth.issuer());
        if (issuer.isEmpty()) {
            issuer = originOf(ucp.restEndpoint());
        }
        String consentUrl = oauth.consentUrl() == null || oauth.consentUrl().isBlank()
                ? trimSlash(serving.storefrontBaseUrl()) + "/oauth/consent"
                : oauth.consentUrl().trim();
        return new UcpOAuthSettings(issuer, consentUrl, oauth.accessTokenTtl(), oauth.refreshTokenTtl(),
                oauth.codeTtl());
    }

    /** Scheme + authority of the public REST endpoint, e.g. http://localhost:8080/ucp/v1 -> http://localhost:8080. */
    static String originOf(String endpoint) {
        if (endpoint == null || endpoint.isBlank()) {
            return "";
        }
        try {
            URI uri = URI.create(endpoint.trim());
            if (uri.getScheme() == null || uri.getRawAuthority() == null) {
                return "";
            }
            return uri.getScheme() + "://" + uri.getRawAuthority();
        } catch (IllegalArgumentException ex) {
            return "";
        }
    }

    private static String trimSlash(String value) {
        return value == null ? "" : value.trim().replaceAll("/+$", "");
    }
}
