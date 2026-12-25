package com.aionn.ucp.application;






public final class UcpProtocolConstants {

    public static final String VERSION = "2026-08-25";
    public static final String SCHEMA_PREFIX = "https://ucp.dev/schemas/";
    public static final String DEFAULT_MARKET_CURRENCY = "VND";

    public static final String CART_SCHEMA_URI = SCHEMA_PREFIX + "shopping/cart.json";
    public static final String CHECKOUT_SCHEMA_URI = SCHEMA_PREFIX + "shopping/checkout.json";
    public static final String ORDER_SCHEMA_URI = SCHEMA_PREFIX + "shopping/order.json";
    public static final String CATALOG_SEARCH_SCHEMA_URI =
            SCHEMA_PREFIX + "shopping/catalog_search.json#/$defs/search_response";
    public static final String CATALOG_LOOKUP_SCHEMA_URI =
            SCHEMA_PREFIX + "shopping/catalog_lookup.json#/$defs/lookup_response";
    public static final String GET_PRODUCT_SCHEMA_URI =
            SCHEMA_PREFIX + "shopping/catalog_lookup.json#/$defs/get_product_response";


    public static final int IDEMPOTENCY_TTL_SECONDS = 3600;






    public static final String HEADER_SUBJECT = "X-UCP-Subject";

    public static final String ATTR_PLATFORM_ID = "ucp.platformId";
    public static final String ATTR_AGENT_ID = "ucp.agentId";
    public static final String ATTR_AGENT_OWNER_ID = "ucp.agentOwnerId";
    public static final String ATTR_AGENT_PERMISSIONS = "ucp.agentPermissions";


    public static final String PLATFORM_PRINCIPAL_PREFIX = "ucp:platform:";
    /** Principal of a platform shopping as a guest without any credential (guest access policy). */
    public static final String GUEST_PRINCIPAL = "ucp:guest";

    private UcpProtocolConstants() {
    }
}
