package com.aionn.ucp.infrastructure.config;

import com.aionn.ucp.infrastructure.integration.aionn.CommerceClientProperties;
import jakarta.annotation.PostConstruct;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;

@Component
@RequiredArgsConstructor
public class UcpProductionConfigurationValidator {

    private final UcpProperties properties;
    private final CommerceClientProperties commerceProperties;
    private final Environment environment;

    @Value("${internal.ucp.token:}")
    private String internalToken;

    @PostConstruct
    void validate() {
        if (!environment.acceptsProfiles(Profiles.of("prod"))) {
            return;
        }

        List<String> errors = new ArrayList<>();
        String endpoint = properties.restEndpoint();
        if (endpoint == null || endpoint.isBlank()) {
            errors.add("UCP_REST_ENDPOINT is required in production");
        } else if (!endpoint.startsWith("https://")) {
            errors.add("UCP_REST_ENDPOINT must use https in production");
        }

        boolean hasPrivateKey = properties.signaturePrivateKey() != null
                && !properties.signaturePrivateKey().isBlank();
        boolean hasPublicKey = properties.signaturePublicKey() != null
                && !properties.signaturePublicKey().isBlank();
        if (hasPrivateKey != hasPublicKey) {
            errors.add("UCP_SIGNATURE_PRIVATE_KEY and UCP_SIGNATURE_PUBLIC_KEY must be set together");
        }

        if (properties.capabilities() != null && properties.capabilities().order()
                && (properties.webhookSecret() == null || properties.webhookSecret().isBlank())) {
            errors.add("UCP_WEBHOOK_SECRET is required when the order capability is enabled");
        }

        if (commerceProperties.getInternalToken() == null
                || commerceProperties.getInternalToken().isBlank()
                || "dev-internal-token".equals(commerceProperties.getInternalToken())) {
            errors.add("COMMERCE_INTERNAL_TOKEN must be set to a non-default value in production");
        }

        if (internalToken == null || internalToken.isBlank() || "dev-internal-token".equals(internalToken)) {
            errors.add("UCP_INTERNAL_TOKEN must be set to a non-default value in production");
        }

        if (!errors.isEmpty()) {
            throw new IllegalStateException("Invalid UCP production configuration: " + String.join("; ", errors));
        }
    }
}
