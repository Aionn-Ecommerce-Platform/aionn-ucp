package com.aionn.ucp.application.checkout;

import com.aionn.ucp.adapter.rest.dto.checkout.request.UcpCheckoutRequest;
import com.aionn.ucp.adapter.rest.dto.checkout.response.UcpCheckoutResponse;
import com.aionn.ucp.application.TestUcpProtocolPolicy;
import com.aionn.ucp.application.UcpPaymentHandlers;
import com.aionn.ucp.application.port.out.UcpCheckoutSessionPort;
import com.aionn.ucp.application.port.out.UcpOrderCreatedNotifierPort;
import com.aionn.ucp.application.port.out.commerce.CartOperationsPort;
import com.aionn.ucp.application.port.out.commerce.CatalogQueryPort;
import com.aionn.ucp.application.port.out.commerce.CheckoutQuotePort;
import com.aionn.ucp.application.port.out.commerce.OrderPlacementPort;
import com.aionn.ucp.application.port.out.commerce.PaymentInitiationPort;
import com.aionn.ucp.application.port.out.commerce.PricingQueryPort;
import com.aionn.ucp.application.port.out.commerce.SavedPaymentMethodQueryPort;
import com.aionn.ucp.domain.model.UcpCheckoutSession;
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
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class UcpStripePaymentFlowTest {

    private static final String SAVED_METHOD_ID = "method-1";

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

    @Mock
    private SavedPaymentMethodQueryPort savedPaymentMethodQueryPort;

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
                paymentInitiationPort,
                savedPaymentMethodQueryPort);
        PricingQueryPort.SkuPricing pricing = new PricingQueryPort.SkuPricing(
                "sku-1", "m-1", BigDecimal.valueOf(100), "VND", true);
        org.mockito.Mockito.lenient().when(pricingPort.resolvePricing(List.of("sku-1")))
                .thenReturn(Map.of("sku-1", pricing));
        org.mockito.Mockito.lenient().when(catalogQueryPort.findByProductOrSkuId("sku-1"))
                .thenReturn(Optional.empty());
        org.mockito.Mockito.lenient().when(savedPaymentMethodQueryPort.listVerifiedForUser("user-1"))
                .thenReturn(List.of(new SavedPaymentMethodQueryPort.SavedPaymentMethod(
                        SAVED_METHOD_ID, "VISA", "4242", "VERIFIED", now)));
    }

    private static Map<String, Object> savedCardPayment(String methodId) {
        Map<String, Object> instrument = Map.of(
                "id", "instr_1",
                "handler_id", UcpPaymentHandlers.STRIPE_HANDLER_ID,
                "type", "card",
                "selected", true,
                "credential", Map.of("type", "saved_payment_method", "id", methodId));
        return Map.of("instruments", List.of(instrument));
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

    private static UcpCheckoutRequest requestWithPayment(Map<String, Object> payment) {
        return new UcpCheckoutRequest(
                null,
                List.of(new com.aionn.ucp.adapter.rest.dto.cart.request.UcpLineItemRequest(
                        "li_1",
                        new com.aionn.ucp.adapter.rest.dto.cart.request.UcpItemRequest("sku-1"),
                        1)),
                READY_BUYER,
                null,
                payment,
                readyFulfillment(),
                null);
    }

    @Test
    void completeWithSavedCardPaysAndDoesNotPersistCredential() {
        Map<String, Object> payment = savedCardPayment(SAVED_METHOD_ID);
        UcpCheckoutRequest createRequest = requestWithPayment(payment);
        UcpCheckoutResponse created = service.createCheckout(createRequest, "user-1");
        var stored = sessionPort.findById(created.id()).orElseThrow();
        assertThat(mapper.valueToTree(stored.payment()).toString()).doesNotContain(SAVED_METHOD_ID);
        assertThat(mapper.valueToTree(stored.payment()).toString()).doesNotContain("credential");

        OrderPlacementPort.PlacedOrder placed = new OrderPlacementPort.PlacedOrder(
                "ord-1", 100L, "VND", "PENDING", Map.of());
        when(orderPlacementPort.placeHeadless(any())).thenReturn(placed);
        when(paymentInitiationPort.initiateSavedCardPayment(eq("ord-1"), eq("user-1"), eq(SAVED_METHOD_ID),
                any(String.class), eq(created.id())))
                .thenReturn(new PaymentInitiationPort.Result(
                        "pay-1", "PAID", true, null, null, null, null));

        UcpCheckoutResponse completed = service.completeCheckout(created.id(), createRequest, "user-1");

        assertThat(completed.status()).isEqualTo("completed");
        assertThat(completed.order().id()).isEqualTo("ord-1");
        assertThat(mapper.valueToTree(completed).toString()).doesNotContain(SAVED_METHOD_ID);
        assertThat(completed.payment().toString()).doesNotContain("credential");
        verify(orderPlacementPort).placeHeadless(argThat(cmd -> cmd instanceof OrderPlacementPort.PlaceCommand c
                && UcpPaymentHandlers.STRIPE_HANDLER_ID.equals(c.paymentMethodId())
                && created.id().equals(c.idempotencyKey())));
        verify(paymentInitiationPort).initiateSavedCardPayment(eq("ord-1"), eq("user-1"), eq(SAVED_METHOD_ID),
                any(String.class), eq(created.id()));
    }

    @Test
    void rejectsRawStripeTokenCredentialWithoutPlacingOrder() {
        Map<String, Object> instrument = Map.of(
                "id", "instr_1",
                "handler_id", UcpPaymentHandlers.STRIPE_HANDLER_ID,
                "type", "card",
                "selected", true,
                "credential", Map.of("type", "stripe_payment_method", "token", "pm_card_visa"));
        UcpCheckoutRequest request = requestWithPayment(Map.of("instruments", List.of(instrument)));
        UcpCheckoutResponse created = service.createCheckout(request, "user-1");

        assertThatThrownBy(() -> service.completeCheckout(created.id(), request, "user-1"))
                .isInstanceOf(com.aionn.ucp.domain.exception.UcpProtocolException.class)
                .satisfies(ex -> {
                    var protocolEx = (com.aionn.ucp.domain.exception.UcpProtocolException) ex;
                    assertThat(protocolEx.getStatusCode()).isEqualTo(400);
                    assertThat(protocolEx.getErrorCode()).isEqualTo("invalid_request");
                });
        org.mockito.Mockito.verify(orderPlacementPort, never()).placeHeadless(any());
        verify(paymentInitiationPort, never()).initiateSavedCardPayment(any(), any(), any(), any(), any());
    }

    @Test
    void rejectsSavedCardNotOwnedByBuyerWithoutPlacingOrder() {
        UcpCheckoutRequest request = requestWithPayment(savedCardPayment("someone-elses-card"));
        UcpCheckoutResponse created = service.createCheckout(request, "user-1");

        assertThatThrownBy(() -> service.completeCheckout(created.id(), request, "user-1"))
                .isInstanceOf(com.aionn.ucp.domain.exception.UcpProtocolException.class)
                .satisfies(ex -> {
                    var protocolEx = (com.aionn.ucp.domain.exception.UcpProtocolException) ex;
                    assertThat(protocolEx.getStatusCode()).isEqualTo(400);
                    assertThat(protocolEx.getErrorCode()).isEqualTo("invalid_request");
                });
        org.mockito.Mockito.verify(orderPlacementPort, never()).placeHeadless(any());
    }

    @Test
    void failedSavedCardPaymentIsReportedAndSessionStaysSanitized() {
        UcpCheckoutRequest request = requestWithPayment(savedCardPayment(SAVED_METHOD_ID));
        UcpCheckoutResponse created = service.createCheckout(request, "user-1");
        when(orderPlacementPort.placeHeadless(any())).thenReturn(
                new OrderPlacementPort.PlacedOrder("ord-2", 100L, "VND", "PENDING", Map.of()));
        when(paymentInitiationPort.initiateSavedCardPayment(eq("ord-2"), eq("user-1"), eq(SAVED_METHOD_ID),
                any(String.class), eq(created.id())))
                .thenReturn(new PaymentInitiationPort.Result(
                        "pay-2", "FAILED", false, null, null, "STRIPE_CARD_DECLINED", "Card declined"));

        assertThatThrownBy(() -> service.completeCheckout(created.id(), request, "user-1"))
                .hasMessageContaining("Card declined");
        var stored = sessionPort.findById(created.id()).orElseThrow();
        assertThat(stored.status()).isEqualTo("canceled");
        assertThat(stored.orderId()).isEqualTo("ord-2");
        assertThat(stored.payment().toString()).doesNotContain(SAVED_METHOD_ID);
    }

    @Test
    void paymentInitiationFailureRevertsCheckoutToIncompleteAndAllowsRetry() {
        UcpCheckoutRequest request = requestWithPayment(savedCardPayment(SAVED_METHOD_ID));
        UcpCheckoutResponse created = service.createCheckout(request, "user-1");
        when(orderPlacementPort.placeHeadless(any())).thenReturn(
                new OrderPlacementPort.PlacedOrder("ord-payretry", 100L, "VND", "PENDING", Map.of()));
        when(paymentInitiationPort.initiateSavedCardPayment(eq("ord-payretry"), eq("user-1"),
                eq(SAVED_METHOD_ID), any(String.class), eq(created.id())))
                .thenThrow(new IllegalStateException("payment gateway temporarily unavailable"))
                .thenReturn(new PaymentInitiationPort.Result("pay-retry", "PAID", true, null, null, null, null));

        assertThatThrownBy(() -> service.completeCheckout(created.id(), request, "user-1"))
                .hasMessageContaining("temporarily unavailable");
        assertThat(sessionPort.findById(created.id()).orElseThrow().status()).isEqualTo("incomplete");

        UcpCheckoutResponse completed = service.completeCheckout(created.id(), request, "user-1");

        assertThat(completed.status()).isEqualTo("completed");
        assertThat(completed.order().id()).isEqualTo("ord-payretry");
    }

    @Test
    void paymentRetryAfterPlacementReplaysPlacementBeforeStockGateEvenWhenCatalogReportsOutOfStock() {
        UcpCheckoutRequest request = requestWithPayment(savedCardPayment(SAVED_METHOD_ID));
        UcpCheckoutResponse created = service.createCheckout(request, "user-1");
        when(orderPlacementPort.placeHeadless(any())).thenReturn(
                new OrderPlacementPort.PlacedOrder("ord-oos-retry", 100L, "VND", "PENDING", Map.of()));
        when(paymentInitiationPort.initiateSavedCardPayment(eq("ord-oos-retry"), eq("user-1"),
                eq(SAVED_METHOD_ID), any(String.class), eq(created.id())))
                .thenThrow(new IllegalStateException("payment gateway temporarily unavailable"))
                .thenReturn(new PaymentInitiationPort.Result(
                        "pay-oos-retry", "PAID", true, null, null, null, null));

        assertThatThrownBy(() -> service.completeCheckout(created.id(), request, "user-1"))
                .hasMessageContaining("temporarily unavailable");
        UcpCheckoutSession reverted = sessionPort.findById(created.id()).orElseThrow();
        assertThat(reverted.status()).isEqualTo("incomplete");
        assertThat(reverted.orderId()).isEqualTo("ord-oos-retry");

        when(catalogQueryPort.findByProductOrSkuId("sku-1")).thenReturn(Optional.of(
                new CatalogQueryPort.ProductView("p-1", "Unavailable Item", "desc", List.of(),
                        List.of(new CatalogQueryPort.VariantView("sku-1", "Default",
                                BigDecimal.TEN, "VND", false, Map.of())))));

        UcpCheckoutResponse completed = service.completeCheckout(created.id(), request, "user-1");

        assertThat(completed.status()).isEqualTo("completed");
        assertThat(completed.order().id()).isEqualTo("ord-oos-retry");
        verify(orderPlacementPort, times(2)).placeHeadless(argThat(cmd ->
                cmd instanceof OrderPlacementPort.PlaceCommand c
                        && created.id().equals(c.idempotencyKey())));
    }

    @Test
    void announceFailureAfterCapturedPaymentRetriesWithoutInitiatingPaymentAgain() {
        UcpCheckoutRequest request = requestWithPayment(savedCardPayment(SAVED_METHOD_ID));
        UcpCheckoutResponse created = service.createCheckout(request, "user-1");
        UcpOrderCreatedNotifierPort notifier = org.mockito.Mockito.mock(UcpOrderCreatedNotifierPort.class);
        service.setOrderCreatedNotifier(notifier);
        when(orderPlacementPort.placeHeadless(any())).thenReturn(
                new OrderPlacementPort.PlacedOrder("ord-announce", 100L, "VND", "PENDING", Map.of()));
        when(paymentInitiationPort.initiateSavedCardPayment(eq("ord-announce"), eq("user-1"),
                eq(SAVED_METHOD_ID), any(String.class), eq(created.id())))
                .thenReturn(new PaymentInitiationPort.Result(
                        "pay-announce", "PAID", true, null, null, null, null));
        doThrow(new IllegalStateException("Order ord-announce is not readable yet; retry to announce it"))
                .doNothing()
                .when(notifier).orderCreated(any());

        assertThatThrownBy(() -> service.completeCheckout(created.id(), request, "user-1"))
                .hasMessageContaining("not readable yet");
        UcpCheckoutSession reverted = sessionPort.findById(created.id()).orElseThrow();
        assertThat(reverted.status()).isEqualTo("incomplete");
        assertThat(reverted.orderId()).isEqualTo("ord-announce");

        UcpCheckoutResponse retried = service.completeCheckout(created.id(), request, "user-1");

        assertThat(retried.status()).isEqualTo("completed");
        assertThat(retried.order().id()).isEqualTo("ord-announce");
        verify(orderPlacementPort, times(2)).placeHeadless(argThat(cmd ->
                cmd instanceof OrderPlacementPort.PlaceCommand c
                        && created.id().equals(c.idempotencyKey())));
        verify(paymentInitiationPort, times(1)).initiateSavedCardPayment(
                any(), any(), any(), any(), any());
        verify(notifier, times(2)).orderCreated(any());
    }

    @Test
    void requiresActionWithoutRedirectUrlCancelsCheckoutAndPendingPayment() {
        UcpCheckoutRequest request = requestWithPayment(savedCardPayment(SAVED_METHOD_ID));
        UcpCheckoutResponse created = service.createCheckout(request, "user-1");
        when(orderPlacementPort.placeHeadless(any())).thenReturn(
                new OrderPlacementPort.PlacedOrder("ord-nodev", 100L, "VND", "PENDING", Map.of()));
        when(paymentInitiationPort.initiateSavedCardPayment(eq("ord-nodev"), eq("user-1"),
                eq(SAVED_METHOD_ID), any(String.class), eq(created.id())))
                .thenReturn(new PaymentInitiationPort.Result("pay-nodev", "INITIATED", false, null, null, null, null));

        assertThatThrownBy(() -> service.completeCheckout(created.id(), request, "user-1"))
                .isInstanceOf(com.aionn.ucp.domain.exception.UcpProtocolException.class)
                .satisfies(ex -> {
                    var protocolEx = (com.aionn.ucp.domain.exception.UcpProtocolException) ex;
                    assertThat(protocolEx.getStatusCode()).isEqualTo(402);
                    assertThat(protocolEx.getErrorCode()).isEqualTo("payment_failed");
                });
        verify(paymentInitiationPort).cancelPendingForOrder(eq("ord-nodev"), eq("PAYMENT_FAILED"),
                eq("Payment authentication could not be presented"));
        var stored = sessionPort.findById(created.id()).orElseThrow();
        assertThat(stored.status()).isEqualTo("canceled");
        assertThat(stored.orderId()).isEqualTo("ord-nodev");
    }

    @Test
    void placementFailureRevertsCheckoutToIncompleteForCorrection() {
        UcpCheckoutRequest create = new UcpCheckoutRequest(
                null,
                List.of(new com.aionn.ucp.adapter.rest.dto.cart.request.UcpLineItemRequest(
                        "li_1",
                        new com.aionn.ucp.adapter.rest.dto.cart.request.UcpItemRequest("sku-1"),
                        1)),
                READY_BUYER, null, null, readyFulfillment(), null);
        UcpCheckoutResponse created = service.createCheckout(create, "user-1");
        Map<String, Object> codPayment = Map.of("instruments", List.of(Map.of(
                "id", "instr_cod",
                "handler_id", "cod",
                "type", "cash",
                "selected", true)));
        UcpCheckoutRequest complete = new UcpCheckoutRequest(null, null, null, null, codPayment, null, null);
        when(orderPlacementPort.placeHeadless(any()))
                .thenThrow(new IllegalStateException("Voucher invalid: voucher-not-found"))
                .thenReturn(new OrderPlacementPort.PlacedOrder("ord-place-retry", 100L, "VND", "PENDING", Map.of()));

        assertThatThrownBy(() -> service.completeCheckout(created.id(), complete, "user-1"))
                .hasMessageContaining("Voucher invalid");
        assertThat(sessionPort.findById(created.id()).orElseThrow().status()).isEqualTo("incomplete");

        UcpCheckoutResponse completed = service.completeCheckout(created.id(), complete, "user-1");

        assertThat(completed.status()).isEqualTo("completed");
        assertThat(completed.order().id()).isEqualTo("ord-place-retry");
    }

    @Test
    void rejectsUnsupportedPaymentHandlerOnComplete() {
        UcpCheckoutRequest create = new UcpCheckoutRequest(
                null,
                List.of(new com.aionn.ucp.adapter.rest.dto.cart.request.UcpLineItemRequest(
                        "li_1",
                        new com.aionn.ucp.adapter.rest.dto.cart.request.UcpItemRequest("sku-1"),
                        1)),
                null, null, null, null, null);
        UcpCheckoutResponse created = service.createCheckout(create, "user-1");
        Map<String, Object> instrument = Map.of(
                "id", "instr_x",
                "handler_id", "vnpay_handler",
                "type", "card",
                "selected", true);
        UcpCheckoutRequest complete = new UcpCheckoutRequest(
                null, null, null, null,
                Map.of("instruments", List.of(instrument)), null, null);

        assertThatThrownBy(() -> service.completeCheckout(created.id(), complete, "user-1"))
                .isInstanceOf(com.aionn.ucp.domain.exception.UcpProtocolException.class)
                .satisfies(ex -> {
                    var protocolEx = (com.aionn.ucp.domain.exception.UcpProtocolException) ex;
                    assertThat(protocolEx.getStatusCode()).isEqualTo(400);
                    assertThat(protocolEx.getErrorCode()).isEqualTo("invalid_request");
                });
        org.mockito.Mockito.verify(orderPlacementPort, org.mockito.Mockito.never()).placeHeadless(any());
    }

    @Test
    void rejectsRequestThatFailsCanonicalSchemaValidation() {
        UcpCheckoutRequest request = new UcpCheckoutRequest(
                null,
                List.of(new com.aionn.ucp.adapter.rest.dto.cart.request.UcpLineItemRequest(
                        "li_1",
                        new com.aionn.ucp.adapter.rest.dto.cart.request.UcpItemRequest("sku-1"),
                        1)),
                null, null, null, null,
                Map.of("codes", "SAVE10"));

        assertThatThrownBy(() -> service.createCheckout(request, "user-1"))
                .isInstanceOf(com.aionn.ucp.domain.exception.UcpProtocolException.class)
                .satisfies(ex -> {
                    var protocolEx = (com.aionn.ucp.domain.exception.UcpProtocolException) ex;
                    assertThat(protocolEx.getStatusCode()).isEqualTo(400);
                    assertThat(protocolEx.getErrorCode()).isEqualTo("invalid_request");
                });
    }

    @Test
    void discountCodesMapToVoucherQuoteAndResponseExtension() {
        Map<String, Object> destination = Map.of(
                "id", "dest-1",
                "type", "shipping_address",
                "first_name", "Jane",
                "last_name", "Doe",
                "phone_number", "+84900000000",
                "street_address", "123 Main St",
                "address_locality", "Hanoi",
                "address_region", "HN",
                "address_country", "VN");
        Map<String, Object> fulfillment = Map.of("methods", List.of(Map.of(
                "type", "shipping",
                "selected_destination_id", "dest-1",
                "destinations", List.of(destination))));
        when(checkoutQuotePort.quote(any())).thenReturn(new CheckoutQuotePort.Quote(
                "VND", 100L, 0L, 20L, 80L, List.of(new CheckoutQuotePort.LinePrice("sku-1", 100L, 100L)),
                List.of(new CheckoutQuotePort.AppliedDiscount("SAVE10", 20L, false))));

        UcpCheckoutRequest request = new UcpCheckoutRequest(
                null,
                List.of(new com.aionn.ucp.adapter.rest.dto.cart.request.UcpLineItemRequest(
                        "li_1",
                        new com.aionn.ucp.adapter.rest.dto.cart.request.UcpItemRequest("sku-1"),
                        1)),
                null,
                null,
                null,
                fulfillment,
                Map.of("codes", List.of("SAVE10")));

        UcpCheckoutResponse response = service.createCheckout(request, "user-1");

        assertThat(response.discounts()).isNotNull();
        assertThat(response.discounts().toString()).contains("SAVE10").contains("20");
        verify(checkoutQuotePort, org.mockito.Mockito.atLeastOnce()).quote(
                argThat(q -> q instanceof CheckoutQuotePort.QuoteRequest qr
                        && "SAVE10".equals(qr.voucherCode())));
    }

    @Test
    void multipleDiscountCodesAreCarriedThroughCheckoutAndForwardedAtCompletion() {
        Map<String, Object> destination = Map.of(
                "id", "dest-1",
                "type", "shipping_address",
                "first_name", "Jane",
                "last_name", "Doe",
                "phone_number", "+84900000000",
                "street_address", "123 Main St",
                "address_locality", "Hanoi",
                "address_region", "HN",
                "address_country", "VN");
        Map<String, Object> fulfillment = Map.of("methods", List.of(Map.of(
                "type", "shipping",
                "selected_destination_id", "dest-1",
                "destinations", List.of(destination))));
        when(checkoutQuotePort.quote(any())).thenReturn(new CheckoutQuotePort.Quote(
                "VND", 100L, 30L, 60L, 70L,
                List.of(new CheckoutQuotePort.LinePrice("sku-1", 100L, 100L)),
                List.of(
                        new CheckoutQuotePort.AppliedDiscount("PLAT10", 10L, false),
                        new CheckoutQuotePort.AppliedDiscount("SHOP20", 20L, false),
                        new CheckoutQuotePort.AppliedDiscount("SHIP30", 30L, true))));

        UcpCheckoutRequest request = new UcpCheckoutRequest(
                null,
                List.of(new com.aionn.ucp.adapter.rest.dto.cart.request.UcpLineItemRequest(
                        "li_1",
                        new com.aionn.ucp.adapter.rest.dto.cart.request.UcpItemRequest("sku-1"),
                        1)),
                READY_BUYER,
                null,
                null,
                fulfillment,
                Map.of("codes", List.of("PLAT10", "SHOP20", "SHIP30")));

        UcpCheckoutResponse created = service.createCheckout(request, "user-1");

        assertThat(created.discounts()).isNotNull();
        Object appliedValue = created.discounts().get("applied");
        assertThat(appliedValue).isInstanceOf(List.class);
        assertThat((List<?>) appliedValue).hasSize(3);
        assertThat(appliedValue.toString())
                .contains("PLAT10").contains("SHOP20").contains("SHIP30").contains("Free shipping");
        assertThat(created.totals().stream().map(t -> t.type() + "=" + t.amount()).toList())
                .containsExactly("subtotal=100", "discount=-60", "fulfillment=30", "total=70");
        verify(checkoutQuotePort, org.mockito.Mockito.atLeastOnce()).quote(
                argThat(q -> q instanceof CheckoutQuotePort.QuoteRequest qr
                        && qr.voucherCodes() != null
                        && qr.voucherCodes().containsAll(List.of("PLAT10", "SHOP20", "SHIP30"))
                        && qr.voucherCode() == null
                        && qr.orderId() == null));

        when(orderPlacementPort.placeHeadless(any())).thenReturn(
                new OrderPlacementPort.PlacedOrder("ord-multi", 100L, "VND", "PENDING", Map.of()));
        Map<String, Object> instrument = Map.of(
                "id", "instr_cod",
                "handler_id", "cod",
                "type", "cash",
                "selected", true);
        UcpCheckoutRequest complete = new UcpCheckoutRequest(
                null, null, null, null,
                Map.of("instruments", List.of(instrument)), null, null);

        UcpCheckoutResponse completed = service.completeCheckout(created.id(), complete, "user-1");

        assertThat(completed.status()).isEqualTo("completed");
        verify(orderPlacementPort).placeHeadless(argThat(cmd -> cmd instanceof OrderPlacementPort.PlaceCommand pc
                && pc.voucherCode() == null
                && pc.voucherCodes() != null
                && pc.voucherCodes().containsAll(List.of("PLAT10", "SHOP20", "SHIP30"))));
        verify(checkoutQuotePort, org.mockito.Mockito.atLeastOnce()).quote(
                argThat(q -> q instanceof CheckoutQuotePort.QuoteRequest qr
                        && "ord-multi".equals(qr.orderId())
                        && qr.voucherCodes() != null
                        && qr.voucherCodes().containsAll(List.of("PLAT10", "SHOP20", "SHIP30"))));
    }

    @Test
    void dropsVoucherCodesThatPreviewDidNotApply() {
        Map<String, Object> destination = Map.of(
                "id", "dest-1",
                "type", "shipping_address",
                "first_name", "Jane",
                "last_name", "Doe",
                "phone_number", "+84900000000",
                "street_address", "123 Main St",
                "address_locality", "Hanoi",
                "address_region", "HN",
                "address_country", "VN");
        Map<String, Object> fulfillment = Map.of("methods", List.of(Map.of(
                "type", "shipping",
                "selected_destination_id", "dest-1",
                "destinations", List.of(destination))));
        when(checkoutQuotePort.quote(any())).thenReturn(new CheckoutQuotePort.Quote(
                "VND", 365000L, 64900L, 0L, 429900L,
                List.of(new CheckoutQuotePort.LinePrice("sku-1", 365000L, 365000L)),
                List.of()));
        UcpCheckoutRequest request = new UcpCheckoutRequest(
                null,
                List.of(new com.aionn.ucp.adapter.rest.dto.cart.request.UcpLineItemRequest(
                        "li_1",
                        new com.aionn.ucp.adapter.rest.dto.cart.request.UcpItemRequest("sku-1"),
                        1)),
                null,
                null,
                null,
                fulfillment,
                Map.of("codes", List.of("MEGA100", "SHOP25-036")));

        UcpCheckoutResponse response = service.createCheckout(request, "user-1");

        assertThat(response.discounts()).isNull();
        assertThat(sessionPort.findById(response.id()).orElseThrow().voucherCodes()).isEmpty();
        verify(checkoutQuotePort, org.mockito.Mockito.atLeastOnce()).quote(
                argThat(q -> q instanceof CheckoutQuotePort.QuoteRequest qr
                        && "user-1".equals(qr.userId())));
    }

    @Test
    void itemOnlyCheckoutUpdateDoesNotSilentlyDropStoredVoucherCode() {
        Map<String, Object> destination = Map.of(
                "id", "dest-1",
                "type", "shipping_address",
                "first_name", "Jane",
                "last_name", "Doe",
                "phone_number", "+84900000000",
                "street_address", "123 Main St",
                "address_locality", "Hanoi",
                "address_region", "HN",
                "address_country", "VN");
        Map<String, Object> fulfillment = Map.of("methods", List.of(Map.of(
                "type", "shipping",
                "selected_destination_id", "dest-1",
                "destinations", List.of(destination))));
        when(checkoutQuotePort.quote(any()))
                .thenReturn(new CheckoutQuotePort.Quote(
                        "VND", 365000L, 0L, 50000L, 315000L,
                        List.of(new CheckoutQuotePort.LinePrice("sku-1", 365000L, 365000L)),
                        List.of(new CheckoutQuotePort.AppliedDiscount("SHOP25-036", 50000L, false))))
                .thenReturn(new CheckoutQuotePort.Quote(
                        "VND", 365000L, 0L, 0L, 365000L,
                        List.of(new CheckoutQuotePort.LinePrice("sku-1", 365000L, 365000L)),
                        List.of()));
        UcpCheckoutRequest create = new UcpCheckoutRequest(
                null,
                List.of(new com.aionn.ucp.adapter.rest.dto.cart.request.UcpLineItemRequest(
                        "li_1",
                        new com.aionn.ucp.adapter.rest.dto.cart.request.UcpItemRequest("sku-1"),
                        1)),
                null, null, null, fulfillment,
                Map.of("codes", List.of("SHOP25-036")));
        UcpCheckoutResponse created = service.createCheckout(create, "user-1");
        assertThat(sessionPort.findById(created.id()).orElseThrow().voucherCodes())
                .containsExactly("SHOP25-036");

        UcpCheckoutRequest updateItemsOnly = new UcpCheckoutRequest(
                null,
                List.of(new com.aionn.ucp.adapter.rest.dto.cart.request.UcpLineItemRequest(
                        "li_1",
                        new com.aionn.ucp.adapter.rest.dto.cart.request.UcpItemRequest("sku-1"),
                        1)),
                null, null, null, fulfillment, null);
        service.updateCheckout(created.id(), updateItemsOnly, "user-1");

        assertThat(sessionPort.findById(created.id()).orElseThrow().voucherCodes())
                .containsExactly("SHOP25-036");
    }

    @Test
    void stripeRequiresActionReturnsThreeDsChallengeAndSyncCompletesCheckout() {
        UcpCheckoutRequest request = requestWithPayment(savedCardPayment(SAVED_METHOD_ID));
        UcpCheckoutResponse created = service.createCheckout(request, "user-1");
        when(orderPlacementPort.placeHeadless(any())).thenReturn(
                new OrderPlacementPort.PlacedOrder("ord-3ds", 100L, "VND", "PENDING", Map.of()));
        String challengeUrl = "https://stripe.test/3ds/pay-3ds";
        when(paymentInitiationPort.initiateSavedCardPayment(eq("ord-3ds"), eq("user-1"),
                eq(SAVED_METHOD_ID), any(String.class), eq(created.id())))
                .thenReturn(new PaymentInitiationPort.Result(
                        "pay-3ds", "INITIATED", false, challengeUrl, "secret-3ds", null, null));

        UcpCheckoutResponse pending = service.completeCheckout(created.id(), request, "user-1");

        assertThat(pending.status()).isEqualTo("complete_in_progress");
        assertThat(pending.order()).isNull();
        assertThat(pending.continueUrl()).isEqualTo(challengeUrl);
        assertThat(pending.actions()).containsKey("dev.ucp.common.payment.three_ds_challenge");
        Map<String, Object> config = pending.actions().get("dev.ucp.common.payment.three_ds_challenge")
                .get(0).get("config") instanceof Map<?, ?> m
                        ? UcpPaymentSanitizer.stringKeyed(m)
                        : Map.of();
        assertThat(config.get("payment_instrument_id")).isEqualTo("instr_1");
        assertThat(config.get("url")).isEqualTo(challengeUrl);
        assertThat(mapper.valueToTree(pending).toString()).doesNotContain(SAVED_METHOD_ID)
                .doesNotContain("secret-3ds");
        assertThat(pending.ucp().capabilities()).containsKey("dev.ucp.common.payment.authentication");

        when(paymentInitiationPort.syncPayment("pay-3ds", "user-1")).thenReturn(
                new PaymentInitiationPort.Result("pay-3ds", "PAID", true, null, null, null, null));

        UcpCheckoutResponse completed = service.getCheckout(created.id(), "user-1");

        assertThat(completed.status()).isEqualTo("completed");
        assertThat(completed.order().id()).isEqualTo("ord-3ds");
        assertThat(completed.actions()).isNull();
        assertThat(completed.continueUrl()).isNull();
        assertThat(mapper.valueToTree(completed).toString()).doesNotContain(SAVED_METHOD_ID);
    }

    @Test
    void stripeThreeDsSyncFailureCancelsCheckout() {
        UcpCheckoutRequest request = requestWithPayment(savedCardPayment(SAVED_METHOD_ID));
        UcpCheckoutResponse created = service.createCheckout(request, "user-1");
        when(orderPlacementPort.placeHeadless(any())).thenReturn(
                new OrderPlacementPort.PlacedOrder("ord-3ds2", 100L, "VND", "PENDING", Map.of()));
        when(paymentInitiationPort.initiateSavedCardPayment(eq("ord-3ds2"), eq("user-1"),
                eq(SAVED_METHOD_ID), any(String.class), eq(created.id())))
                .thenReturn(new PaymentInitiationPort.Result(
                        "pay-3ds2", "INITIATED", false, "https://stripe.test/3ds/pay-3ds2", "secret", null, null));
        UcpCheckoutResponse pending = service.completeCheckout(created.id(), request, "user-1");
        assertThat(pending.status()).isEqualTo("complete_in_progress");

        when(paymentInitiationPort.syncPayment("pay-3ds2", "user-1")).thenReturn(
                new PaymentInitiationPort.Result(
                        "pay-3ds2", "FAILED", false, null, null, "STRIPE_AUTHENTICATION_FAILED", "3DS failed"));
        UcpCheckoutResponse canceled = service.getCheckout(created.id(), "user-1");

        assertThat(canceled.status()).isEqualTo("canceled");
        assertThat(canceled.order()).isNull();
    }

    @Test
    void handlerSchemaAndSpecResourcesAreServedFromClasspath() throws Exception {
        try (InputStream schema = getClass().getResourceAsStream("/static/ucp/schemas/stripe-tokenizer.json");
                InputStream spec = getClass().getResourceAsStream("/static/ucp/schemas/stripe-tokenizer.md")) {
            assertThat(schema).isNotNull();
            assertThat(spec).isNotNull();
            assertThat(new String(spec.readAllBytes(), StandardCharsets.UTF_8))
                    .contains(UcpPaymentHandlers.STRIPE_HANDLER_KEY)
                    .doesNotContain("pm_card_visa");
            var schemaTree = mapper.readTree(schema);
            assertThat(schemaTree.at("/$id").asText())
                    .isEqualTo(UcpPaymentHandlers.STRIPE_SCHEMA_URL);
            assertThat(schemaTree.at("/properties/config/properties/credential_type/const").asText())
                    .isEqualTo(UcpPaymentHandlers.SAVED_CARD_CREDENTIAL_TYPE);
        }
    }
}
