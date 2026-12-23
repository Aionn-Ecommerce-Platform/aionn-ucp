package com.aionn.ucp.adapter.rest.contract;

import com.aionn.ucp.adapter.rest.advice.UcpControllerAdvice;
import com.aionn.ucp.adapter.rest.controller.UcpCartController;
import com.aionn.ucp.adapter.rest.controller.UcpOrderController;
import com.aionn.ucp.adapter.rest.dto.cart.UcpResponseMetadata;
import com.aionn.ucp.adapter.rest.dto.cart.request.UcpCartRequest;
import com.aionn.ucp.adapter.rest.dto.cart.response.UcpCartResponse;
import com.aionn.ucp.adapter.rest.dto.cart.response.UcpItemResponse;
import com.aionn.ucp.adapter.rest.dto.cart.response.UcpLineItemResponse;
import com.aionn.ucp.adapter.rest.dto.cart.response.UcpTotalResponse;
import com.aionn.ucp.adapter.rest.dto.order.UcpOrderModels.UcpExpectationDto;
import com.aionn.ucp.adapter.rest.dto.order.UcpOrderModels.UcpExpectationLineItemDto;
import com.aionn.ucp.adapter.rest.dto.order.UcpOrderModels.UcpOrderFulfillmentDto;
import com.aionn.ucp.adapter.rest.dto.order.UcpOrderModels.UcpOrderLineItemDto;
import com.aionn.ucp.adapter.rest.dto.order.UcpOrderModels.UcpOrderQuantityDto;
import com.aionn.ucp.adapter.rest.dto.order.UcpOrderModels.UcpOrderResponse;
import com.aionn.ucp.adapter.rest.dto.order.UcpOrderModels.UcpPostalAddressDto;
import com.aionn.ucp.adapter.rest.support.UcpCallerResolver;
import com.aionn.ucp.application.UcpProtocolConstants;
import com.aionn.ucp.application.cart.UcpCartApplicationService;
import com.aionn.ucp.application.order.UcpOrderApplicationService;
import com.aionn.ucp.application.port.out.UcpIdentityLinkPort;
import com.aionn.ucp.infrastructure.schema.PinnedUcpSchemaValidator;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.time.Clock;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Contract test for the UCP REST adapter (cart and order endpoints): the serialized JSON must
 * satisfy the pinned UCP 2026-08-25 JSON Schemas.
 */
@ExtendWith(MockitoExtension.class)
class UcpCartOrderResponseContractTest {

    private static final String VERSION = UcpProtocolConstants.VERSION;

    @Mock
    private UcpCartApplicationService cartService;
    @Mock
    private UcpOrderApplicationService orderService;
    @Mock
    private UcpIdentityLinkPort identityLinkPort;

    private MockMvc mockMvc;
    private final ObjectMapper objectMapper = new ObjectMapper();
    private final PinnedUcpSchemaValidator schemaValidator = new PinnedUcpSchemaValidator();

    @BeforeEach
    void setUp() {
        mockMvc = MockMvcBuilders
                .standaloneSetup(
                        new UcpCartController(cartService, new UcpCallerResolver(identityLinkPort, Clock.systemUTC())),
                        new UcpOrderController(orderService,
                                new UcpCallerResolver(identityLinkPort, Clock.systemUTC())))
                .setControllerAdvice(new UcpControllerAdvice())
                .build();
    }

    private UcpCartResponse cartResponse(String cartId) {
        return new UcpCartResponse(
                UcpResponseMetadata.success(VERSION),
                cartId,
                "USD",
                List.of(new UcpLineItemResponse(
                        "li_1",
                        new UcpItemResponse("sku-1", "Sample Item", 1500L, null),
                        1,
                        List.of(UcpTotalResponse.subtotal(1500L), UcpTotalResponse.total(1500L)))),
                List.of(UcpTotalResponse.subtotal(1500L), UcpTotalResponse.total(1500L)),
                "2026-09-25T10:00:00Z",
                null);
    }

    private UcpOrderResponse orderResponse(String orderId) {
        return new UcpOrderResponse(
                UcpResponseMetadata.success(VERSION),
                orderId,
                "Order #" + orderId,
                "chk_" + orderId,
                "https://aionn.vn/orders/" + orderId,
                List.of(new UcpOrderLineItemDto(
                        "line_1",
                        new UcpItemResponse("sku-1", "Product 1", 1000L, null),
                        new UcpOrderQuantityDto(1, 1, 1),
                        List.of(UcpTotalResponse.total(1000L)),
                        "fulfilled")),
                new UcpOrderFulfillmentDto(
                        List.of(new UcpExpectationDto(
                                "exp_1",
                                List.of(new UcpExpectationLineItemDto("line_1", 1)),
                                "shipping",
                                new UcpPostalAddressDto(null, null, null, null, null, null, null, null, null),
                                "Standard Delivery",
                                "now")),
                        null),
                "USD",
                List.of(UcpTotalResponse.subtotal(1000L), UcpTotalResponse.total(1000L)),
                null, null, null, null);
    }

    @Test
    void createCartResponseMatchesPinnedUcpSchema() throws Exception {
        when(cartService.createCart(any(UcpCartRequest.class), any())).thenReturn(cartResponse("cart_123"));
        MvcResult result = mockMvc.perform(post("/ucp/v1/carts")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"line_items\":[{\"item\":{\"id\":\"sku-1\"},\"quantity\":1}]}"))
                .andExpect(status().isCreated())
                .andReturn();
        JsonNode body = objectMapper.readTree(result.getResponse().getContentAsString());

        assertThatCode(() -> schemaValidator.validate(UcpProtocolConstants.CART_SCHEMA_URI, body))
                .doesNotThrowAnyException();
    }

    @Test
    void getCartResponseMatchesPinnedUcpSchema() throws Exception {
        when(cartService.getCart(eq("cart_123"), any())).thenReturn(cartResponse("cart_123"));
        MvcResult result = mockMvc.perform(get("/ucp/v1/carts/cart_123"))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode body = objectMapper.readTree(result.getResponse().getContentAsString());

        assertThatCode(() -> schemaValidator.validate(UcpProtocolConstants.CART_SCHEMA_URI, body))
                .doesNotThrowAnyException();
    }

    @Test
    void getOrderResponseMatchesPinnedUcpSchema() throws Exception {
        String orderId = "ord_100";
        String userId = "test-user";
        when(orderService.getOrder(eq(orderId), eq(userId))).thenReturn(orderResponse(orderId));
        UsernamePasswordAuthenticationToken auth = new UsernamePasswordAuthenticationToken(
                userId, "password", List.of(new SimpleGrantedAuthority("ROLE_USER")));

        MvcResult result = mockMvc.perform(get("/ucp/v1/orders/{id}", orderId)
                        .principal(auth)
                        .accept(MediaType.APPLICATION_JSON))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode body = objectMapper.readTree(result.getResponse().getContentAsString());

        assertThatCode(() -> schemaValidator.validate(UcpProtocolConstants.ORDER_SCHEMA_URI, body))
                .doesNotThrowAnyException();
    }
}
