package com.aionn.ucp.adapter.rest.controller;

import com.aionn.ucp.adapter.rest.dto.account.UcpAccountModels.MoneyView;
import com.aionn.ucp.adapter.rest.dto.account.UcpAccountModels.SavedPaymentMethodItem;
import com.aionn.ucp.adapter.rest.dto.account.UcpAccountModels.SavedPaymentMethodsResponse;
import com.aionn.ucp.adapter.rest.dto.account.UcpAccountModels.VoucherItem;
import com.aionn.ucp.adapter.rest.dto.account.UcpAccountModels.VoucherWalletResponse;
import com.aionn.ucp.adapter.rest.dto.cart.UcpResponseMetadata;
import com.aionn.ucp.adapter.rest.dto.cart.response.UcpCartResponse;
import com.aionn.ucp.adapter.rest.dto.catalog.response.UcpCatalogSearchResponse;
import com.aionn.ucp.adapter.rest.filter.UcpAgentAuthenticationFilter;
import com.aionn.ucp.adapter.rest.filter.UcpOAuthBearerFilter;
import com.aionn.ucp.adapter.rest.support.UcpCallerResolver;
import com.aionn.ucp.application.account.UcpAccountApplicationService;
import com.aionn.ucp.application.cart.UcpCartApplicationService;
import com.aionn.ucp.application.catalog.UcpCatalogApplicationService;
import com.aionn.ucp.application.checkout.UcpCheckoutApplicationService;
import com.aionn.ucp.application.oauth.UcpOAuthSettings;
import com.aionn.ucp.application.order.UcpOrderApplicationService;
import com.aionn.ucp.application.policy.UcpScopePolicy;
import com.aionn.ucp.application.port.out.commerce.UserRoleQueryPort;
import com.aionn.ucp.domain.exception.UcpProtocolException;
import com.aionn.ucp.infrastructure.config.UcpProperties;
import com.aionn.ucp.infrastructure.web.idempotency.IdempotencyProperties;
import com.aionn.ucp.infrastructure.web.idempotency.IdempotencyRecord;
import com.aionn.ucp.infrastructure.web.idempotency.RedisIdempotencyStore;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletRequest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class UcpMcpControllerTest {

    @Mock
    private UcpCatalogApplicationService catalogService;
    @Mock
    private UcpCartApplicationService cartService;
    @Mock
    private UcpCheckoutApplicationService checkoutService;
    @Mock
    private UcpOrderApplicationService orderService;
    @Mock
    private UcpAccountApplicationService accountService;
    @Mock
    private UcpCallerResolver callerResolver;
    @Mock
    private UserRoleQueryPort userRoleQueryPort;
    @Mock
    private RedisIdempotencyStore idempotencyStore;

    private final IdempotencyProperties idempotencyProperties = new IdempotencyProperties();
    private final ObjectMapper mapper = new ObjectMapper().findAndRegisterModules();
    private UcpMcpController controller;
    private Authentication authentication;
    private MockHttpServletRequest request;

    @BeforeEach
    void setUp() {
        UcpOAuthSettings oauthSettings = new UcpOAuthSettings("http://localhost:8080",
                "http://localhost:3000/oauth/consent", Duration.ofHours(1), Duration.ofDays(30), Duration.ofMinutes(5));
        UcpProperties ucpProperties = new UcpProperties("2026-08-25", "http://localhost:8080/ucp/v1",
                "Aionn Test", Set.of("https://ucp.dev/schemas/"), false,
                new UcpProperties.Capabilities(false, false, false, false, false), "", "VND", "");
        controller = new UcpMcpController(catalogService, cartService, checkoutService, orderService,
                accountService, callerResolver, userRoleQueryPort, mapper, idempotencyStore, idempotencyProperties,
                oauthSettings, ucpProperties);
        authentication = new UsernamePasswordAuthenticationToken("user-1", null, List.of());
        request = new MockHttpServletRequest();
        org.mockito.Mockito.lenient().when(callerResolver.resolveUserId(any(), any(HttpServletRequest.class)))
                .thenReturn("user-1");
    }

    private JsonNode post(String body) throws Exception {
        ResponseEntity<Object> response = controller.handle(body, authentication, request);
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        Object responseBody = response.getBody();
        if (responseBody instanceof JsonNode node) {
            return node;
        }
        return mapper.readTree(mapper.writeValueAsString(responseBody));
    }

    private static final String AGENT_PROFILE = "https://agent.example/.well-known/ucp";

    /** Adds the {@code meta["ucp-agent"]} every UCP tool call carries, unless the test sets its own meta. */
    private String withAgentMeta(String argumentsJson) throws Exception {
        JsonNode arguments = mapper.readTree(argumentsJson);
        if (arguments instanceof com.fasterxml.jackson.databind.node.ObjectNode object && !object.has("meta")) {
            object.putObject("meta").putObject("ucp-agent").put("profile", AGENT_PROFILE);
            return mapper.writeValueAsString(object);
        }
        return argumentsJson;
    }

    private JsonNode callTool(String name, String argumentsJson) throws Exception {
        String body = "{\"jsonrpc\":\"2.0\",\"id\":7,\"method\":\"tools/call\",\"params\":{\"name\":\""
                + name + "\",\"arguments\":" + withAgentMeta(argumentsJson) + "}}";
        JsonNode response = post(body);
        return response.path("result");
    }

    @Test
    void initializeReturnsServerCapabilitiesAndInstructions() throws Exception {
        JsonNode response = post("{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"initialize\",\"params\":"
                + "{\"protocolVersion\":\"2025-03-26\",\"capabilities\":{},\"clientInfo\":{\"name\":\"test\",\"version\":\"1\"}}}");

        assertThat(response.path("jsonrpc").asText()).isEqualTo("2.0");
        assertThat(response.path("id").asInt()).isEqualTo(1);
        assertThat(response.at("/result/protocolVersion").asText()).isEqualTo("2025-03-26");
        assertThat(response.at("/result/capabilities/tools/listChanged").asBoolean()).isFalse();
        assertThat(response.at("/result/serverInfo/name").asText()).isEqualTo("aionn-ucp");
        assertThat(response.at("/result/instructions").asText())
                .contains("vnpay").contains("stripe_tokenizer")
                .contains("saved_payment_method").contains("list_payment_methods")
                .contains("list_my_vouchers").contains("thẻ Stripe đã lưu")
                .doesNotContain("pm_card_visa")
                .doesNotContain("trananhtuan2005dh@gmail.com").doesNotContain("0968068337");
    }

    @Test
    void initializedNotificationReturnsAcceptedWithoutBody() {
        ResponseEntity<Object> response = controller.handle(
                "{\"jsonrpc\":\"2.0\",\"method\":\"notifications/initialized\"}", authentication, request);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.ACCEPTED);
        assertThat(response.getBody()).isNull();
    }

    @Test
    void toolsListExposesShoppingToolsWithObjectSchemas() throws Exception {
        JsonNode response = post("{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"tools/list\"}");
        JsonNode tools = response.at("/result/tools");

        assertThat(tools.isArray()).isTrue();
        assertThat(tools).hasSize(15);
        assertThat(tools.findValuesAsText("name")).contains(
                "search_catalog", "lookup_catalog", "get_product",
                "create_cart", "get_cart", "update_cart", "cancel_cart",
                "create_checkout", "get_checkout", "update_checkout", "complete_checkout", "cancel_checkout",
                "get_order", "list_payment_methods", "list_my_vouchers");
        for (JsonNode tool : tools) {
            assertThat(tool.at("/inputSchema/type").asText()).isEqualTo("object");
            assertThat(tool.path("description").asText()).isNotBlank();
        }
    }

    @Test
    void checkoutToolDescriptionsDescribeActualReadinessRequirements() throws Exception {
        JsonNode initialize = post("{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"initialize\",\"params\":"
                + "{\"protocolVersion\":\"2025-03-26\",\"capabilities\":{},\"clientInfo\":{\"name\":\"test\",\"version\":\"1\"}}}");
        assertThat(initialize.at("/result/instructions").asText())
                .contains("line items and a shipping destination")
                .doesNotContain("buyer email");

        JsonNode tools = post("{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"tools/list\"}")
                .at("/result/tools");
        String completeDescription = null;
        for (JsonNode tool : tools) {
            if ("complete_checkout".equals(tool.path("name").asText())) {
                completeDescription = tool.path("description").asText();
            }
        }
        assertThat(completeDescription)
                .isNotNull()
                .contains("items and a shipping destination")
                .doesNotContain("buyer email");
    }

    @Test
    void searchCatalogToolDelegatesToCatalogService() throws Exception {
        UcpCatalogSearchResponse response = new UcpCatalogSearchResponse(
                UcpResponseMetadata.success("2026-08-25"), List.of(), null, null, null, null);
        when(catalogService.searchCatalog(any())).thenReturn(response);

        JsonNode result = callTool("search_catalog", "{\"query\":\"Son Ä‘á»\"}");

        assertThat(result.path("isError").asBoolean()).isFalse();
        assertThat(result.at("/content/0/type").asText()).isEqualTo("text");
        assertThat(result.at("/content/0/text").asText()).contains("products");
        assertThat(result.at("/structuredContent/products").isArray()).isTrue();
        verify(catalogService).searchCatalog(any());
    }

    @Test
    void createCartRequiresWriteScopeForAgentKeys() throws Exception {
        request.setAttribute(UcpAgentAuthenticationFilter.ATTR_AGENT_PERMISSIONS, Set.of("scope:basic"));
        JsonNode denied = callTool("create_cart",
                "{\"line_items\":[{\"item\":{\"id\":\"sku-1\"},\"quantity\":1}]}");

        assertThat(denied.path("isError").asBoolean()).isTrue();
        assertThat(denied.at("/content/0/text").asText()).contains("insufficient_scope");
        verify(cartService, never()).createCart(any(), anyString());

        request.setAttribute(UcpAgentAuthenticationFilter.ATTR_AGENT_PERMISSIONS, Set.of("WRITE_CART"));
        UcpCartResponse cart = new UcpCartResponse(UcpResponseMetadata.success("2026-08-25"),
                "cart-1", "VND", List.of(), List.of(), null, null);
        when(cartService.createCart(any(), eq("user-1"))).thenReturn(cart);

        JsonNode allowed = callTool("create_cart",
                "{\"line_items\":[{\"item\":{\"id\":\"sku-1\"},\"quantity\":1}]}");

        assertThat(allowed.path("isError").asBoolean()).isFalse();
        assertThat(allowed.at("/structuredContent/id").asText()).isEqualTo("cart-1");
        verify(cartService).createCart(any(), eq("user-1"));
    }

    @Test
    void oauthToolScopeDenialReturns403Challenge() {
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken("user-1", null,
                List.of(new SimpleGrantedAuthority(UcpOAuthBearerFilter.ROLE_UCP_OAUTH))));
        request.setAttribute(UcpAgentAuthenticationFilter.ATTR_AGENT_PERMISSIONS, Set.of("scope:basic"));
        String body = "{\"jsonrpc\":\"2.0\",\"id\":7,\"method\":\"tools/call\",\"params\":{\"name\":\"create_cart\","
                + "\"arguments\":{\"line_items\":[],\"meta\":{\"ucp-agent\":{\"profile\":\"" + AGENT_PROFILE
                + "\"}}}}}";
        try {
            org.assertj.core.api.Assertions.assertThatThrownBy(() -> controller.handle(body, authentication, request))
                    .isInstanceOf(UcpMcpController.OAuthScopeException.class);
            ResponseEntity<Object> response = controller.handleOAuthScope(
                    new UcpMcpController.OAuthScopeException(Set.of(UcpScopePolicy.CART_WRITE)));
            assertThat(response.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
            assertThat(response.getHeaders().getFirst("WWW-Authenticate"))
                    .contains("error=\"insufficient_scope\"")
                    .contains("scope=\"dev.ucp.shopping.cart:manage\"")
                    .contains("resource_metadata=\"http://localhost:8080/.well-known/oauth-protected-resource/ucp/mcp\"");
        } finally {
            SecurityContextHolder.clearContext();
        }
    }

    @Test
    void completeCheckoutRequiresBuyerRoleAndCompleteScope() throws Exception {
        String args = "{\"checkout_id\":\"chk_1\",\"payment\":{\"instruments\":[{\"id\":\"instr_vnpay_1\","
                + "\"handler_id\":\"vnpay\",\"type\":\"bank\",\"selected\":true}]}}";

        when(userRoleQueryPort.hasRole("user-1", "BUYER")).thenReturn(false);
        JsonNode notBuyer = callTool("complete_checkout", args);
        assertThat(notBuyer.path("isError").asBoolean()).isTrue();
        assertThat(notBuyer.at("/content/0/text").asText()).contains("buyer_role_required");
        verify(checkoutService, never()).completeCheckout(anyString(), any(), anyString());

        when(userRoleQueryPort.hasRole("user-1", "BUYER")).thenReturn(true);
        request.setAttribute(UcpAgentAuthenticationFilter.ATTR_AGENT_PERMISSIONS, Set.of("scope:basic"));
        JsonNode missingScope = callTool("complete_checkout", args);
        assertThat(missingScope.path("isError").asBoolean()).isTrue();
        assertThat(missingScope.at("/content/0/text").asText()).contains("insufficient_scope");
        verify(checkoutService, never()).completeCheckout(anyString(), any(), anyString());

        request.setAttribute(UcpAgentAuthenticationFilter.ATTR_AGENT_PERMISSIONS, Set.of("PLACE_ORDERS"));
        when(checkoutService.completeCheckout(eq("chk_1"), any(), eq("user-1"))).thenReturn(null);
        // complete_checkout is not retry-safe without an idempotency key.
        request.addHeader("Idempotency-Key", "key-complete");
        when(idempotencyStore.beginProcessing(anyString(), anyString(), any(Duration.class))).thenReturn(true);
        JsonNode executed = callTool("complete_checkout", args);
        assertThat(executed.path("isError").asBoolean()).isFalse();
        verify(checkoutService).completeCheckout(eq("chk_1"), any(), eq("user-1"));
    }

    @Test
    void listPaymentMethodsToolDelegatesAndRequiresAccountReadScope() throws Exception {
        SavedPaymentMethodItem card = new SavedPaymentMethodItem(
                "method-1", "VISA", "4242", "VERIFIED", "2026-10-01T00:00:00Z");
        when(accountService.listPaymentMethods("user-1"))
                .thenReturn(new SavedPaymentMethodsResponse(List.of(card)));

        request.setAttribute(UcpAgentAuthenticationFilter.ATTR_AGENT_PERMISSIONS, Set.of("READ_ORDERS"));
        JsonNode denied = callTool("list_payment_methods", "{}");
        assertThat(denied.path("isError").asBoolean()).isTrue();
        assertThat(denied.at("/content/0/text").asText()).contains("insufficient_scope");
        verify(accountService, never()).listPaymentMethods("user-1");

        request.setAttribute(UcpAgentAuthenticationFilter.ATTR_AGENT_PERMISSIONS, Set.of("READ_PROFILE"));
        JsonNode allowed = callTool("list_payment_methods", "{}");
        assertThat(allowed.path("isError").asBoolean()).isFalse();
        assertThat(allowed.at("/structuredContent/payment_methods/0/id").asText()).isEqualTo("method-1");
        assertThat(allowed.at("/structuredContent/payment_methods/0/brand").asText()).isEqualTo("VISA");
        assertThat(allowed.at("/structuredContent/payment_methods/0/last4").asText()).isEqualTo("4242");
        verify(accountService).listPaymentMethods("user-1");
    }

    @Test
    void listMyVouchersToolDelegatesWithOptionalArguments() throws Exception {
        VoucherItem voucher = new VoucherItem(
                "SAVE10", "CLAIMED", "PLATFORM", "ORDER_DISCOUNT",
                new MoneyView(new BigDecimal("10000"), "VND"),
                new MoneyView(new BigDecimal("50000"), "VND"),
                "2026-12-31T00:00:00Z", true, null);
        when(accountService.listVouchers("user-1", "CLAIMED", 1, 10))
                .thenReturn(new VoucherWalletResponse(List.of(voucher), 1L, 1, 10));

        JsonNode result = callTool("list_my_vouchers",
                "{\"status\":\"CLAIMED\",\"page\":1,\"limit\":10}");

        assertThat(result.path("isError").asBoolean()).isFalse();
        assertThat(result.at("/structuredContent/vouchers/0/code").asText()).isEqualTo("SAVE10");
        assertThat(result.at("/structuredContent/vouchers/0/discount_amount/amount").asInt()).isEqualTo(10000);
        assertThat(result.at("/structuredContent/vouchers/0/usable").asBoolean()).isTrue();
        assertThat(result.at("/structuredContent/total").asLong()).isEqualTo(1L);
        verify(accountService).listVouchers("user-1", "CLAIMED", 1, 10);
    }

    @Test
    void listMyVouchersRejectsInvalidIntegerArguments() throws Exception {
        for (String args : List.of("{\"limit\":\"ten\"}", "{\"page\":1.5}", "{\"limit\":4294967297}",
                "{\"limit\":0}", "{\"limit\":51}", "{\"page\":-1}")) {
            JsonNode result = callTool("list_my_vouchers", args);

            assertThat(result.path("isError").asBoolean()).isTrue();
            assertThat(result.at("/content/0/text").asText()).contains("invalid_request");
        }
        verify(accountService, never()).listVouchers(anyString(), any(), org.mockito.ArgumentMatchers.anyInt(),
                org.mockito.ArgumentMatchers.anyInt());
    }

    @Test
    void protocolErrorsAreReturnedAsToolErrors() throws Exception {
        when(checkoutService.getCheckout("chk_missing", "user-1")).thenThrow(new UcpProtocolException(
                404, "checkout_not_found", "Checkout session not found: chk_missing", "error", "$.id"));

        JsonNode result = callTool("get_checkout", "{\"checkout_id\":\"chk_missing\"}");

        assertThat(result.path("isError").asBoolean()).isTrue();
        assertThat(result.at("/content/0/text").asText()).contains("checkout_not_found");
        // Business errors carry the UCP error envelope (checkout/mcp.md).
        assertThat(result.at("/structuredContent/ucp/status").asText()).isEqualTo("error");
        assertThat(result.at("/structuredContent/messages/0/code").asText()).isEqualTo("checkout_not_found");
        assertThat(result.at("/structuredContent/messages/0/content").asText()).contains("chk_missing");
    }

    @Test
    void missingArgumentsAndUnknownToolsAreRejected() throws Exception {
        JsonNode missingArg = callTool("get_cart", "{}");
        assertThat(missingArg.path("isError").asBoolean()).isTrue();
        assertThat(missingArg.at("/content/0/text").asText()).contains("cart_id");

        JsonNode unknown = post("{\"jsonrpc\":\"2.0\",\"id\":9,\"method\":\"tools/call\",\"params\":"
                + "{\"name\":\"does_not_exist\",\"arguments\":{}}}");
        assertThat(unknown.at("/error/code").asInt()).isEqualTo(-32602);
        assertThat(unknown.at("/error/message").asText()).contains("Unknown tool");
    }

    @Test
    void malformedJsonAndUnknownMethodReturnJsonRpcErrors() throws Exception {
        JsonNode parseError = post("{not-json");
        assertThat(parseError.at("/error/code").asInt()).isEqualTo(-32700);

        JsonNode methodNotFound = post("{\"jsonrpc\":\"2.0\",\"id\":3,\"method\":\"unknown/method\"}");
        assertThat(methodNotFound.at("/error/code").asInt()).isEqualTo(-32601);
    }

    @Test
    void validatesJsonRpcEnvelopeVersionAndIdTypes() throws Exception {
        JsonNode wrongVersion = post("{\"jsonrpc\":\"1.0\",\"id\":1,\"method\":\"ping\"}");
        assertThat(wrongVersion.at("/error/code").asInt()).isEqualTo(-32600);

        JsonNode nullId = post("{\"jsonrpc\":\"2.0\",\"id\":null,\"method\":\"ping\"}");
        assertThat(nullId.at("/error/code").asInt()).isEqualTo(-32600);

        JsonNode booleanId = post("{\"jsonrpc\":\"2.0\",\"id\":true,\"method\":\"tools/list\"}");
        assertThat(booleanId.at("/error/code").asInt()).isEqualTo(-32600);
    }

    @Test
    void initializeFallsBackToDefaultProtocolVersionWhenClientVersionIsUnsupported() throws Exception {
        JsonNode response = post("{\"jsonrpc\":\"2.0\",\"id\":5,\"method\":\"initialize\",\"params\":"
                + "{\"protocolVersion\":\"1999-01-01\",\"capabilities\":{},\"clientInfo\":{\"name\":\"test\",\"version\":\"1\"}}}");

        assertThat(response.at("/result/protocolVersion").asText()).isEqualTo("2025-06-18");
    }

    @Test
    void getCallIsRejectedBecauseServerDoesNotOfferSseStream() {
        ResponseEntity<Object> response = controller.rejectGet();

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.METHOD_NOT_ALLOWED);
    }

    private String createCartArguments() {
        return "{\"line_items\":[{\"item\":{\"id\":\"sku-1\"},\"quantity\":1}]}";
    }

    @Test
    void keyedMcpMutationReplaysStoredResponseForSameCallerAndArguments() throws Exception {
        request.addHeader("Idempotency-Key", "key-1");
        request.addHeader("X-UCP-Api-Key", "agent-key-1");
        UcpCartResponse cart = new UcpCartResponse(UcpResponseMetadata.success("2026-08-25"),
                "cart-1", "VND", List.of(), List.of(), null, null);
        when(cartService.createCart(any(), eq("user-1"))).thenReturn(cart);
        when(idempotencyStore.find(anyString())).thenReturn(Optional.empty());
        when(idempotencyStore.beginProcessing(anyString(), anyString(), any(Duration.class))).thenReturn(true);

        JsonNode first = callTool("create_cart", createCartArguments());

        assertThat(first.path("isError").asBoolean()).isFalse();
        assertThat(first.at("/structuredContent/id").asText()).isEqualTo("cart-1");
        ArgumentCaptor<String> key = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<String> hash = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<IdempotencyRecord.StoredHttpResponse> stored =
                ArgumentCaptor.forClass(IdempotencyRecord.StoredHttpResponse.class);
        verify(idempotencyStore).beginProcessing(key.capture(), hash.capture(), any(Duration.class));
        verify(idempotencyStore).saveCompleted(eq(key.getValue()), eq(hash.getValue()), stored.capture(), any(Duration.class));
        assertThat(key.getValue()).startsWith("mcp:idempotency:create_cart:");
        assertThat(key.getValue()).doesNotContain("agent-key-1");
        assertThat(stored.getValue().bodyJson()).contains("cart-1");

        when(idempotencyStore.find(anyString())).thenReturn(Optional.of(
                IdempotencyRecord.completed(hash.getValue(), stored.getValue())));
        JsonNode replay = callTool("create_cart", createCartArguments());

        assertThat(replay.path("isError").asBoolean()).isFalse();
        assertThat(replay.at("/structuredContent/id").asText()).isEqualTo("cart-1");
        verify(cartService, times(1)).createCart(any(), eq("user-1"));
    }

    @Test
    void keyedMcpMutationRunsAuthorizationBeforeReplayLookup() throws Exception {
        String args = "{\"checkout_id\":\"chk_1\",\"payment\":{\"instruments\":[{\"id\":\"instr_vnpay_1\","
                + "\"handler_id\":\"vnpay\",\"type\":\"bank\",\"selected\":true}]}}";
        request.addHeader("Idempotency-Key", "key-1");
        when(userRoleQueryPort.hasRole("user-1", "BUYER")).thenReturn(false);

        JsonNode denied = callTool("complete_checkout", args);

        assertThat(denied.path("isError").asBoolean()).isTrue();
        assertThat(denied.at("/content/0/text").asText()).contains("buyer_role_required");
        verify(idempotencyStore, never()).find(anyString());
        verify(checkoutService, never()).completeCheckout(anyString(), any(), anyString());
    }

    @Test
    void keyedMcpMutationRejectsOverlappingProcessingClaim() throws Exception {
        request.addHeader("Idempotency-Key", "key-busy");
        when(idempotencyStore.find(anyString())).thenReturn(Optional.empty());
        when(idempotencyStore.beginProcessing(anyString(), anyString(), any(Duration.class))).thenReturn(false);

        String body = "{\"jsonrpc\":\"2.0\",\"id\":7,\"method\":\"tools/call\",\"params\":{\"name\":"
                + "\"create_cart\",\"arguments\":" + withAgentMeta(createCartArguments()) + "}}";
        ResponseEntity<Object> response = controller.handle(body, authentication, request);

        // A key already in flight is a JSON-RPC protocol error (-32000) over HTTP 409.
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        JsonNode busy = mapper.readTree(mapper.writeValueAsString(response.getBody()));
        assertThat(busy.at("/error/code").asInt()).isEqualTo(-32000);
        assertThat(busy.at("/error/message").asText()).contains("idempotency_conflict");
        verify(cartService, never()).createCart(any(), anyString());
    }

    @Test
    void keyedMcpMutationReleasesClaimWhenToolFailsSoRetryCanRecover() throws Exception {
        request.addHeader("Idempotency-Key", "key-retry");
        when(idempotencyStore.find(anyString())).thenReturn(Optional.empty());
        when(idempotencyStore.beginProcessing(anyString(), anyString(), any(Duration.class))).thenReturn(true);
        when(cartService.createCart(any(), eq("user-1"))).thenThrow(
                new UcpProtocolException(400, "invalid_request", "Bad cart", "unrecoverable"));

        JsonNode failed = callTool("create_cart", createCartArguments());

        assertThat(failed.path("isError").asBoolean()).isTrue();
        assertThat(failed.at("/content/0/text").asText()).contains("invalid_request");
        ArgumentCaptor<String> key = ArgumentCaptor.forClass(String.class);
        verify(idempotencyStore).beginProcessing(key.capture(), anyString(), any(Duration.class));
        verify(idempotencyStore).delete(key.getValue());
        verify(idempotencyStore, never()).saveCompleted(anyString(), anyString(), any(), any());
    }

    @Test
    void readOnlyMcpToolIgnoresIdempotencyKeyAndPollsFreshState() throws Exception {
        request.addHeader("Idempotency-Key", "key-poll");
        when(checkoutService.getCheckout("chk_1", "user-1")).thenReturn(null);

        JsonNode result = callTool("get_checkout", "{\"checkout_id\":\"chk_1\"}");

        assertThat(result.path("isError").asBoolean()).isFalse();
        verify(idempotencyStore, never()).find(anyString());
        verify(idempotencyStore, never()).beginProcessing(anyString(), anyString(), any());
    }

}
