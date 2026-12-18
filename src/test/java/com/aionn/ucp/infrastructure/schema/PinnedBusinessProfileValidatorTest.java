package com.aionn.ucp.infrastructure.schema;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.aionn.ucp.adapter.rest.controller.DiscoveryController;
import com.aionn.ucp.adapter.rest.dto.response.BusinessProfileResponse;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class PinnedBusinessProfileValidatorTest {

    private final ObjectMapper mapper = new ObjectMapper();
    private final PinnedBusinessProfileValidator validator = new PinnedBusinessProfileValidator();

    @Test
    void validatesDiscoveryUsingRuntimeResources() {
        assertThatCode(() -> validator.validate(mapper.valueToTree(BusinessProfileResponse.discoveryOnly())))
                .doesNotThrowAnyException();
    }

    @Test
    void rejectsInvalidProfileWithoutIncludingPayloadInError() {
        ObjectNode profile = mapper.valueToTree(BusinessProfileResponse.discoveryOnly());
        ((ObjectNode) profile.get("ucp")).put("version", "sensitive-invalid-value");
        assertThatThrownBy(() -> validator.validate(profile))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("UCP business profile does not match the pinned schema");
    }

    @Test
    void validatesProfileWithAuthorityBoundHandlersAndCapabilities() {
        assertThatCode(() -> validator.validate(mapper.valueToTree(authorityProfile(
                "vn.id.tuantranpro.api.stripe_tokenizer",
                "https://api.tuantranpro.id.vn/ucp/schemas/stripe-tokenizer.json",
                "dev.ucp.shopping.checkout",
                "https://ucp.dev/schemas/shopping/checkout.json"))))
                .doesNotThrowAnyException();
    }

    @Test
    void rejectsHandlerWhoseSchemaHostDoesNotMatchNamespace() {
        assertThatThrownBy(() -> validator.validate(mapper.valueToTree(authorityProfile(
                "vn.id.tuantranpro.api.stripe_tokenizer",
                "https://evil.example/ucp/schemas/stripe-tokenizer.json",
                "dev.ucp.shopping.checkout",
                "https://ucp.dev/schemas/shopping/checkout.json"))))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("not bound");
    }

    @Test
    void rejectsHandlerWhoseNamespaceIsOnlyTextualPrefixOfHostAuthority() {
        assertThatThrownBy(() -> validator.validate(mapper.valueToTree(authorityProfile(
                "com.examplecorp.pay",
                "https://example.com/schemas/pay.json",
                "dev.ucp.shopping.checkout",
                "https://ucp.dev/schemas/shopping/checkout.json"))))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("not bound");
    }

    @Test
    void rejectsHandlerSchemaWithUserInfoEvenWhenHostMatches() {
        assertThatThrownBy(() -> validator.validate(mapper.valueToTree(authorityProfile(
                "vn.id.tuantranpro.api.stripe_tokenizer",
                "https://api.tuantranpro.id.vn@evil.example/stripe-tokenizer.json",
                "dev.ucp.shopping.checkout",
                "https://ucp.dev/schemas/shopping/checkout.json"))))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("without userinfo");
    }

    @Test
    void rejectsHandlerSpecUrlThatIsNotHttps() {
        BusinessProfileResponse valid = authorityProfile(
                "vn.id.tuantranpro.api.stripe_tokenizer",
                "https://api.tuantranpro.id.vn/ucp/schemas/stripe-tokenizer.json",
                "dev.ucp.shopping.checkout",
                "https://ucp.dev/schemas/shopping/checkout.json");
        Map<String, Object> handler = new java.util.LinkedHashMap<>();
        handler.put("id", "stripe_tokenizer");
        handler.put("version", BusinessProfileResponse.PROTOCOL_VERSION);
        handler.put("spec", "http://api.tuantranpro.id.vn/ucp/schemas/stripe-tokenizer.md");
        handler.put("schema", "https://api.tuantranpro.id.vn/ucp/schemas/stripe-tokenizer.json");
        BusinessProfileResponse profile = BusinessProfileResponse.of(
                BusinessProfileResponse.PROTOCOL_VERSION,
                Map.of(),
                valid.ucp().capabilities(),
                Map.of("vn.id.tuantranpro.api.stripe_tokenizer", List.of(handler)));

        assertThatThrownBy(() -> validator.validate(mapper.valueToTree(profile)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("spec URL must be https");
    }

    @Test
    void rejectsCapabilityWhoseSchemaHostDoesNotMatchNamespace() {
        assertThatThrownBy(() -> validator.validate(mapper.valueToTree(authorityProfile(
                "vn.id.tuantranpro.api.stripe_tokenizer",
                "https://api.tuantranpro.id.vn/ucp/schemas/stripe-tokenizer.json",
                "dev.ucp.shopping.checkout",
                "https://evil.example/schemas/checkout.json"))))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("not bound");
    }

    private static BusinessProfileResponse authorityProfile(String handlerKey, String handlerSchema,
            String capabilityKey, String capabilitySchema) {
        Map<String, Object> handler = Map.of(
                "id", "stripe_tokenizer",
                "version", BusinessProfileResponse.PROTOCOL_VERSION,
                "spec", "https://api.tuantranpro.id.vn/ucp/schemas/stripe-tokenizer.md",
                "schema", handlerSchema);
        Map<String, Object> capability = Map.of(
                "version", BusinessProfileResponse.PROTOCOL_VERSION,
                "schema", capabilitySchema);
        return BusinessProfileResponse.of(
                BusinessProfileResponse.PROTOCOL_VERSION,
                Map.of(),
                Map.of(capabilityKey, List.of(capability)),
                Map.of(handlerKey, List.of(handler)));
    }

    @Test
    void preventsDiscoveryConstructionWhenValidationFails() {
        assertThatThrownBy(() -> new DiscoveryController(profile -> {
            throw new IllegalStateException("Invalid profile");
        })).isInstanceOf(IllegalStateException.class).hasMessage("Invalid profile");
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "https://example.com/schema.json",
            "https://ucp.dev/schemas/unknown.json",
            "https://ucp.dev/schemas/../profile.json",
            "file:///profile.json",
            "classpath:profile.json"
    })
    void rejectsUnregisteredSchemaLocations(String uri) {
        assertThatThrownBy(() -> PinnedBusinessProfileValidator.loadSchema(uri))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("Schema is not in the pinned discovery registry");
    }
}
