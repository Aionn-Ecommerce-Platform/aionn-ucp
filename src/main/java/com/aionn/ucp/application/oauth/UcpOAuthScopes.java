package com.aionn.ucp.application.oauth;

import com.aionn.ucp.application.policy.UcpScopePolicy;

import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * User-authenticated scopes offered through identity linking, in the UCP wire format
 * {@code {capability}:{scope}}, and their mapping onto the internal permissions that
 * {@link UcpScopePolicy} enforces for REST endpoints and MCP tools.
 */
public final class UcpOAuthScopes {

    public static final String CART_MANAGE = "dev.ucp.shopping.cart:manage";
    public static final String CHECKOUT_MANAGE = "dev.ucp.shopping.checkout:manage";
    public static final String ORDER_READ = "dev.ucp.shopping.order:read";

    public record ScopeDefinition(String scope, String description, Set<String> permissions) {
    }

    private static final Map<String, ScopeDefinition> DEFINITIONS = new LinkedHashMap<>();

    static {
        define(CART_MANAGE, "View and update your shopping cart.",
                UcpScopePolicy.CART_READ, UcpScopePolicy.CART_WRITE);
        // Checkout covers create/update/complete/cancel; saved payment methods and vouchers
        // are read as part of completing a checkout.
        define(CHECKOUT_MANAGE, "Create checkouts and place orders on your behalf.",
                UcpScopePolicy.CHECKOUT_READ, UcpScopePolicy.CHECKOUT_WRITE,
                UcpScopePolicy.CHECKOUT_COMPLETE, UcpScopePolicy.ACCOUNT_READ);
        define(ORDER_READ, "View your orders and their status.", UcpScopePolicy.ORDER_READ);
    }

    private UcpOAuthScopes() {
    }

    private static void define(String scope, String description, String... permissions) {
        DEFINITIONS.put(scope, new ScopeDefinition(scope, description, Set.of(permissions)));
    }

    public static List<ScopeDefinition> all() {
        return List.copyOf(DEFINITIONS.values());
    }

    public static List<String> supported() {
        return List.copyOf(DEFINITIONS.keySet());
    }

    public static boolean isSupported(String scope) {
        return DEFINITIONS.containsKey(scope);
    }

    public static ScopeDefinition definition(String scope) {
        return DEFINITIONS.get(scope);
    }

    /** Internal permissions granted by a set of OAuth scopes. */
    public static Set<String> permissionsFor(Collection<String> scopes) {
        Set<String> permissions = new LinkedHashSet<>();
        if (scopes != null) {
            for (String scope : scopes) {
                ScopeDefinition def = DEFINITIONS.get(scope);
                if (def != null) {
                    permissions.addAll(def.permissions());
                }
            }
        }
        return permissions;
    }

    /** OAuth scopes that would satisfy at least one of the required internal permissions. */
    public static Set<String> scopesGranting(Collection<String> requiredPermissions) {
        Set<String> scopes = new LinkedHashSet<>();
        if (requiredPermissions != null) {
            for (ScopeDefinition def : DEFINITIONS.values()) {
                if (requiredPermissions.stream().anyMatch(def.permissions()::contains)) {
                    scopes.add(def.scope());
                }
            }
        }
        return scopes;
    }

    /** Parses a space-delimited scope parameter (RFC 6749 §3.3), preserving order. */
    public static List<String> parse(String scopeParam) {
        if (scopeParam == null || scopeParam.isBlank()) {
            return List.of();
        }
        Set<String> out = new LinkedHashSet<>();
        for (String s : scopeParam.trim().split("\\s+")) {
            if (!s.isBlank()) {
                out.add(s);
            }
        }
        return List.copyOf(out);
    }
}
