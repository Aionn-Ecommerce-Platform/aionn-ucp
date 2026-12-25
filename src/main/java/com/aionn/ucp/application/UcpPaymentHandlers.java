package com.aionn.ucp.application;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public final class UcpPaymentHandlers {

    public static final String STRIPE_HANDLER_KEY = "vn.id.tuantranpro.stripe_tokenizer";
    public static final String STRIPE_HANDLER_ID = "stripe_tokenizer";
    public static final String SAVED_CARD_CREDENTIAL_TYPE = "saved_payment_method";
    public static final String STRIPE_SPEC_URL = "https://tuantranpro.id.vn/ucp/schemas/stripe-tokenizer.md";
    public static final String STRIPE_SCHEMA_URL = "https://tuantranpro.id.vn/ucp/schemas/stripe-tokenizer.json";
    public static final String VNPAY_HANDLER_KEY = "vn.id.tuantranpro.vnpay";
    public static final String VNPAY_HANDLER_ID = "vnpay";
    public static final String VNPAY_SPEC_URL = "https://tuantranpro.id.vn/ucp/schemas/vnpay.md";
    public static final String VNPAY_SCHEMA_URL = "https://tuantranpro.id.vn/ucp/schemas/vnpay.json";
    public static final String COD_HANDLER_KEY = "vn.id.tuantranpro.cod";
    public static final String COD_HANDLER_ID = "cod";
    public static final String COD_SPEC_URL = "https://tuantranpro.id.vn/ucp/schemas/cod.md";
    public static final String COD_SCHEMA_URL = "https://tuantranpro.id.vn/ucp/schemas/cod.json";
    /** UCP sample mock handler used by the official conformance suite (never charges). */
    // Handler keys advertised before the documents moved to the storefront domain. Platforms may
    // still submit them from a cached discovery profile, so they keep being accepted.
    public static final String LEGACY_STRIPE_HANDLER_KEY = "vn.id.tuantranpro.api.stripe_tokenizer";
    public static final String LEGACY_VNPAY_HANDLER_KEY = "vn.id.tuantranpro.api.vnpay";
    public static final String LEGACY_COD_HANDLER_KEY = "vn.id.tuantranpro.api.cod";
    public static final String MOCK_HANDLER_KEY = "dev.mock.payment_handler";
    public static final String MOCK_HANDLER_ID = "mock_payment_handler";
    public static final String MOCK_SUCCESS_TOKEN = "success_token";

    private UcpPaymentHandlers() {
    }

    public static boolean isMockHandler(String handlerId) {
        return MOCK_HANDLER_ID.equals(handlerId) || MOCK_HANDLER_KEY.equals(handlerId);
    }

    /**
     * The conformance mock handler. It declares no {@code spec}/{@code schema}: the business
     * payment-handler schema does not require them and the sample handler publishes no document.
     */
    public static Map<String, Object> mockHandler(String version) {
        Map<String, Object> handler = new LinkedHashMap<>();
        handler.put("id", MOCK_HANDLER_ID);
        handler.put("version", version);
        handler.put("available_instruments", List.of(Map.of("type", "card")));
        handler.put("config", Map.of());
        return handler;
    }

    public static Map<String, List<Map<String, Object>>> registry(String version, String environment,
            boolean includeMock) {
        Map<String, List<Map<String, Object>>> handlers = registry(version, environment);
        if (includeMock) {
            handlers.put(MOCK_HANDLER_KEY, List.of(mockHandler(version)));
        }
        return handlers;
    }

    public static boolean isStripeHandler(String handlerId) {
        return STRIPE_HANDLER_ID.equals(handlerId) || STRIPE_HANDLER_KEY.equals(handlerId)
                || LEGACY_STRIPE_HANDLER_KEY.equals(handlerId);
    }

    public static boolean isVnpayHandler(String handlerId) {
        return VNPAY_HANDLER_ID.equals(handlerId) || VNPAY_HANDLER_KEY.equals(handlerId)
                || LEGACY_VNPAY_HANDLER_KEY.equals(handlerId);
    }

    public static boolean isCodHandler(String handlerId) {
        return COD_HANDLER_ID.equals(handlerId) || COD_HANDLER_KEY.equals(handlerId)
                || LEGACY_COD_HANDLER_KEY.equals(handlerId);
    }

    public static Map<String, Object> stripeHandler(String version, String environment) {
        Map<String, Object> handler = new LinkedHashMap<>();
        handler.put("id", STRIPE_HANDLER_ID);
        handler.put("version", version);
        handler.put("spec", STRIPE_SPEC_URL);
        handler.put("schema", STRIPE_SCHEMA_URL);
        handler.put("available_instruments", List.of(Map.of("type", "card")));
        Map<String, Object> config = new LinkedHashMap<>();
        config.put("provider", "stripe");
        config.put("environment", environment == null || environment.isBlank() ? "test" : environment);
        config.put("credential_type", SAVED_CARD_CREDENTIAL_TYPE);
        config.put("handler_id", STRIPE_HANDLER_ID);
        handler.put("config", config);
        return handler;
    }

    public static Map<String, Object> stripeHandler(String version) {
        return stripeHandler(version, "test");
    }

    public static Map<String, List<Map<String, Object>>> registry(String version, String environment) {
        Map<String, List<Map<String, Object>>> handlers = new LinkedHashMap<>();
        handlers.put(STRIPE_HANDLER_KEY, List.of(stripeHandler(version, environment)));
        handlers.put(VNPAY_HANDLER_KEY, List.of(vnpayHandler(version)));
        handlers.put(COD_HANDLER_KEY, List.of(codHandler(version)));
        return handlers;
    }

    public static Map<String, Object> vnpayHandler(String version) {
        Map<String, Object> handler = new LinkedHashMap<>();
        handler.put("id", VNPAY_HANDLER_ID);
        handler.put("version", version);
        handler.put("spec", VNPAY_SPEC_URL);
        handler.put("schema", VNPAY_SCHEMA_URL);
        handler.put("available_instruments", List.of(Map.of("type", "bank")));
        Map<String, Object> config = new LinkedHashMap<>();
        config.put("provider", "vnpay");
        config.put("credential_type", "vnpay_redirect");
        config.put("handler_id", VNPAY_HANDLER_ID);
        handler.put("config", config);
        return handler;
    }

    public static Map<String, Object> codHandler(String version) {
        Map<String, Object> handler = new LinkedHashMap<>();
        handler.put("id", COD_HANDLER_ID);
        handler.put("version", version);
        handler.put("spec", COD_SPEC_URL);
        handler.put("schema", COD_SCHEMA_URL);
        handler.put("available_instruments", List.of(Map.of("type", "cash")));
        Map<String, Object> config = new LinkedHashMap<>();
        config.put("provider", "cod");
        config.put("handler_id", COD_HANDLER_ID);
        handler.put("config", config);
        return handler;
    }

    public static Map<String, List<Map<String, Object>>> checkoutRegistry(String version) {
        return checkoutRegistry(version, "test");
    }

    public static Map<String, List<Map<String, Object>>> checkoutRegistry(String version, String environment) {
        return registry(version, environment);
    }
}
