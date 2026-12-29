package com.aionn.ucp.adapter.rest.controller;

import com.aionn.ucp.adapter.rest.dto.cart.request.UcpCartRequest;
import com.aionn.ucp.adapter.rest.dto.catalog.request.UcpCatalogLookupRequest;
import com.aionn.ucp.adapter.rest.dto.catalog.request.UcpCatalogSearchRequest;
import com.aionn.ucp.adapter.rest.dto.catalog.request.UcpProductDetailRequest;
import com.aionn.ucp.adapter.rest.dto.UcpMessage;
import com.aionn.ucp.adapter.rest.dto.checkout.request.UcpCheckoutRequest;
import com.aionn.ucp.adapter.rest.dto.response.UcpErrorResponse;
import com.aionn.ucp.adapter.rest.filter.UcpAgentAuthenticationFilter;
import com.aionn.ucp.adapter.rest.filter.UcpOAuthBearerFilter;
import com.aionn.ucp.adapter.rest.support.UcpCallerResolver;
import com.aionn.ucp.application.UcpProtocolConstants;
import com.aionn.ucp.application.account.UcpAccountApplicationService;
import com.aionn.ucp.application.cart.UcpCartApplicationService;
import com.aionn.ucp.application.catalog.UcpCatalogApplicationService;
import com.aionn.ucp.application.checkout.UcpCheckoutApplicationService;
import com.aionn.ucp.application.oauth.UcpOAuthScopes;
import com.aionn.ucp.application.oauth.UcpOAuthSettings;
import com.aionn.ucp.application.order.UcpOrderApplicationService;
import com.aionn.ucp.application.policy.UcpScopePolicy;
import com.aionn.ucp.application.port.out.commerce.UserRoleQueryPort;
import com.aionn.ucp.domain.exception.UcpProtocolException;
import com.aionn.ucp.infrastructure.config.UcpProperties;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.NullNode;
import jakarta.servlet.http.HttpServletRequest;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.aionn.ucp.infrastructure.web.idempotency.IdempotencyProperties;
import com.aionn.ucp.infrastructure.web.idempotency.IdempotencyRecord;
import com.aionn.ucp.infrastructure.web.idempotency.RedisIdempotencyStore;
import com.fasterxml.jackson.core.type.TypeReference;

// Streamable HTTP MCP binding for UCP shopping tools (JSON-RPC 2.0 over POST /ucp/mcp).
@Slf4j
@RestController
@RequiredArgsConstructor
@RequestMapping("/ucp/mcp")
public class UcpMcpController {

    private static final String DEFAULT_PROTOCOL_VERSION = "2025-06-18";
    private static final Set<String> SUPPORTED_PROTOCOL_VERSIONS = Set.of(
            "2024-11-05", "2025-03-26", "2025-06-18");
    private static final String SERVER_NAME = "aionn-ucp";
    private static final String SERVER_VERSION = "1.0.0";
    private static final String INSTRUCTIONS = String.join(" ",
            "Aionn Commerce UCP MCP server (storefront https://tuantranpro.id.vn).",
            "Authenticate with header X-UCP-Api-Key; the key acts as its owner account.",
            "Every UCP tool call carries meta: {'ucp-agent': {'profile': '<your platform profile URL>'}};",
            "cancel_cart, complete_checkout and cancel_checkout also need meta['idempotency-key'] (a new UUID,",
            "reused only to retry the same call). Existing resources are named by the top-level id argument and",
            "payloads go under cart, checkout or catalog.",
            "Buyer and shipping details are not stored on the server: pass buyer (first_name, last_name,",
            "email, phone_number) and fulfillment shipping destination in create_checkout arguments;",
            "ask the user if any required receiver detail is missing. Vietnamese addresses need a ward and",
            "province that resolve in the address database (for example address_locality 'Phuc Xa',",
            "address_region 'Ha Noi', address_country 'VN').",
            "When presenting catalog results to the user: show product title, variant option labels, current price",
            "(format VND like 1.982.000đ) and availability; when a variant has list_price (or the product has",
            "list_price_range), show it as the original price before discount and present price as the sale price.",
            "Never print internal identifiers in user-facing replies: product id, variant id, SKU, payment id,",
            "saved payment method id, or raw enum codes such as in_stock; say 'Còn hàng'/'Hết hàng' instead.",
            "Use ids only as tool arguments such as item.id for create_cart or credential.id for complete_checkout",
            "unless the user explicitly asks for an id. If product.rating is present, show the aggregate rating",
            "(e.g. 4.5/5, 12 đánh giá); UCP returns only aggregate rating, not review/comment text or sold counts,",
            "so never invent those. Use get_product when the user asks for product details/description.",
            "Before creating or updating a cart or checkout, call list_my_vouchers to show the buyer's saved",
            "vouchers (code, discount, scope, minimum order, expiry, usable state); ask which usable code to apply",
            "and pass selected codes in discounts.codes (up to 3: platform, shop, shipping). If list_my_vouchers",
            "returns insufficient_scope, skip wallet discovery and ask the buyer for voucher codes manually or",
            "continue without a voucher. Cart responses echo stored codes in discounts.codes; checkout responses",
            "show only codes applicable to the current items in discounts.applied (inapplicable codes are ignored),",
            "so tell the user when a code could not be applied and proceed without it. Never invent voucher codes",
            "For card payments use only cards saved on the buyer's Aionn account: call list_payment_methods, show",
            "brand and last 4 digits (e.g. 'VISA •••• 4242') and ask which card to use when several are saved;",
            "never show the method id. Pass the chosen id in complete_checkout credential",
            "{type:'saved_payment_method', id:'<id>'}. Never ask for raw card numbers or Stripe pm_ tokens.",
            "Always call a saved card 'thẻ Stripe đã lưu' (saved Stripe card) in user-facing replies, never just",
            "'thẻ đã lưu' or 'saved card'. When offering payment choices, say: 'Bạn muốn thanh toán bằng VNPay,",
            "COD, hay thẻ Stripe đã lưu?'.",
            "Payment handlers: vnpay (handler_id 'vnpay', type 'bank', no credential) -> complete_checkout",
            "returns status 'complete_in_progress' with continue_url; show continue_url to the user to pay in",
            "a browser, wait for confirmation, then poll get_checkout until 'completed' or 'canceled'.",
            "stripe_tokenizer pays with a saved Stripe card (thẻ Stripe đã lưu) credential",
            "{type:'saved_payment_method', id:'<id>'}: cards without 3DS complete immediately; 3DS returns",
            "status 'complete_in_progress' with a continue_url.",
            "cod (handler_id 'cod', type 'cash', no credential) completes immediately.",
            "Checkout status: complete_checkout is accepted only from ready_for_complete; an incomplete",
            "checkout needs buyer email and a shipping destination via update_checkout; when status is",
            "requires_escalation, show continue_url to the user and resolve the messages before retrying.",
            "Prices are in VND. Report checkout id, order id, status, total and",
            "https://tuantranpro.id.vn/orders/<orderId> when finished.");

