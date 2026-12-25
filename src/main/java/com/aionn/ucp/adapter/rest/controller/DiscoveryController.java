package com.aionn.ucp.adapter.rest.controller;

import java.util.LinkedHashMap;
import java.util.List;

import com.aionn.ucp.adapter.rest.dto.response.BusinessProfileResponse;
import com.aionn.ucp.application.oauth.UcpOAuthScopes;
import com.aionn.ucp.application.port.out.BusinessProfileValidationPort;
import com.aionn.ucp.application.port.out.UcpSigningPort;
import com.aionn.ucp.infrastructure.config.UcpPolicyProperties;
import com.aionn.ucp.infrastructure.config.UcpProperties;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.Map;
import org.springframework.http.MediaType;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class DiscoveryController {

        private static final String KEY_VERSION = "version";
        private static final String KEY_SCHEMA = "schema";
        private final BusinessProfileResponse profile;

        @Autowired
        public DiscoveryController(BusinessProfileValidationPort validator,
                        @Autowired(required = false) UcpProperties properties,
                        @Autowired(required = false) UcpSigningPort signingPort,
                        @Autowired(required = false) UcpPolicyProperties policy) {
                UcpPolicyProperties effectivePolicy = policy != null ? policy : UcpPolicyProperties.defaults();
                String version = properties != null ? properties.version() : BusinessProfileResponse.PROTOCOL_VERSION;
                UcpProperties.Capabilities caps = (properties != null) ? properties.capabilities() : null;
                String endpoint = properties != null ? properties.restEndpoint() : null;
                if (endpoint == null || endpoint.isBlank()) {
                        caps = null; // cannot advertise services without a real endpoint
                }

                Map<String, Object> services = buildServices(caps, version, endpoint);
                Map<String, Object> capabilities = buildCapabilities(caps, version, effectivePolicy.guestAccess());
                Map<String, Object> paymentHandlers = caps == null
                        ? Map.of()
                        : new LinkedHashMap<>(com.aionn.ucp.application.UcpPaymentHandlers.registry(version,
                                properties.paymentHandlerEnvironment(), effectivePolicy.mockPaymentHandler()));

                List<Map<String, Object>> signingKeys = signingPort == null ? List.of() : signingPort.publicJwks();
                profile = BusinessProfileResponse.of(version, services, capabilities, paymentHandlers, signingKeys);
                validator.validate(new ObjectMapper().valueToTree(profile));
        }

        private static Map<String, Object> buildServices(UcpProperties.Capabilities caps, String version,
                        String endpoint) {
                Map<String, Object> services = new LinkedHashMap<>();
                if (caps == null) {
                        return services;
                }
                if (caps.cart() || caps.checkout() || caps.catalog() || caps.order()) {
                        Map<String, Object> restService = Map.of(
                                        KEY_VERSION, version, "transport", "rest", "endpoint", endpoint);
                        Map<String, Object> mcpService = new LinkedHashMap<>();
                        mcpService.put(KEY_VERSION, version);
                        mcpService.put("transport", "mcp");
                        mcpService.put("spec", "https://ucp.dev/" + version + "/specification/overview");
                        mcpService.put("schema", "https://ucp.dev/" + version
                                        + "/services/shopping/mcp.openrpc.json");
                        mcpService.put("endpoint", mcpEndpoint(endpoint));
                        services.put("dev.ucp.shopping", List.of(restService, mcpService));
                }
                if (caps.identityLinking()) {
                        services.put("dev.ucp.common", List.of(
                                        Map.of(KEY_VERSION, version, "transport", "rest", "endpoint", endpoint)));
                }
                return services;
        }

        private static Map<String, Object> buildCapabilities(UcpProperties.Capabilities caps, String version,
                        boolean guestAccess) {
                Map<String, Object> capabilities = new LinkedHashMap<>();
                if (caps == null) {
                        return capabilities;
                }
                if (caps.identityLinking()) {
                        // config.scopes lists the scopes that GATE operations behind a user identity
                        // token. With guest access, carts, checkouts and guest orders are open to
                        // platforms without a user, so no scope gates them; the scopes stay in the
                        // OAuth scopes_supported vocabulary as the optional, user-authenticated layer.
                        Map<String, Object> scopes = new LinkedHashMap<>();
                        if (!guestAccess) {
                                for (UcpOAuthScopes.ScopeDefinition def : UcpOAuthScopes.all()) {
                                        scopes.put(def.scope(),
                                                        Map.of("description", Map.of("plain", def.description())));
                                }
                        }
                        Map<String, Object> entry = new LinkedHashMap<>();
                        entry.put(KEY_VERSION, version);
                        entry.put(KEY_SCHEMA, schemaUrl(version, "common/identity_linking.json"));
                        entry.put("config", Map.of("scopes", scopes));
                        capabilities.put("dev.ucp.common.identity_linking", List.of(entry));
                }
                if (caps.cart()) {
                        capabilities.put("dev.ucp.shopping.cart",
                                        capabilityEntry(version, schemaUrl(version, "shopping/cart.json")));
                }
                if (caps.checkout()) {
                        capabilities.put("dev.ucp.shopping.checkout",
                                        capabilityEntry(version, schemaUrl(version, "shopping/checkout.json")));
                        capabilities.put("dev.ucp.shopping.discount",
                                        capabilityEntry(version, schemaUrl(version, "shopping/discount.json")));
                        Map<String, Object> paymentAuth = new LinkedHashMap<>();
                        paymentAuth.put(KEY_VERSION, version);
                        paymentAuth.put("extends", "dev.ucp.shopping.checkout");
                        paymentAuth.put("spec", "https://ucp.dev/" + version
                                        + "/specification/payment/extensions/authentication");
                        paymentAuth.put(KEY_SCHEMA, schemaUrl(version, "common/payment_authentication.json"));
                        capabilities.put("dev.ucp.common.payment.authentication", List.of(paymentAuth));
                        // Shipping destinations and the store's delivery option are negotiated on the
                        // checkout (fulfillment.methods); every order ships.
                        Map<String, Object> fulfillment = new LinkedHashMap<>();
                        fulfillment.put(KEY_VERSION, version);
                        fulfillment.put("extends", "dev.ucp.shopping.checkout");
                        fulfillment.put(KEY_SCHEMA, schemaUrl(version, "shopping/fulfillment.json"));
                        capabilities.put("dev.ucp.shopping.fulfillment", List.of(fulfillment));
                }
                if (caps.catalog()) {
                        capabilities.put("dev.ucp.shopping.catalog.search",
                                        capabilityEntry(version,
                                                        schemaUrl(version, "shopping/catalog_search.json")));
                        capabilities.put("dev.ucp.shopping.catalog.lookup",
                                        capabilityEntry(version,
                                                        schemaUrl(version, "shopping/catalog_lookup.json")));
                }
                if (caps.order()) {
                        capabilities.put("dev.ucp.shopping.order",
                                        capabilityEntry(version, schemaUrl(version, "shopping/order.json")));
                }
                return capabilities;
        }

        private static List<Map<String, Object>> capabilityEntry(String version, String schema) {
                return List.of(Map.of(KEY_VERSION, version, KEY_SCHEMA, schema));
        }

        /** Published schema URL of a UCP-authored entity for the pinned release. */
        static String schemaUrl(String version, String path) {
                return "https://ucp.dev/" + version + "/schemas/" + path;
        }

        static String mcpEndpoint(String restEndpoint) {
                String base = restEndpoint.trim().replaceAll("/+$", "");
                if (base.endsWith("/v1")) {
                        base = base.substring(0, base.length() - 3);
                }
                return base + "/mcp";
        }

        public DiscoveryController(BusinessProfileValidationPort validator) {
                this(validator, null, null, null);
        }

        public DiscoveryController(BusinessProfileValidationPort validator, UcpProperties properties) {
                this(validator, properties, null, null);
        }

        public DiscoveryController(BusinessProfileValidationPort validator, UcpProperties properties,
                        UcpSigningPort signingPort) {
                this(validator, properties, signingPort, null);
        }

        @GetMapping(value = "/.well-known/ucp", produces = MediaType.APPLICATION_JSON_VALUE)
        public BusinessProfileResponse getProfile() {
                return profile;
        }
}
