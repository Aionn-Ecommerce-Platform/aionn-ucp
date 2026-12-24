package com.aionn.ucp.infrastructure.config;

import com.aionn.ucp.application.oauth.UcpOAuthSettings;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class UcpOAuthConfiguration {

    @Bean
    public UcpOAuthSettings ucpOAuthSettings(UcpOAuthProperties oauth, UcpProperties ucp,
            UcpServingProperties serving) {
        String issuer = trimSlash(oauth.issuer());
        if (issuer.isEmpty()) {
            issuer = UcpOAuthSettings.originOf(ucp.restEndpoint());
        }
        String consentUrl = oauth.consentUrl() == null || oauth.consentUrl().isBlank()
                ? trimSlash(serving.storefrontBaseUrl()) + "/oauth/consent"
                : oauth.consentUrl().trim();
        return new UcpOAuthSettings(issuer, consentUrl, oauth.accessTokenTtl(), oauth.refreshTokenTtl(),
                oauth.codeTtl());
    }

    private static String trimSlash(String value) {
        return value == null ? "" : value.trim().replaceAll("/+$", "");
    }
}