    private final UcpCatalogApplicationService catalogService;
    private final UcpCartApplicationService cartService;
    private final UcpCheckoutApplicationService checkoutService;
    private final UcpOrderApplicationService orderService;
    private final UcpAccountApplicationService accountService;
    private final UcpCallerResolver callerResolver;
    private final UserRoleQueryPort userRoleQueryPort;
    private final ObjectMapper objectMapper;
    private final RedisIdempotencyStore idempotencyStore;
    private final IdempotencyProperties idempotencyProperties;
    private final UcpOAuthSettings oauthSettings;
    private final UcpProperties ucpProperties;

    private static final String IDEMPOTENCY_HEADER = "Idempotency-Key";
    /** UCP error registry codes for the MCP binding. */
    private static final int PROTOCOL_ERROR = -32000;
    private static final int DISCOVERY_ERROR = -32001;
    /** Tools that map 1:1 to UCP operations (mcp.openrpc.json); account helpers are Aionn tools. */
    private static final Set<String> UCP_OPERATION_TOOLS = Set.of(
            "search_catalog", "lookup_catalog", "get_product",
            "create_cart", "get_cart", "update_cart", "cancel_cart",
            "create_checkout", "get_checkout", "update_checkout", "complete_checkout", "cancel_checkout",
            "get_order");
    /** Final operations whose meta requires an idempotency key (mcp.openrpc.json). */
    private static final Set<String> IDEMPOTENCY_KEY_REQUIRED_TOOLS = Set.of(
            "cancel_cart", "complete_checkout", "cancel_checkout");
    private static final Set<String> MUTATING_TOOL_NAMES = Set.of(
            "create_cart", "update_cart", "cancel_cart",
            "create_checkout", "update_checkout", "complete_checkout", "cancel_checkout");

