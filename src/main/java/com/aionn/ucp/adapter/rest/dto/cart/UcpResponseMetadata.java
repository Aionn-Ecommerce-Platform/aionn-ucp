package com.aionn.ucp.adapter.rest.dto.cart;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.List;
import java.util.Map;

@JsonInclude(JsonInclude.Include.NON_NULL)
public record UcpResponseMetadata(
        @JsonProperty("version") String version,
        @JsonProperty("status") String status,
        @JsonProperty("capabilities") Map<String, List<Map<String, Object>>> capabilities,
        @JsonProperty("payment_handlers") Map<String, List<Map<String, Object>>> paymentHandlers) {

    public UcpResponseMetadata(String version, String status,
            Map<String, List<Map<String, Object>>> capabilities) {
        this(version, status, capabilities, null);
    }

    public static UcpResponseMetadata success(String version) {
        return new UcpResponseMetadata(version, "success", null, null);
    }

    /**
     * Successful response metadata that lists the capabilities active for the response
     * (overview, Business Requirements: every response carries {@code ucp.capabilities}).
     */
    public static UcpResponseMetadata success(String version, String... activeCapabilities) {
        return new UcpResponseMetadata(version, "success", activeCapabilities(version, activeCapabilities), null);
    }

    private static Map<String, List<Map<String, Object>>> activeCapabilities(String version, String... names) {
        Map<String, List<Map<String, Object>>> capabilities = new java.util.LinkedHashMap<>();
        for (String name : names) {
            capabilities.put(name, List.of(Map.of("version", version)));
        }
        return capabilities;
    }





    public static UcpResponseMetadata checkoutSuccess(String version) {
        return checkoutSuccess(version, "test");
    }

    public static UcpResponseMetadata checkoutSuccess(String version, String environment) {
        return checkoutSuccess(version, environment, false);
    }

    public static UcpResponseMetadata checkoutSuccess(String version, String environment, boolean includeMockHandler) {
        Map<String, List<Map<String, Object>>> capabilities = new java.util.LinkedHashMap<>();
        capabilities.put("dev.ucp.shopping.checkout", List.of(Map.of("version", version)));
        capabilities.put("dev.ucp.shopping.discount", List.of(Map.of("version", version)));
        capabilities.put("dev.ucp.common.payment.authentication", List.of(
                Map.of("version", version, "extends", "dev.ucp.shopping.checkout")));
        capabilities.put("dev.ucp.shopping.fulfillment", List.of(
                Map.of("version", version, "extends", "dev.ucp.shopping.checkout")));
        return new UcpResponseMetadata(version, "success", capabilities,
                com.aionn.ucp.application.UcpPaymentHandlers.registry(version, environment, includeMockHandler));
    }
}
