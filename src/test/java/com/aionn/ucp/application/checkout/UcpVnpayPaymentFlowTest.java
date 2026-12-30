package com.aionn.ucp.application.checkout;

import com.aionn.ucp.adapter.rest.dto.cart.request.UcpItemRequest;
import com.aionn.ucp.adapter.rest.dto.cart.request.UcpLineItemRequest;
import com.aionn.ucp.adapter.rest.dto.checkout.request.UcpCheckoutRequest;
import com.aionn.ucp.adapter.rest.dto.checkout.response.UcpCheckoutResponse;
import com.aionn.ucp.application.TestUcpProtocolPolicy;
import com.aionn.ucp.application.UcpPaymentHandlers;
import com.aionn.ucp.application.port.out.UcpCheckoutSessionPort;
import com.aionn.ucp.application.port.out.commerce.CartOperationsPort;
import com.aionn.ucp.application.port.out.commerce.CatalogQueryPort;
import com.aionn.ucp.application.port.out.commerce.CheckoutQuotePort;
import com.aionn.ucp.application.port.out.commerce.OrderPlacementPort;
import com.aionn.ucp.application.port.out.commerce.PaymentInitiationPort;
import com.aionn.ucp.application.port.out.commerce.PricingQueryPort;
import com.aionn.ucp.domain.exception.UcpProtocolException;
import com.aionn.ucp.infrastructure.persistence.InMemoryUcpCheckoutSessionAdapter;
import com.aionn.ucp.infrastructure.schema.PinnedUcpSchemaValidator;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.io.InputStream;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class UcpVnpayPaymentFlowTest {

    private static final String VNPAY_PAY_URL = "https://sandbox.vnpaytest.vn/paymentv2/vpcpay.html?vnp_Amount=10000";

    @Mock
    private PricingQueryPort pricingPort;

    @Mock
    private CatalogQueryPort catalogQueryPort;

    @Mock
    private OrderPlacementPort orderPlacementPort;

    @Mock
    private PaymentInitiationPort paymentInitiationPort;

    @Mock
    private CheckoutQuotePort checkoutQuotePort;

    private UcpCheckoutSessionPort sessionPort;
    private UcpCheckoutApplicationService service;
    private final ObjectMapper mapper = new ObjectMapper();
    private final Instant now = Instant.parse("2026-09-18T10:00:00Z");

    @BeforeEach
    void setUp() {
        Clock clock = Clock.fixed(now, ZoneId.of("UTC"));
        sessionPort = new InMemoryUcpCheckoutSessionAdapter(clock);
        service = new UcpCheckoutApplicationService(
                sessionPort,
                org.mockito.Mockito.mock(CartOperationsPort.class),
                pricingPort,
                catalogQueryPort,
                orderPlacementPort,
                new PinnedUcpSchemaValidator(),
                new TestUcpProtocolPolicy(),
                clock,
                null,
                checkoutQuotePort,
                paymentInitiationPort);
        PricingQueryPort.SkuPricing pricing = new PricingQueryPort.SkuPricing(
                "sku-1", "m-1", BigDecimal.valueOf(100), "VND", true);
        org.mockito.Mockito.lenient().when(pricingPort.resolvePricing(List.of("sku-1")))
                .thenReturn(Map.of("sku-1", pricing));
        org.mockito.Mockito.lenient().when(catalogQueryPort.findByProductOrSkuId("sku-1"))
                .thenReturn(Optional.empty());
    }

    private static final Map<String, Object> READY_BUYER = Map.of(
            "email", "buyer@example.com", "first_name", "Test", "last_name", "Buyer");

    private static Map<String, Object> readyFulfillment() {
        return Map.of("methods", List.of(Map.of(
                "id", "method_1",
                "type", "shipping",
                "selected_destination_id", "dest-1",
                "destinations", List.of(Map.of(
                        "id", "dest-1",
                        "type", "shipping_address",
                        "first_name", "Jane",
                        "last_name", "Doe",
                        "phone_number", "+84900000000",
                        "street_address", "123 Le Loi",
                        "address_locality", "Ben Nghe",
                        "address_region", "Ho Chi Minh",
                        "address_country", "VN")))));
    }

    private UcpCheckoutRequest vnpayRequest(String handlerId, String instrumentId) {
        Map<String, Object> instrument = Map.of(
                "id", instrumentId,
                "handler_id", handlerId,
                "type", "bank",
                "selected", true);
        return new UcpCheckoutRequest(
                null,
                List.of(new UcpLineItemRequest("li_1", new UcpItemRequest("sku-1"), 1)),
                READY_BUYER,
                null,
                Map.of("instruments", List.of(instrument)),
                readyFulfillment(),
                null);
    }

    @Test
    void completeWithVnpayReturnsHostedRedirectAndSyncCompletesCheckout() {
        UcpCheckoutRequest request = vnpayRequest(UcpPaymentHandlers.VNPAY_HANDLER_ID, "instr_vnpay");
        UcpCheckoutResponse created = service.createCheckout(request, "user-1");
        when(orderPlacementPort.placeHeadless(any())).thenReturn(
                new OrderPlacementPort.PlacedOrder("ord-vnpay", 100L, "VND", "PENDING", Map.of()));
        when(paymentInitiationPort.initiateVnpayPayment(eq("ord-vnpay"), eq("user-1"), eq(null),
                eq(created.id())))
                .thenReturn(new PaymentInitiationPort.Result(
                        "pay-vnpay", "INITIATED", false, VNPAY_PAY_URL, null, null, null));

        UcpCheckoutResponse pending = service.completeCheckout(created.id(), request, "user-1");

        assertThat(pending.status()).isEqualTo("complete_in_progress");
        assertThat(pending.order()).isNull();
        assertThat(pending.continueUrl()).isEqualTo(VNPAY_PAY_URL);
        assertThat(pending.actions()).isNull();
        assertThat(pending.ucp().paymentHandlers()).containsKey(UcpPaymentHandlers.VNPAY_HANDLER_KEY);
        String pendingJson = mapper.valueToTree(pending).toString();
        assertThat(pendingJson).doesNotContain("_ucp_");
        verify(orderPlacementPort).placeHeadless(argThat(cmd -> cmd instanceof OrderPlacementPort.PlaceCommand c
                && UcpPaymentHandlers.VNPAY_HANDLER_ID.equals(c.paymentMethodId())
                && created.id().equals(c.idempotencyKey())));
        verify(paymentInitiationPort).initiateVnpayPayment(
                "ord-vnpay", "user-1", null, created.id());
        // Internal correlation keys stay on the stored session only; responses never expose them.
        assertThat(sessionPort.findById(created.id()).orElseThrow().payment())
                .containsEntry("_ucp_payment_id", "pay-vnpay")
                .containsEntry("_ucp_action_url", VNPAY_PAY_URL);

        when(paymentInitiationPort.syncPayment("pay-vnpay", "user-1")).thenReturn(
                new PaymentInitiationPort.Result("pay-vnpay", "PAID", true, null, null, null, null));

        UcpCheckoutResponse completed = service.getCheckout(created.id(), "user-1");

        assertThat(completed.status()).isEqualTo("completed");
        assertThat(completed.order().id()).isEqualTo("ord-vnpay");
        assertThat(completed.continueUrl()).isNull();
        assertThat(completed.actions()).isNull();
        verify(paymentInitiationPort).syncPayment("pay-vnpay", "user-1");
    }

    @Test
    void completeAcceptsVnpayHandlerKeyAsWellAsHandlerId() {
        UcpCheckoutRequest request = vnpayRequest(UcpPaymentHandlers.VNPAY_HANDLER_KEY, "instr_vnpay_key");
        UcpCheckoutResponse created = service.createCheckout(request, "user-1");
        when(orderPlacementPort.placeHeadless(any())).thenReturn(
                new OrderPlacementPort.PlacedOrder("ord-vnpay-key", 100L, "VND", "PENDING", Map.of()));
        when(paymentInitiationPort.initiateVnpayPayment(eq("ord-vnpay-key"), eq("user-1"), eq(null),
                eq(created.id())))
                .thenReturn(new PaymentInitiationPort.Result(
                        "pay-vnpay-key", "INITIATED", false, VNPAY_PAY_URL, null, null, null));

        UcpCheckoutResponse pending = service.completeCheckout(created.id(), request, "user-1");

        assertThat(pending.status()).isEqualTo("complete_in_progress");
        assertThat(pending.continueUrl()).isEqualTo(VNPAY_PAY_URL);
    }

    @Test
    void vnpaySyncFailureCancelsCheckout() {
        UcpCheckoutRequest request = vnpayRequest(UcpPaymentHandlers.VNPAY_HANDLER_ID, "instr_vnpay_fail");
        UcpCheckoutResponse created = service.createCheckout(request, "user-1");
        when(orderPlacementPort.placeHeadless(any())).thenReturn(
                new OrderPlacementPort.PlacedOrder("ord-vnpay-fail", 100L, "VND", "PENDING", Map.of()));
        when(paymentInitiationPort.initiateVnpayPayment(eq("ord-vnpay-fail"), eq("user-1"), eq(null),
                eq(created.id())))
                .thenReturn(new PaymentInitiationPort.Result(
                        "pay-vnpay-fail", "INITIATED", false, VNPAY_PAY_URL, null, null, null));
        UcpCheckoutResponse pending = service.completeCheckout(created.id(), request, "user-1");
        assertThat(pending.status()).isEqualTo("complete_in_progress");

        when(paymentInitiationPort.syncPayment("pay-vnpay-fail", "user-1")).thenReturn(
                new PaymentInitiationPort.Result(
                        "pay-vnpay-fail", "FAILED", false, null, null, "VNPAY_24",
                        "Transaction cancelled by customer"));

        UcpCheckoutResponse canceled = service.getCheckout(created.id(), "user-1");

        assertThat(canceled.status()).isEqualTo("canceled");
        assertThat(canceled.order()).isNull();
        assertThat(canceled.continueUrl()).isNull();
    }

    @Test
    void vnpayInitiationFailureRevertsCheckoutToIncompleteAndAllowsRetry() {
        UcpCheckoutRequest request = vnpayRequest(UcpPaymentHandlers.VNPAY_HANDLER_ID, "instr_vnpay_retry");
        UcpCheckoutResponse created = service.createCheckout(request, "user-1");
        when(orderPlacementPort.placeHeadless(any())).thenReturn(
                new OrderPlacementPort.PlacedOrder("ord-vnpay-retry", 100L, "VND", "PENDING", Map.of()));
        when(paymentInitiationPort.initiateVnpayPayment(eq("ord-vnpay-retry"), eq("user-1"), eq(null),
                eq(created.id())))
                .thenThrow(new IllegalStateException("payment gateway temporarily unavailable"))
                .thenReturn(new PaymentInitiationPort.Result(
                        "pay-vnpay-retry", "INITIATED", false, VNPAY_PAY_URL, null, null, null));

        assertThatThrownBy(() -> service.completeCheckout(created.id(), request, "user-1"))
                .hasMessageContaining("temporarily unavailable");
        assertThat(sessionPort.findById(created.id()).orElseThrow().status()).isEqualTo("incomplete");

        UcpCheckoutResponse pending = service.completeCheckout(created.id(), request, "user-1");

        assertThat(pending.status()).isEqualTo("complete_in_progress");
        assertThat(pending.continueUrl()).isEqualTo(VNPAY_PAY_URL);
    }

    @Test
    void vnpayInitiationFailedResultCancelsCheckoutAndReturnsPaymentFailed() {
        UcpCheckoutRequest request = vnpayRequest(UcpPaymentHandlers.VNPAY_HANDLER_ID, "instr_vnpay_declined");
        UcpCheckoutResponse created = service.createCheckout(request, "user-1");
        when(orderPlacementPort.placeHeadless(any())).thenReturn(
                new OrderPlacementPort.PlacedOrder("ord-vnpay-declined", 100L, "VND", "PENDING", Map.of()));
        when(paymentInitiationPort.initiateVnpayPayment(eq("ord-vnpay-declined"), eq("user-1"), eq(null),
                eq(created.id())))
                .thenReturn(new PaymentInitiationPort.Result(
                        "pay-vnpay-declined", "FAILED", false, null, null, "VNPAY_ERROR",
                        "VNPay TMN code is not configured"));

        assertThatThrownBy(() -> service.completeCheckout(created.id(), request, "user-1"))
                .isInstanceOf(UcpProtocolException.class)
                .hasMessageContaining("VNPay TMN code is not configured")
                .satisfies(ex -> {
                    var protocolEx = (UcpProtocolException) ex;
                    assertThat(protocolEx.getStatusCode()).isEqualTo(402);
                    assertThat(protocolEx.getErrorCode()).isEqualTo("payment_failed");
                });
        var stored = sessionPort.findById(created.id()).orElseThrow();
        assertThat(stored.status()).isEqualTo("canceled");
        assertThat(stored.orderId()).isEqualTo("ord-vnpay-declined");
        verify(paymentInitiationPort).cancelPendingForOrder(eq("ord-vnpay-declined"), eq("PAYMENT_FAILED"),
                eq("Payment authentication could not be presented"));
    }

    @Test
    void vnpayPendingWithoutRedirectUrlCancelsCheckoutAndPendingPayment() {
        UcpCheckoutRequest request = vnpayRequest(UcpPaymentHandlers.VNPAY_HANDLER_ID, "instr_vnpay_no_url");
        UcpCheckoutResponse created = service.createCheckout(request, "user-1");
        when(orderPlacementPort.placeHeadless(any())).thenReturn(
                new OrderPlacementPort.PlacedOrder("ord-vnpay-no-url", 100L, "VND", "PENDING", Map.of()));
        when(paymentInitiationPort.initiateVnpayPayment(eq("ord-vnpay-no-url"), eq("user-1"), eq(null),
                eq(created.id())))
                .thenReturn(new PaymentInitiationPort.Result(
                        "pay-vnpay-no-url", "INITIATED", false, null, null, null, null));

        assertThatThrownBy(() -> service.completeCheckout(created.id(), request, "user-1"))
                .isInstanceOf(UcpProtocolException.class)
                .satisfies(ex -> {
                    var protocolEx = (UcpProtocolException) ex;
                    assertThat(protocolEx.getStatusCode()).isEqualTo(402);
                    assertThat(protocolEx.getErrorCode()).isEqualTo("payment_failed");
                });
        verify(paymentInitiationPort).cancelPendingForOrder(eq("ord-vnpay-no-url"), eq("PAYMENT_FAILED"),
                eq("Payment authentication could not be presented"));
        var stored = sessionPort.findById(created.id()).orElseThrow();
        assertThat(stored.status()).isEqualTo("canceled");
        assertThat(stored.orderId()).isEqualTo("ord-vnpay-no-url");
    }

    @Test
    void vnpayHandlerSchemaAndSpecResourcesAreServedFromClasspath() throws Exception {
        try (InputStream schema = getClass().getResourceAsStream("/static/ucp/schemas/vnpay.json");
                InputStream spec = getClass().getResourceAsStream("/static/ucp/schemas/vnpay.md")) {
            assertThat(schema).isNotNull();
            assertThat(spec).isNotNull();
            String specText = new String(spec.readAllBytes(), StandardCharsets.UTF_8);
            assertThat(specText).contains(UcpPaymentHandlers.VNPAY_HANDLER_KEY);
            var schemaTree = mapper.readTree(schema.readAllBytes());
            assertThat(schemaTree.at("/$id").asText())
                    .isEqualTo(UcpPaymentHandlers.VNPAY_SCHEMA_URL);
            assertThat(schemaTree.at("/properties/config/properties/provider/const").asText())
                    .isEqualTo("vnpay");
            assertThat(schemaTree.at("/properties/instrument/properties/type/const").asText())
                    .isEqualTo("bank");
        }
    }
}
