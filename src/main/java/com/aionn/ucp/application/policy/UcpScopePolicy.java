package com.aionn.ucp.application.policy;

import java.util.LinkedHashSet;
import java.util.Set;






public final class UcpScopePolicy {

    public static final String CART_READ = "ucp.cart.read";
    public static final String CART_WRITE = "ucp.cart.write";
    public static final String CHECKOUT_READ = "ucp.checkout.read";
    public static final String CHECKOUT_WRITE = "ucp.checkout.write";
    public static final String CHECKOUT_COMPLETE = "ucp.checkout.complete";
    public static final String ORDER_READ = "ucp.order.read";
    public static final String ACCOUNT_READ = "ucp.account.read";
    public static final String IDENTITY_LINK = "ucp.identity.link";
    public static final String FULL_ACCESS = "ucp.full";


    public static final String BASIC = "scope:basic";
    public static final String FULL = "scope:full";

    private static final Set<String> BASIC_SCOPES = Set.of(CART_READ, CHECKOUT_READ, ORDER_READ);
    private static final Set<String> CATALOG_SCOPES = Set.of();
    private static final Set<String> UNKNOWN_PROTECTED_SCOPES = Set.of(FULL_ACCESS);
    private static final Set<String> MCP_ENDPOINT_SCOPES = Set.of();

    private UcpScopePolicy() {
    }

    // Maps an MCP tool call to the same scopes the equivalent REST endpoint requires.
    public static Set<String> requiredScopesForMcpTool(String toolName) {
        if (toolName == null) {
            return UNKNOWN_PROTECTED_SCOPES;
        }
        return switch (toolName) {
            case "search_catalog", "lookup_catalog", "get_product" -> CATALOG_SCOPES;
            case "get_cart" -> Set.of(CART_READ, "READ_CART");
            case "create_cart", "update_cart", "cancel_cart" ->
                Set.of(CART_WRITE, "WRITE_CART");
            case "create_checkout", "update_checkout", "cancel_checkout" ->
                Set.of(CHECKOUT_WRITE, "WRITE_CART");
            case "get_checkout" -> Set.of(CHECKOUT_READ, "READ_CART");
            case "complete_checkout" -> Set.of(CHECKOUT_COMPLETE, "PLACE_ORDERS");
            case "get_order" -> Set.of(ORDER_READ, "READ_ORDERS");
            case "list_payment_methods", "list_my_vouchers" -> Set.of(ACCOUNT_READ, "READ_PROFILE");
            default -> UNKNOWN_PROTECTED_SCOPES;
        };
    }

    public static Set<String> requiredScopes(String method, String path) {
        if (path == null) {
            return UNKNOWN_PROTECTED_SCOPES;
        }
        String normalized = path.toLowerCase();
        if (normalized.startsWith("/ucp/v1/catalog") || normalized.startsWith("/ucp/catalog")) {
            return CATALOG_SCOPES;
        }
        // The MCP endpoint authenticates the credential here; each tool call enforces its own scope.
        if (normalized.equals("/ucp/mcp") || normalized.startsWith("/ucp/mcp/")) {
            return MCP_ENDPOINT_SCOPES;
        }
        if (normalized.startsWith("/ucp/v1/carts") || normalized.startsWith("/ucp/carts")) {
            return isWrite(method, normalized) ? Set.of(CART_WRITE, "WRITE_CART")
                    : Set.of(CART_READ, "READ_CART");
        }
        if (normalized.startsWith("/ucp/v1/checkout-sessions")
                || normalized.startsWith("/ucp/checkout-sessions")) {
            if (normalized.endsWith("/complete")) {
                return Set.of(CHECKOUT_COMPLETE, "PLACE_ORDERS");
            }
            return isWrite(method, normalized) ? Set.of(CHECKOUT_WRITE, "WRITE_CART")
                    : Set.of(CHECKOUT_READ, "READ_CART");
        }
        if (normalized.startsWith("/ucp/v1/orders") || normalized.startsWith("/ucp/orders")) {
            return Set.of(ORDER_READ, "READ_ORDERS");
        }
        if (normalized.startsWith("/ucp/v1/identity") || normalized.startsWith("/ucp/identity")) {
            return Set.of(IDENTITY_LINK, "READ_PROFILE");
        }
        return UNKNOWN_PROTECTED_SCOPES;
    }

    public static boolean allows(Set<String> granted, Set<String> required) {
        if (required == null || required.isEmpty()) {
            return true;
        }
        if (granted == null || granted.isEmpty()) {
            return false;
        }
        Set<String> effective = expand(granted);
        if (effective.contains(FULL_ACCESS) || effective.contains("*")) {
            return true;
        }
        return required.stream().anyMatch(effective::contains);
    }






    private static Set<String> expand(Set<String> granted) {
        if (!granted.contains(BASIC) && !granted.contains(FULL)) {
            return granted;
        }
        Set<String> effective = new LinkedHashSet<>(granted);
        if (granted.contains(BASIC)) {
            effective.addAll(BASIC_SCOPES);
        }
        if (granted.contains(FULL)) {
            effective.add(FULL_ACCESS);
        }
        return effective;
    }

    private static boolean isWrite(String method, String path) {
        return path.endsWith("/cancel")
                || "POST".equalsIgnoreCase(method)
                || "PUT".equalsIgnoreCase(method)
                || "PATCH".equalsIgnoreCase(method)
                || "DELETE".equalsIgnoreCase(method);
    }
}
