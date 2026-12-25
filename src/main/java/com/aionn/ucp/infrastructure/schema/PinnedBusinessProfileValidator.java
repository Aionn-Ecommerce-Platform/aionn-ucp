package com.aionn.ucp.infrastructure.schema;

import com.aionn.ucp.application.UcpProtocolConstants;
import com.fasterxml.jackson.databind.JsonNode;
import com.aionn.ucp.application.port.out.BusinessProfileValidationPort;
import com.networknt.schema.JsonSchema;
import com.networknt.schema.JsonSchemaFactory;
import com.networknt.schema.SpecVersion;
import com.networknt.schema.resource.InputStreamSource;
import java.net.URI;
import java.util.Arrays;
import java.util.Locale;
import java.util.Set;
import org.springframework.stereotype.Component;

@Component
public class PinnedBusinessProfileValidator implements BusinessProfileValidationPort {

    private static final String PREFIX = UcpProtocolConstants.SCHEMA_PREFIX;
    private static final Set<String> RESOURCES = Set.of(
            "profile.json", "ucp.json", "service.json", "capability.json", "payment_handler.json",
            "common/types/available_payment_instrument.json", "common/types/constraint_expression.json",
            "common/types/request_constraints.json", "common/types/reverse_domain_name.json",
            "transports/embedded_config.json");

    private final JsonSchema schema = JsonSchemaFactory.getInstance(SpecVersion.VersionFlag.V202012,
            builder -> builder.schemaLoaders(loaders -> loaders.add(
                    iri -> loadSchema(iri.toString()))))
            .getSchema(URI.create(PREFIX + "profile.json#/$defs/business_schema"));

    static InputStreamSource loadSchema(String uri) {
        if (!uri.startsWith(PREFIX) || !RESOURCES.contains(uri.substring(PREFIX.length()))) {
            // Throw rather than return null: null allows the library's network fallback.
            throw new IllegalArgumentException("Schema is not in the pinned discovery registry");
        }
        String resource = "/ucp/" + UcpProtocolConstants.VERSION + "/" + uri.substring(PREFIX.length());
        return () -> {
            var stream = PinnedBusinessProfileValidator.class.getResourceAsStream(resource);
            if (stream == null) {
                throw new IllegalStateException("Missing pinned discovery schema resource");
            }
            return stream;
        };
    }

    @Override
    public void validate(JsonNode profile) {
        if (profile == null || !schema.validate(profile).isEmpty()) {
            throw new IllegalStateException("UCP business profile does not match the pinned schema");
        }
        JsonNode ucp = profile.path("ucp");
        verifyPaymentHandlerAuthorities(ucp.path("payment_handlers"));
        verifyCapabilityAuthorities(ucp.path("capabilities"));
    }

    private static void verifyPaymentHandlerAuthorities(JsonNode handlers) {
        if (handlers == null || !handlers.isObject()) {
            return;
        }
        handlers.properties().forEach(entry -> {
            String name = entry.getKey();
            JsonNode entries = entry.getValue();
            if (!entries.isArray()) {
                throw new IllegalStateException("payment_handlers entry must be an array: " + name);
            }
            for (JsonNode handler : entries) {
                verifySpecUrl(name, handler.get("spec"));
                // A capability MUST declare a schema; a payment handler declares one only when
                // its handler defines it (overview, Authority Binding). A declared schema is
                // still bound to the handler's namespace authority.
                if (handler.hasNonNull("schema")) {
                    verifySchemaAuthority(name, handler.get("schema"));
                }
            }
        });
    }

    private static void verifyCapabilityAuthorities(JsonNode capabilities) {
        if (capabilities == null || !capabilities.isObject()) {
            return;
        }
        capabilities.properties().forEach(entry -> {
            String name = entry.getKey();
            JsonNode entries = entry.getValue();
            if (!entries.isArray()) {
                throw new IllegalStateException("capabilities entry must be an array: " + name);
            }
            for (JsonNode capability : entries) {
                verifySchemaAuthority(name, capability.get("schema"));
            }
        });
    }

    private static void verifySpecUrl(String name, JsonNode spec) {
        if (spec == null) {
            return;
        }
        if (!spec.isTextual()) {
            throw new IllegalStateException("Invalid spec URL for entity " + name);
        }
        URI uri;
        try {
            uri = URI.create(spec.asText());
        } catch (IllegalArgumentException ex) {
            throw new IllegalStateException("Invalid spec URL for entity " + name);
        }
        if (!uri.isAbsolute() || !"https".equalsIgnoreCase(uri.getScheme()) || uri.getHost() == null) {
            throw new IllegalStateException("Entity spec URL must be https: " + name);
        }
    }

    private static void verifySchemaAuthority(String name, JsonNode schemaNode) {
        if (schemaNode == null || !schemaNode.isTextual()) {
            throw new IllegalStateException("Entity schema URL is required: " + name);
        }
        URI uri;
        try {
            uri = URI.create(schemaNode.asText());
        } catch (IllegalArgumentException ex) {
            throw new IllegalStateException("Invalid schema URL for entity " + name);
        }
        if (!uri.isAbsolute() || !"https".equalsIgnoreCase(uri.getScheme())
                || uri.getRawUserInfo() != null || uri.getHost() == null || uri.getHost().isBlank()) {
            throw new IllegalStateException("Entity schema URL must be absolute https without userinfo: "
                    + name);
        }
        String host = uri.getHost().toLowerCase(Locale.ROOT);
        if (host.endsWith(".")) {
            host = host.substring(0, host.length() - 1);
        }
        String[] labels = host.split("\\.");
        if (labels.length < 2 || host.matches("[0-9.]+") || host.startsWith("[") || host.contains(":")) {
            throw new IllegalStateException("Entity schema host is not a registrable domain: " + name);
        }
        String authorityPrefix = Arrays.stream(labels)
                .reduce((a, b) -> b + "." + a)
                .orElse(host);
        if (!name.equals(authorityPrefix) && !name.startsWith(authorityPrefix + ".")) {
            throw new IllegalStateException("Entity schema URL is not bound to namespace: " + name);
        }
    }
}