    @PostMapping(consumes = MediaType.APPLICATION_JSON_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<Object> handle(@RequestBody(required = false) String rawBody,
            Authentication authentication, HttpServletRequest request) {
        JsonNode root;
        try {
            root = objectMapper.readTree(rawBody == null ? "" : rawBody);
        } catch (Exception ex) {
            return jsonResponse(errorNode(NullNode.getInstance(), -32700, "Parse error"));
        }
        if (root == null || root.isMissingNode() || root.isNull()) {
            return jsonResponse(errorNode(NullNode.getInstance(), -32600, "Invalid Request"));
        }
        List<Map<String, Object>> responses = new ArrayList<>();
        boolean batch = root.isArray();
        if (batch) {
            if (root.isEmpty()) {
                return jsonResponse(errorNode(NullNode.getInstance(), -32600, "Invalid Request"));
            }
            for (JsonNode message : root) {
                Map<String, Object> response = processMessage(message, authentication, request);
                if (response != null) {
                    responses.add(response);
                }
            }
        } else {
            Map<String, Object> response = processMessage(root, authentication, request);
            if (response != null) {
                responses.add(response);
            }
        }
        if (responses.isEmpty()) {
            // JSON-RPC notifications (for example notifications/initialized) get 202 with no body.
            return ResponseEntity.status(HttpStatus.ACCEPTED).build();
        }
        Object payload = batch ? responses : responses.get(0);
        if (!batch) {
            Integer status = protocolErrorStatus(responses.get(0));
            if (status != null) {
                return ResponseEntity.status(status).contentType(MediaType.APPLICATION_JSON).body(payload);
            }
        }
        return jsonResponse(payload);
    }

    /**
     * UCP maps its protocol errors onto JSON-RPC codes and HTTP statuses (overview, Error Handling):
     * discovery errors such as a missing platform profile are -32001 with HTTP 400; an idempotency
     * key reused with a different payload is -32000 with HTTP 409.
     */
    private static Integer protocolErrorStatus(Map<String, Object> response) {
        if (!(response.get("error") instanceof Map<?, ?> error) || !(error.get("code") instanceof Number code)) {
            return null;
        }
        return switch (code.intValue()) {
            case DISCOVERY_ERROR -> HttpStatus.BAD_REQUEST.value();
            case PROTOCOL_ERROR -> HttpStatus.CONFLICT.value();
            default -> null;
        };
    }

    @GetMapping
    public ResponseEntity<Object> rejectGet() {
        // Server-initiated SSE streams are not offered; clients use request/response POST.
        return ResponseEntity.status(HttpStatus.METHOD_NOT_ALLOWED)
                .header("Allow", "POST, DELETE").build();
    }

    @DeleteMapping
    public ResponseEntity<Void> terminateSession() {
        // Stateless server: there is no server-side session to terminate.
        return ResponseEntity.noContent().build();
    }

    private Map<String, Object> processMessage(JsonNode message, Authentication authentication,
            HttpServletRequest request) {
        if (message == null || !message.isObject() || !message.has("jsonrpc")
                || !message.get("jsonrpc").isTextual() || !"2.0".equals(message.get("jsonrpc").asText())) {
            return errorNode(NullNode.getInstance(), -32600, "Invalid Request");
        }
        JsonNode id = message.get("id");
        if (id != null && (id.isNull() || (!id.isTextual() && !id.isNumber()))) {
            // JSON-RPC 2.0 forbids explicit null and non-string/number ids.
            return errorNode(NullNode.getInstance(), -32600, "Invalid Request");
        }
        boolean notification = id == null;
        JsonNode methodNode = message.get("method");
        if (methodNode == null || !methodNode.isTextual()) {
            return notification ? null : errorNode(id, -32600, "Invalid Request");
        }
        if (notification) {
            // Notifications such as notifications/initialized never receive a response.
            return null;
        }
        String method = methodNode.asText();
        JsonNode params = message.has("params") && message.get("params").isObject()
                ? message.get("params")
                : objectMapper.createObjectNode();
        try {
            Object result = switch (method) {
                case "initialize" -> initializeResult(params);
                case "ping" -> Map.of();
                case "tools/list" -> Map.of("tools", toolDefinitions());
                case "tools/call" -> callTool(params, authentication, request);
                case "resources/list" -> Map.of("resources", List.of());
                case "resources/templates/list" -> Map.of("resourceTemplates", List.of());
                case "prompts/list" -> Map.of("prompts", List.of());
                case "logging/setLevel" -> Map.of();
                default -> throw new JsonRpcException(-32601, "Method not found: " + method);
            };
            return resultNode(id, result);
        } catch (OAuthScopeException ex) {
            throw ex;
        } catch (JsonRpcException ex) {
            return errorNode(id, ex.code, ex.getMessage());
        } catch (RuntimeException ex) {
            log.warn("MCP request {} failed: {}", method, ex.getMessage());
            return errorNode(id, -32603, "Internal error");
        }
    }

    private Map<String, Object> initializeResult(JsonNode params) {
        String requestedVersion = params.path("protocolVersion").isTextual()
                ? params.path("protocolVersion").asText()
                : DEFAULT_PROTOCOL_VERSION;
        String negotiatedVersion = SUPPORTED_PROTOCOL_VERSIONS.contains(requestedVersion)
                ? requestedVersion
                : DEFAULT_PROTOCOL_VERSION;
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("protocolVersion", negotiatedVersion);
        result.put("capabilities", Map.of("tools", Map.of("listChanged", false)));
        result.put("serverInfo", Map.of("name", SERVER_NAME, "version", SERVER_VERSION));
        result.put("instructions", INSTRUCTIONS);
        return result;
    }

    private Map<String, Object> callTool(JsonNode params, Authentication authentication, HttpServletRequest request) {
        JsonNode nameNode = params.get("name");
        if (nameNode == null || !nameNode.isTextual() || nameNode.asText().isBlank()) {
            throw new JsonRpcException(-32602, "Tool name is required");
        }
        String toolName = nameNode.asText();
        if (!TOOL_NAMES.contains(toolName)) {
            throw new JsonRpcException(-32602, "Unknown tool: " + toolName);
        }
        Map<String, Object> arguments = toArguments(params.get("arguments"));
        if (UCP_OPERATION_TOOLS.contains(toolName)) {
            // MCP carries the platform profile in meta rather than the UCP-Agent header.
            request.setAttribute(com.aionn.ucp.application.port.out.UcpPlatformProfilePort.REQUEST_ATTRIBUTE,
                    requireUcpAgent(arguments));
        }
        try {
            String userId = callerResolver.resolveUserId(authentication, request);
            authorizeTool(toolName, userId, request);
            String clientKey = idempotencyKey(arguments, request);
            if (IDEMPOTENCY_KEY_REQUIRED_TOOLS.contains(toolName) && (clientKey == null || clientKey.isBlank())) {
                return toolError("idempotency_key_required",
                        "meta[\"idempotency-key\"] is required for " + toolName, "$.meta");
            }
            if (idempotencyProperties != null && idempotencyProperties.isEnabled()
                    && idempotencyStore != null
                    && clientKey != null && !clientKey.isBlank()
                    && MUTATING_TOOL_NAMES.contains(toolName)) {
                return callMutatingToolIdempotently(toolName, arguments, userId, request, clientKey.trim());
            }
            Object result = executeTool(toolName, arguments, userId);
            return successResult(result);
        } catch (OAuthScopeException ex) {
            // OAuth callers get an RFC 6750 / RFC 9728 challenge instead of a 200 tool error.
            throw ex;
        } catch (JsonRpcException ex) {
            // Protocol errors (for example an idempotency conflict) are JSON-RPC errors, not results.
            throw ex;
        } catch (McpToolException ex) {
            return toolError(ex.code, ex.getMessage(), null);
        } catch (UcpProtocolException ex) {
            return toolError(ex.getErrorCode(), ex.getMessage(), ex.getPath(), ex.getSeverity());
        } catch (RuntimeException ex) {
            log.warn("MCP tool {} failed: {}", toolName, ex.getMessage());
            return toolError("internal_error", "Tool execution failed: " + ex.getClass().getSimpleName(), null);
        }
    }

    private void authorizeTool(String toolName, String userId, HttpServletRequest request) {
        if ("complete_checkout".equals(toolName) && userRoleQueryPort != null && !isGuestCaller()
                && (userId == null || !userRoleQueryPort.hasRole(userId, "BUYER"))) {
            throw new McpToolException("buyer_role_required", "Checkout completion requires a buyer account");
        }
        if (("list_payment_methods".equals(toolName) || "list_my_vouchers".equals(toolName))
                && (userId == null || userId.isBlank()
                        || userId.startsWith(UcpProtocolConstants.PLATFORM_PRINCIPAL_PREFIX))) {
            throw new McpToolException("authentication_required",
                    "This tool requires an authenticated buyer account");
        }
        Object permissionsAttr = request.getAttribute(UcpAgentAuthenticationFilter.ATTR_AGENT_PERMISSIONS);
        if (permissionsAttr instanceof Set<?> rawPermissions) {
            Set<String> granted = new HashSet<>();
            for (Object permission : rawPermissions) {
                if (permission != null) {
                    granted.add(String.valueOf(permission));
                }
            }
            Set<String> required = UcpScopePolicy.requiredScopesForMcpTool(toolName);
            if (!UcpScopePolicy.allows(granted, required)) {
                if (isOAuthCaller()) {
                    throw new OAuthScopeException(required);
                }
                throw new McpToolException("insufficient_scope",
                        "Agent credential is missing a required scope: " + String.join(" ", required));
            }
        }
    }

    /** A credential-less platform admitted by the guest access policy (it places guest orders). */
    private static boolean isGuestCaller() {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        return authentication != null && authentication.getAuthorities().stream()
                .anyMatch(a -> UcpAgentAuthenticationFilter.ROLE_UCP_GUEST.equals(a.getAuthority()));
    }

    private static boolean isOAuthCaller() {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        return authentication != null && authentication.getAuthorities().stream()
                .anyMatch(a -> UcpOAuthBearerFilter.ROLE_UCP_OAUTH.equals(a.getAuthority()));
    }

    /** A linked-platform OAuth token called a tool outside its granted scopes. */
    public static final class OAuthScopeException extends RuntimeException {
        private final transient Set<String> requiredPermissions;

        public OAuthScopeException(Set<String> requiredPermissions) {
            super("insufficient_scope");
            this.requiredPermissions = Set.copyOf(requiredPermissions);
        }

        public Set<String> requiredPermissions() {
            return requiredPermissions;
        }
    }

    /** RFC 6750 / RFC 9728 challenge telling the OAuth client which scope to request. */
    @ExceptionHandler(OAuthScopeException.class)
    public ResponseEntity<Object> handleOAuthScope(OAuthScopeException ex) {
        String requiredScopes = String.join(" ", UcpOAuthScopes.scopesGranting(ex.requiredPermissions()));
        String issuer = oauthSettings != null ? oauthSettings.issuer() : "";
        StringBuilder challenge = new StringBuilder("Bearer");
        if (!issuer.isBlank()) {
            challenge.append(" realm=\"").append(issuer).append('"');
        }
        challenge.append(", error=\"insufficient_scope\"");
        if (!requiredScopes.isBlank()) {
            challenge.append(", scope=\"").append(requiredScopes).append('"');
        }
        if (oauthSettings != null) {
            challenge.append(", resource_metadata=\"")
                    .append(oauthSettings.protectedResourceMetadataUrl("/ucp/mcp")).append('"');
        }
        String version = ucpProperties != null ? ucpProperties.version() : UcpProtocolConstants.VERSION;
        UcpErrorResponse body = UcpErrorResponse.of(version, "insufficient_scope",
                requiredScopes.isBlank()
                        ? "The access token is missing a required scope"
                        : "The access token requires scopes: " + requiredScopes,
                UcpMessage.SEVERITY_REQUIRES_BUYER_REVIEW);
        return ResponseEntity.status(HttpStatus.FORBIDDEN)
                .header(HttpHeaders.WWW_AUTHENTICATE, challenge.toString())
                .contentType(MediaType.APPLICATION_JSON)
                .body(body);
    }

    private Object executeTool(String toolName, Map<String, Object> arguments, String userId) {
        return switch (toolName) {
            case "search_catalog" -> catalogService.searchCatalog(
                    convert(payload(arguments, "catalog"), UcpCatalogSearchRequest.class));
            case "lookup_catalog" -> catalogService.lookupCatalog(
                    convert(payload(arguments, "catalog"), UcpCatalogLookupRequest.class));
            case "get_product" -> catalogService.getProduct(
                    convert(productPayload(arguments), UcpProductDetailRequest.class));
            case "create_cart" -> cartService.createCart(
                    convert(payload(arguments, "cart"), UcpCartRequest.class), userId);
            case "get_cart" -> cartService.getCart(resourceId(arguments, "cart_id"), userId);
            case "update_cart" -> cartService.updateCart(resourceId(arguments, "cart_id"),
                    convert(withoutKey(payload(arguments, "cart"), "cart_id"), UcpCartRequest.class), userId);
            case "cancel_cart" -> cartService.cancelCart(resourceId(arguments, "cart_id"), userId);
            case "create_checkout" -> checkoutService.createCheckout(
                    convert(payload(arguments, "checkout"), UcpCheckoutRequest.class), userId);
            case "get_checkout" -> checkoutService.getCheckout(
                    resourceId(arguments, "checkout_id"), userId);
            case "update_checkout" -> checkoutService.updateCheckout(
                    resourceId(arguments, "checkout_id"),
                    convert(withoutKey(payload(arguments, "checkout"), "checkout_id"), UcpCheckoutRequest.class),
                    userId);
            case "complete_checkout" -> checkoutService.completeCheckout(
                    resourceId(arguments, "checkout_id"),
                    convert(withoutKey(payload(arguments, "checkout"), "checkout_id"), UcpCheckoutRequest.class),
                    userId);
            case "cancel_checkout" -> checkoutService.cancelCheckout(
                    resourceId(arguments, "checkout_id"), userId);
            case "get_order" -> orderService.getOrder(resourceId(arguments, "order_id"), userId);
            case "list_payment_methods" -> accountService.listPaymentMethods(userId);
            case "list_my_vouchers" -> accountService.listVouchers(userId,
                    optionalText(arguments, "status"),
                    optionalInt(arguments, "page", 0, 0, Integer.MAX_VALUE),
                    optionalInt(arguments, "limit", 20, 1, 50));
            default -> throw new McpToolException("unknown_tool", "Unknown tool: " + toolName);
        };
    }

    /** get_product nests {@code id} under {@code catalog}; a legacy flat call puts it at the top. */
    private static Map<String, Object> productPayload(Map<String, Object> arguments) {
        if (arguments.get("catalog") instanceof Map<?, ?>) {
            return payload(arguments, "catalog");
        }
        Map<String, Object> flat = new LinkedHashMap<>(arguments);
        flat.remove("meta");
        return flat;
    }

    private static Map<String, Object> withoutKey(Map<String, Object> map, String key) {
        if (!map.containsKey(key)) {
            return map;
        }
        Map<String, Object> copy = new LinkedHashMap<>(map);
        copy.remove(key);
        return copy;
    }

    private Map<String, Object> callMutatingToolIdempotently(String toolName, Map<String, Object> arguments,
            String userId, HttpServletRequest request, String clientKey) {
        String scope = callerScope(userId, request);
        // Hash a canonical form (map keys sorted at every level) so a retry that only reorders
        // object members still counts as the same request and replays the stored response.
        String argumentsJson;
        try {
            argumentsJson = objectMapper.writeValueAsString(canonicalize(arguments));
        } catch (Exception ex) {
            argumentsJson = String.valueOf(arguments);
        }
        String requestHash = sha256Hex(toolName + "\n" + scope + "\n" + argumentsJson);
        String redisKey = "mcp:idempotency:" + toolName + ":" + scope + ":" + sha256Hex(clientKey);
        Optional<IdempotencyRecord> existing = idempotencyStore.find(redisKey);
        if (existing.isPresent()) {
            return replayStoredToolResponse(existing.get(), requestHash);
        }
        boolean claimed = idempotencyStore.beginProcessing(redisKey, requestHash,
                Duration.ofSeconds(idempotencyProperties.getProcessingTtlSeconds()));
        if (!claimed) {
            Optional<IdempotencyRecord> raced = idempotencyStore.find(redisKey);
            if (raced.isPresent()) {
                return replayStoredToolResponse(raced.get(), requestHash);
            }
            throw new JsonRpcException(PROTOCOL_ERROR,
                    "idempotency_conflict: a request with the same idempotency key is already being processed");
        }
        Map<String, Object> response;
        try {
            response = successResult(executeTool(toolName, arguments, userId));
        } catch (RuntimeException ex) {
            deleteIdempotencyClaimQuietly(redisKey);
            throw ex;
        }
        try {
            String bodyJson = objectMapper.writeValueAsString(response);
            idempotencyStore.saveCompleted(redisKey, requestHash,
                    new IdempotencyRecord.StoredHttpResponse(HttpStatus.OK.value(),
                            MediaType.APPLICATION_JSON_VALUE, bodyJson),
                    Duration.ofSeconds(UcpProtocolConstants.IDEMPOTENCY_TTL_SECONDS));
        } catch (Exception ex) {
            log.warn("MCP idempotency store failed for {}: {}", toolName, ex.getMessage());
            deleteIdempotencyClaimQuietly(redisKey);
        }
        return response;
    }

    private Map<String, Object> replayStoredToolResponse(IdempotencyRecord record, String requestHash) {
        if (!requestHash.equals(record.requestHash())) {
            throw new JsonRpcException(PROTOCOL_ERROR,
                    "idempotency_conflict: the idempotency key was already used with a different request");
        }
        if (record.isProcessing()) {
            throw new McpToolException("idempotency_in_progress",
                    "A request with the same Idempotency-Key is already being processed");
        }
        if (record.isCompleted() && record.response() != null) {
            try {
                return objectMapper.readValue(record.response().bodyJson(),
                        new TypeReference<LinkedHashMap<String, Object>>() { });
            } catch (Exception ex) {
                throw new McpToolException("idempotency_corrupt",
                        "Stored idempotency response could not be read");
            }
        }
        throw new McpToolException("idempotency_conflict", "Invalid idempotency record state");
    }

    private void deleteIdempotencyClaimQuietly(String redisKey) {
        try {
            idempotencyStore.delete(redisKey);
        } catch (RuntimeException ex) {
            log.warn("Failed to release MCP idempotency claim {}: {}", redisKey, ex.getMessage());
        }
    }

    private static String callerScope(String userId, HttpServletRequest request) {
        String apiKey = request.getHeader(UcpAgentAuthenticationFilter.HEADER_API_KEY);
        String agentFingerprint = apiKey == null || apiKey.isBlank()
                ? "buyer" : sha256Hex(apiKey).substring(0, 16);
        return sha256Hex((userId == null ? "anonymous" : userId) + "|" + agentFingerprint).substring(0, 32);
    }

    private static String sha256Hex(String value) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 is unavailable", ex);
        }
    }

    private Map<String, Object> successResult(Object result) {
        Object payload = result == null ? null : objectMapper.convertValue(result, Object.class);
        String text;
        try {
            text = objectMapper.writeValueAsString(payload);
        } catch (Exception ex) {
            text = String.valueOf(payload);
        }
        Map<String, Object> response = new LinkedHashMap<>();
        response.put("content", List.of(Map.of("type", "text", "text", text)));
        if (payload instanceof Map<?, ?>) {
            response.put("structuredContent", payload);
        }
        response.put("isError", false);
        return response;
    }

    /**
     * A business outcome that failed: a JSON-RPC result whose structuredContent is the UCP error
     * envelope ({@code ucp.status = "error"} plus messages), as the MCP binding requires.
     */
    /** Sorts map keys recursively so equal arguments always serialize to the same text. */
    private static Object canonicalize(Object value) {
        if (value instanceof Map<?, ?> map) {
            java.util.TreeMap<String, Object> sorted = new java.util.TreeMap<>();
            map.forEach((k, v) -> sorted.put(String.valueOf(k), canonicalize(v)));
            return sorted;
        }
        if (value instanceof List<?> list) {
            List<Object> out = new ArrayList<>(list.size());
            for (Object item : list) {
                out.add(canonicalize(item));
            }
            return out;
        }
        return value;
    }

    private Map<String, Object> toolError(String code, String message, String path) {
        return toolError(code, message, path, UcpMessage.SEVERITY_UNRECOVERABLE);
    }

    private Map<String, Object> toolError(String code, String message, String path, String severity) {
        String version = ucpProperties != null ? ucpProperties.version() : UcpProtocolConstants.VERSION;
        String safeCode = code == null || code.isBlank() ? "error" : code;
        String safeMessage = message == null ? "Tool execution failed" : message;
        String safeSeverity = severity == null || severity.isBlank() ? UcpMessage.SEVERITY_UNRECOVERABLE : severity;
        UcpErrorResponse envelope = path != null && !path.isBlank()
                ? UcpErrorResponse.of(version, safeCode, safeMessage, safeSeverity, path)
                : UcpErrorResponse.of(version, safeCode, safeMessage, safeSeverity);
        Object payload = objectMapper.convertValue(envelope, Object.class);
        String text;
        try {
            text = objectMapper.writeValueAsString(payload);
        } catch (Exception ex) {
            text = "{\"ucp\":{\"status\":\"error\"}}";
        }
        Map<String, Object> response = new LinkedHashMap<>();
        response.put("content", List.of(Map.of("type", "text", "text", text)));
        response.put("structuredContent", payload);
        response.put("isError", true);
        return response;
    }

    private Map<String, Object> toArguments(JsonNode argumentsNode) {
        if (argumentsNode == null || argumentsNode.isNull()) {
            return new LinkedHashMap<>();
        }
        if (!argumentsNode.isObject()) {
            throw new JsonRpcException(-32602, "Tool arguments must be an object");
        }
        return objectMapper.convertValue(argumentsNode,
                new com.fasterxml.jackson.core.type.TypeReference<LinkedHashMap<String, Object>>() {
                });
    }

    /**
     * The operation payload of a tool call. The UCP binding nests it under {@code cart},
     * {@code checkout} or {@code catalog}; flat arguments from older clients are still accepted.
     */
    @SuppressWarnings("unchecked")
    private static Map<String, Object> payload(Map<String, Object> arguments, String key) {
        Object nested = arguments.get(key);
        if (nested instanceof Map<?, ?> map) {
            return (Map<String, Object>) map;
        }
        Map<String, Object> flat = new LinkedHashMap<>(arguments);
        flat.remove("meta");
        flat.remove("id");
        return flat;
    }

    /** The target resource id: the binding's top-level {@code id}, or a legacy named id. */
    private static String resourceId(Map<String, Object> arguments, String legacyKey) {
        Object id = arguments.get("id");
        if (id instanceof String text && !text.isBlank()) {
            return text;
        }
        return requiredText(arguments, legacyKey);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> meta(Map<String, Object> arguments) {
        return arguments.get("meta") instanceof Map<?, ?> map ? (Map<String, Object>) map : Map.of();
    }

    /** {@code meta["ucp-agent"].profile} is required on every UCP operation (discovery error otherwise). */
    private static String requireUcpAgent(Map<String, Object> arguments) {
        Object agent = meta(arguments).get("ucp-agent");
        Object profile = agent instanceof Map<?, ?> map ? map.get("profile") : null;
        if (!(profile instanceof String text) || text.isBlank()) {
            throw new JsonRpcException(DISCOVERY_ERROR,
                    "invalid_profile_url: meta[\"ucp-agent\"].profile is required");
        }
        return text.trim();
    }

    private static String idempotencyKey(Map<String, Object> arguments, HttpServletRequest request) {
        Object key = meta(arguments).get("idempotency-key");
        if (key instanceof String text && !text.isBlank()) {
            return text.trim();
        }
        String header = request.getHeader(IDEMPOTENCY_HEADER);
        return header == null || header.isBlank() ? null : header.trim();
    }

    private <T> T convert(Map<String, Object> arguments, Class<T> type) {
        try {
            return objectMapper.convertValue(arguments, type);
        } catch (IllegalArgumentException ex) {
            throw new McpToolException("invalid_request", "Invalid arguments: " + ex.getMessage());
        }
    }

    private static String requiredText(Map<String, Object> arguments, String key) {
        Object value = arguments.get(key);
        if (!(value instanceof String text) || text.isBlank()) {
            throw new McpToolException("invalid_request", "Missing required argument: " + key);
        }
        return text;
    }

    private static String optionalText(Map<String, Object> arguments, String key) {
        Object value = arguments.get(key);
        return value instanceof String text ? text : null;
    }

    private static int optionalInt(Map<String, Object> arguments, String key, int defaultValue,
            int min, int max) {
        Object value = arguments.get(key);
        if (value == null) {
            return defaultValue;
        }
        if (!(value instanceof Integer || value instanceof Long)) {
            throw new McpToolException("invalid_request", "Argument must be an integer: " + key);
        }
        long number = ((Number) value).longValue();
        if (number < min || number > max) {
            throw new McpToolException("invalid_request",
                    "Argument " + key + " must be between " + min + " and " + max);
        }
        return (int) number;
    }

    private ResponseEntity<Object> jsonResponse(Object body) {
        return ResponseEntity.ok().contentType(MediaType.APPLICATION_JSON).body(body);
    }

    private Map<String, Object> resultNode(JsonNode id, Object result) {
        Map<String, Object> node = new LinkedHashMap<>();
        node.put("jsonrpc", "2.0");
        node.put("id", plainId(id));
        node.put("result", result);
        return node;
    }

    private Map<String, Object> errorNode(JsonNode id, int code, String message) {
        Map<String, Object> node = new LinkedHashMap<>();
        node.put("jsonrpc", "2.0");
        node.put("id", plainId(id));
        Map<String, Object> error = new LinkedHashMap<>();
        error.put("code", code);
        error.put("message", message == null ? "Error" : message);
        node.put("error", error);
        return node;
    }

    private static Object plainId(JsonNode id) {
        if (id == null || id.isNull()) {
            return null;
        }
        if (id.isNumber()) {
            return id.numberValue();
        }
        return id.asText();
    }

    private static final Set<String> TOOL_NAMES = Set.of(
            "search_catalog", "lookup_catalog", "get_product",
            "create_cart", "get_cart", "update_cart", "cancel_cart",
            "create_checkout", "get_checkout", "update_checkout", "complete_checkout", "cancel_checkout",
            "get_order", "list_payment_methods", "list_my_vouchers");

    private static final class JsonRpcException extends RuntimeException {
        private final int code;

        private JsonRpcException(int code, String message) {
            super(message);
            this.code = code;
        }
    }

    private static final class McpToolException extends RuntimeException {
        private final String code;

        private McpToolException(String code, String message) {
            super(message);
            this.code = code;
        }
    }

    private static Map<String, Object> tool(String name, String description, Map<String, Object> inputSchema) {
        Map<String, Object> tool = new LinkedHashMap<>();
        tool.put("name", name);
        tool.put("description", description);
        tool.put("inputSchema", inputSchema);
        return tool;
    }

    private static Map<String, Object> schema(Map<String, Object> properties, List<String> required) {
        Map<String, Object> schema = new LinkedHashMap<>();
        schema.put("type", "object");
        schema.put("properties", properties);
        if (required != null && !required.isEmpty()) {
            schema.put("required", required);
        }
        return schema;
    }

    private static Map<String, Object> stringProp(String description) {
        return prop("string", description);
    }

    private static Map<String, Object> prop(String type, String description) {
        Map<String, Object> property = new LinkedHashMap<>();
        property.put("type", type);
        property.put("description", description);
        return property;
    }

    private static Map<String, Object> arrayProp(String itemType, String description) {
        Map<String, Object> property = prop("array", description);
        property.put("items", Map.of("type", itemType));
        return property;
    }

    private static Map<String, Object> lineItemsSchema() {
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("type", "object");
        item.put("properties", Map.of(
                "item", Map.of("type", "object",
                        "properties", Map.of("id", stringProp("Product variant SKU id from catalog search")),
                        "required", List.of("id")),
                "quantity", Map.of("type", "integer", "minimum", 1,
                        "description", "Quantity (>= 1)")));
        item.put("required", List.of("item", "quantity"));
        Map<String, Object> property = prop("array", "Line items: [{item:{id:<sku>}, quantity:<int>}]");
        property.put("items", item);
        return property;
    }

    private static Map<String, Object> buyerSchema() {
        Map<String, Object> buyer = new LinkedHashMap<>();
        buyer.put("type", "object");
        buyer.put("description", "Buyer info: first_name, last_name, email, phone_number");
        buyer.put("properties", Map.of(
                "first_name", stringProp("Given name"),
                "last_name", stringProp("Family name"),
                "email", stringProp("Email address"),
                "phone_number", stringProp("Phone number")));
        return buyer;
    }

    private static Map<String, Object> discountsSchema() {
        Map<String, Object> discounts = new LinkedHashMap<>();
        discounts.put("type", "object");
        discounts.put("description", "Discount codes: {codes:[...]} (up to 3: platform, shop, shipping)."
                + " Cart responses echo stored codes in discounts.codes; checkout responses return only applicable"
                + " codes in discounts.applied (inapplicable codes are ignored).");
        discounts.put("properties", Map.of("codes", arrayProp("string", "Voucher codes")));
        return discounts;
    }

    private static Map<String, Object> paymentSchema() {
        Map<String, Object> instrument = new LinkedHashMap<>();
        instrument.put("type", "object");
        instrument.put("properties", Map.of(
                "id", stringProp("Instrument id, e.g. instr_vnpay_1"),
                "handler_id", stringProp("Payment handler id: vnpay | stripe_tokenizer | cod"),
                "type", stringProp("Instrument type: bank (vnpay) | card (stripe_tokenizer, thẻ Stripe đã lưu) | cash (cod)"),
                "selected", Map.of("type", "boolean", "description", "Select this instrument"),
                "credential", Map.of("type", "object",
                        "description", "Saved Stripe card only: {type:'saved_payment_method', id:'<method id from list_payment_methods>'}. Omit for vnpay/cod.")));
        instrument.put("required", List.of("id", "handler_id", "type"));
        Map<String, Object> payment = new LinkedHashMap<>();
        payment.put("type", "object");
        payment.put("description", "Payment configuration: {instruments:[...]}");
        payment.put("properties", Map.of(
                "instruments", Map.of("type", "array", "items", instrument,
                        "description", "Payment instruments; mark the chosen one selected=true")));
        payment.put("required", List.of("instruments"));
        return payment;
    }

    /**
     * UCP request metadata carried in tool arguments: {@code ucp-agent.profile} is required on every
     * operation and {@code idempotency-key} on final operations (mcp.openrpc.json).
     */
    private static Map<String, Object> metaSchema(boolean idempotencyKeyRequired) {
        Map<String, Object> agent = object("Calling platform: {profile: '<platform profile URL>'}",
                Map.of("profile", stringProp("URL of the calling platform's UCP profile")), List.of("profile"));
        return object("UCP request metadata",
                Map.of("ucp-agent", agent,
                        "idempotency-key", stringProp("Unique key that makes the operation safe to retry")),
                idempotencyKeyRequired ? List.of("ucp-agent", "idempotency-key") : List.of("ucp-agent"));
    }

    private static Map<String, Object> ucpSchema(boolean idempotencyKeyRequired, Map<String, Object> properties,
            List<String> required) {
        Map<String, Object> all = new LinkedHashMap<>();
        all.put("meta", metaSchema(idempotencyKeyRequired));
        all.putAll(properties);
        List<String> req = new ArrayList<>();
        req.add("meta");
        req.addAll(required);
        return schema(all, req);
    }

    private static Map<String, Object> object(String description, Map<String, Object> properties,
            List<String> required) {
        Map<String, Object> object = schema(properties, required);
        object.put("description", description);
        return object;
    }

    private static Map<String, Object> checkoutFields(boolean create) {
        Map<String, Object> fulfillment = new LinkedHashMap<>();
        fulfillment.put("type", "object");
        fulfillment.put("description",
                "Fulfillment: {methods:[{type:'shipping', selected_destination_id:'dest-1',"
                        + " destinations:[{id:'dest-1', type:'shipping_address', first_name, last_name,"
                        + " phone_number, street_address, address_locality, address_region,"
                        + " address_country:'VN', postal_code}]}]}. For Vietnam, address_region/address_locality"
                        + " must resolve (e.g. 'Ha Noi' / 'Phuc Xa').");
        Map<String, Object> context = new LinkedHashMap<>();
        context.put("type", "object");
        context.put("description", "Optional context; may include public https webhook_url for order events");
        context.put("properties", Map.of("webhook_url", stringProp("Public https webhook URL")));
        Map<String, Object> fields = new LinkedHashMap<>();
        if (create) {
            fields.put("cart_id", stringProp("Cart id from create_cart (or provide line_items instead)"));
        }
        fields.put("line_items", lineItemsSchema());
        fields.put("buyer", buyerSchema());
        fields.put("context", context);
        fields.put("fulfillment", fulfillment);
        fields.put("discounts", discountsSchema());
        fields.put("payment", paymentSchema());
        return fields;
    }

    private static List<Map<String, Object>> toolDefinitions() {
        List<Map<String, Object>> tools = new ArrayList<>();
        Map<String, Object> idProp = stringProp("Id of the target resource");
        tools.add(tool("search_catalog",
                "Search Aionn product catalog. Returns products with variants: option labels, current price in VND,"
                        + " optional list_price/list_price_range (original price before discount) and availability."
                        + " Present to the user: product title, variant options, sale price and original price if"
                        + " discounted, availability in natural language ('Còn hàng'/'Hết hàng'). Never show product"
                        + " ids, variant ids, SKU ids or raw in_stock codes to the user; show aggregate rating when"
                        + " present but never invent review/comment text. Use ids only as item.id when buying."
                        + " Use get_product for full product details or lookup_catalog for ids.",
                ucpSchema(false, Map.of("catalog", object("Search request: a query or filters is required",
                        Map.of(
                                "query", stringProp("Search keywords, e.g. 'Son đỏ Pure Edition'."),
                                "filters", prop("object", "Optional filters: categories (string[]), price {min, max} in VND"),
                                "pagination", prop("object", "Optional pagination: {limit: 1-50, cursor: string}")),
                        List.of())), List.of("catalog"))));
        tools.add(tool("lookup_catalog",
                "Look up products/variants by product or SKU ids.",
                ucpSchema(false, Map.of("catalog", object("Lookup request",
                        Map.of("ids", arrayProp("string", "Product or variant SKU ids")), List.of("ids"))),
                        List.of("catalog"))));
        tools.add(tool("get_product",
                "Get full detail for one product by product id or variant SKU id: description, options, variants with"
                        + " current price and list_price (original price if discounted), media, availability and"
                        + " optional rating aggregate (value, scale_max, count). Present details without printing"
                        + " product id, variant id, SKU id or raw in_stock codes; show rating when present but never"
                        + " invent review/comment text or sold counts.",
                ucpSchema(false, Map.of("catalog", object("Get-product request",
                        Map.of(
                                "id", stringProp("Product id or variant SKU id"),
                                "selected", arrayProp("object", "Selected options [{name, label}]"),
                                "preferences", arrayProp("string", "Optional preferences")),
                        List.of("id"))), List.of("catalog"))));
        tools.add(tool("create_cart",
                "Create a cart with line items. Returns cart id, totals and discounts.",
                ucpSchema(false, Map.of("cart", object("Cart to create", Map.of(
                        "line_items", lineItemsSchema(),
                        "buyer", buyerSchema(),
                        "discounts", discountsSchema()), List.of("line_items"))), List.of("cart"))));
        tools.add(tool("get_cart",
                "Get a cart by id.",
                ucpSchema(false, Map.of("id", idProp), List.of("id"))));
        tools.add(tool("update_cart",
                "Replace cart line items (and optionally buyer/discounts).",
                ucpSchema(false, Map.of("id", idProp, "cart", object("Cart changes (no id)", Map.of(
                        "line_items", lineItemsSchema(),
                        "buyer", buyerSchema(),
                        "discounts", discountsSchema()), List.of("line_items"))), List.of("id", "cart"))));
        tools.add(tool("cancel_cart",
                "Cancel a cart; returns the cart as it was before cancellation.",
                ucpSchema(true, Map.of("id", idProp), List.of("id"))));
        tools.add(tool("create_checkout",
                "Create a checkout session from cart_id or explicit line_items. Include buyer, fulfillment"
                        + " shipping destination, optional discounts and context.",
                ucpSchema(false, Map.of("checkout", object("Checkout to create", checkoutFields(true), List.of())),
                        List.of("checkout"))));
        tools.add(tool("get_checkout",
                "Get checkout session state. Status is incomplete, requires_escalation, ready_for_complete,"
                        + " complete_in_progress, completed or canceled. When requires_escalation, show"
                        + " continue_url to the user and inspect messages. For VNPay/3DS complete_in_progress,"
                        + " call this repeatedly to poll; when status becomes completed it contains order.id,"
                        + " and canceled means payment failed.",
                ucpSchema(false, Map.of("id", idProp), List.of("id"))));
        tools.add(tool("update_checkout",
                "Update checkout session; line_items is required and replaces the current items.",
                ucpSchema(false, Map.of("id", idProp,
                        "checkout", object("Checkout changes (no id)", checkoutFields(false), List.of("line_items"))),
                        List.of("id", "checkout"))));
        tools.add(tool("complete_checkout",
                "Place the order and pay with the selected instrument. Requires status ready_for_complete:"
                        + " add buyer email and a shipping destination with update_checkout first if incomplete,"
                        + " or hand off via continue_url when requires_escalation. Payment handlers:"
                        + " vnpay {handler_id:'vnpay', type:'bank'} returns status complete_in_progress with"
                        + " continue_url (print it for the user to pay in a browser, then poll get_checkout);"
                        + " stripe_tokenizer pays with a saved Stripe card (thẻ Stripe đã lưu): first call"
                        + " list_payment_methods and choose a card, then pass {handler_id:'stripe_tokenizer',"
                        + " type:'card', credential:{type:'saved_payment_method', id:'<saved method id>'}};"
                        + " cards without 3DS complete immediately, 3DS returns complete_in_progress with continue_url;"
                        + " cod {handler_id:'cod', type:'cash'} completes immediately."
                        + " Returns HTTP-like protocol error code payment_failed when payment is declined/fails.",
                ucpSchema(true, Map.of("id", idProp,
                        "checkout", object("Completion payload", Map.of("payment", paymentSchema()),
                                List.of("payment"))),
                        List.of("id", "checkout"))));
        tools.add(tool("cancel_checkout",
                "Cancel an incomplete checkout session.",
                ucpSchema(true, Map.of("id", idProp), List.of("id"))));
        tools.add(tool("get_order",
                "Get an order snapshot by order id (includes permalink_url https://tuantranpro.id.vn/orders/<id>).",
                ucpSchema(false, Map.of("id", idProp), List.of("id"))));
        tools.add(tool("list_payment_methods",
                "List saved Stripe cards on the authenticated buyer's Aionn account. Call them"
                        + " 'thẻ Stripe đã lưu' in user-facing replies, never just 'thẻ đã lưu' or 'saved card'."
                        + " Returns {payment_methods:[{id, brand, last4, status, verified_at}]}. Use a returned id only as"
                        + " credential.id in complete_checkout; when presenting cards to the user show brand and"
                        + " last 4 digits (e.g. 'VISA •••• 4242') and never print the method id or any token.",
                schema(Map.of(), List.of())));
        tools.add(tool("list_my_vouchers",
                "List voucher codes saved in the authenticated buyer's Aionn wallet, with discount, scope, type,"
                        + " minimum order value, expiry and usability. Before creating or updating a cart/checkout,"
                        + " show usable vouchers to the user, ask which to apply, then pass selected codes in"
                        + " discounts.codes (up to 3: platform, shop, shipping). Cart responses echo stored codes in"
                        + " discounts.codes; checkout responses show only applicable codes in discounts.applied"
                        + " (inapplicable codes are ignored), so tell the user when a code could not be applied and"
                        + " proceed without it. If this tool returns insufficient_scope, ask the buyer for voucher"
                        + " codes manually or continue without a voucher. Present code, discount and minimum order"
                        + " in VND; never invent codes. Returns {vouchers:[...], total, page, limit}.",
                schema(Map.of(
                        "status", stringProp("Optional wallet status filter: CLAIMED | RESERVED | APPLIED"
                                + " | RELEASED | EXPIRED"),
                        "page", prop("integer", "Page index starting at 0 (default 0)"),
                        "limit", prop("integer", "Page size 1-50 (default 20)")),
                        List.of())));
        return tools;
    }
}
