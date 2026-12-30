package com.aionn.ucp.application.checkout;

import com.aionn.ucp.adapter.rest.dto.UcpMessage;
import com.aionn.ucp.application.port.out.commerce.CatalogQueryPort;
import com.aionn.ucp.application.port.out.commerce.PricingQueryPort;
import com.aionn.ucp.application.port.out.commerce.CartOperationsPort;
import com.aionn.ucp.application.UcpDiscountCodes;
import com.aionn.ucp.application.UcpPaymentHandlers;
import com.aionn.ucp.application.port.out.commerce.CheckoutQuotePort;
import com.aionn.ucp.application.port.out.commerce.OrderPlacementPort;
import com.aionn.ucp.application.port.out.commerce.AddressLookupPort;
import com.aionn.ucp.application.port.out.commerce.PaymentInitiationPort;
import com.aionn.ucp.application.port.out.commerce.SavedPaymentMethodQueryPort;

import java.util.stream.Collectors;

import com.aionn.ucp.infrastructure.support.IdGenerator;
import com.aionn.ucp.adapter.rest.dto.cart.response.UcpItemResponse;
import com.aionn.ucp.adapter.rest.dto.cart.request.UcpLineItemRequest;
import com.aionn.ucp.adapter.rest.dto.cart.response.UcpLineItemResponse;
import com.aionn.ucp.adapter.rest.dto.cart.UcpResponseMetadata;
import com.aionn.ucp.adapter.rest.dto.cart.response.UcpTotalResponse;
import com.aionn.ucp.adapter.rest.dto.checkout.request.UcpCheckoutRequest;
import com.aionn.ucp.adapter.rest.dto.checkout.response.UcpCheckoutResponse;
import com.aionn.ucp.adapter.rest.dto.checkout.response.UcpLinkResponse;
import com.aionn.ucp.adapter.rest.dto.checkout.response.UcpOrderConfirmationResponse;
import com.aionn.ucp.application.UcpProtocolConstants;
import com.aionn.ucp.application.policy.UcpProtocolPolicy;
import com.aionn.ucp.application.port.out.UcpCheckoutSessionPort;
import com.aionn.ucp.application.port.out.UcpSchemaValidationPort;
import com.aionn.ucp.domain.exception.UcpProtocolException;
import com.aionn.ucp.domain.model.UcpCheckoutSession;
import com.aionn.ucp.domain.util.UcpCurrencyUtil;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

@Service
public class UcpCheckoutApplicationService {

    private static final String SEVERITY_ERROR = "error";
    private static final String CODE_CHECKOUT_NOT_FOUND = "checkout_not_found";
    private static final String MSG_CHECKOUT_NOT_FOUND = "Checkout session not found: ";
    private static final String PATH_CART_ID = "$.cart_id";
    private static final String PATH_LINE_ITEMS = "$.line_items";
    private static final String PATH_ID = "$.id";
    private static final String PATH_STATUS = "$.status";
    private static final String PATH_PAYMENT = "$.payment";
    private static final String THREE_DS_ACTION = "dev.ucp.common.payment.three_ds_challenge";
    private static final String CHECKOUT_CREATE_SCHEMA = "https://ucp.dev/schemas/requests/checkout-create.json";
    private static final String CHECKOUT_UPDATE_SCHEMA = "https://ucp.dev/schemas/requests/checkout-update.json";
    private static final String CHECKOUT_COMPLETE_SCHEMA = "https://ucp.dev/schemas/requests/checkout-complete.json";
    private static final String PAYMENT_AUTH_SCHEMA_URI = UcpProtocolConstants.SCHEMA_PREFIX
            + "common/payment_authentication.json#/$defs/dev.ucp.shopping.checkout";
    private static final String INTERNAL_PAYMENT_ID = "_ucp_payment_id";
    private static final String INTERNAL_ACTION_URL = "_ucp_action_url";
    private static final String INTERNAL_ACTION_ID = "_ucp_action_id";
    private static final String INTERNAL_INSTRUMENT_ID = "_ucp_instrument_id";
    private static final String INTERNAL_ACTION_KIND = "_ucp_action_kind";
    private static final String INTERNAL_PAYMENT_CAPTURED = "_ucp_payment_captured";
    private static final Duration DEFAULT_COMPLETING_TIMEOUT = Duration.ofMinutes(2);
    private static final String ACTION_KIND_THREE_DS = "three_ds";
    private static final String ACTION_KIND_REDIRECT = "redirect";
    private static final String STATUS_INCOMPLETE = "incomplete";
    private static final String STATUS_REQUIRES_ESCALATION = "requires_escalation";
    private static final String STATUS_READY_FOR_COMPLETE = "ready_for_complete";
    private static final String STATUS_COMPLETE_IN_PROGRESS = "complete_in_progress";
    private static final String STATUS_COMPLETED = "completed";
    private static final String STATUS_CANCELED = "canceled";

    private final UcpCheckoutSessionPort sessionPort;
    private final CartOperationsPort cartPort;
    private final PricingQueryPort pricingPort;
    private final CatalogQueryPort catalogQueryPort;
    private final OrderPlacementPort orderPlacementPort;
    private final UcpSchemaValidationPort schemaValidator;
    private final UcpProtocolPolicy protocolPolicy;
    private final Clock clock;
    private final AddressLookupPort addressLookupPort;
    private final CheckoutQuotePort checkoutQuotePort;
    private final PaymentInitiationPort paymentInitiationPort;
    private final SavedPaymentMethodQueryPort savedPaymentMethodQueryPort;
    @org.springframework.beans.factory.annotation.Value("${aionn.ucp.payment-handler-environment:test}")
    private String paymentHandlerEnvironment = "test";
    /** Conformance-only UCP sample mock payment handler (aionn.ucp.policy.mock-payment-handler). */
    @org.springframework.beans.factory.annotation.Value("${aionn.ucp.policy.mock-payment-handler:false}")
    private boolean mockPaymentHandlerEnabled = false;
    /** Most units one line item may request; larger quantities are clamped with a quantity_adjusted warning. */
    @org.springframework.beans.factory.annotation.Value("${aionn.ucp.policy.max-line-item-quantity:999}")
    private int maxLineItemQuantity = 999;
    /** A 'completing' reservation older than this is abandoned (failed process) and can be resumed on retry. */
    @org.springframework.beans.factory.annotation.Value("${aionn.ucp.checkout.completing-timeout:PT2M}")
    private Duration completingTimeout = DEFAULT_COMPLETING_TIMEOUT;

    private com.aionn.ucp.application.port.out.UcpOrderCreatedNotifierPort orderCreatedNotifier;

    /** Announces placed orders to the completing platform (order event webhooks); optional. */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setOrderCreatedNotifier(
            com.aionn.ucp.application.port.out.UcpOrderCreatedNotifierPort orderCreatedNotifier) {
        this.orderCreatedNotifier = orderCreatedNotifier;
    }

    private void announceOrderCreated(UcpCheckoutSession completed) {
        if (orderCreatedNotifier != null && completed != null && completed.isCompleted()) {
            orderCreatedNotifier.orderCreated(completed);
        }
    }

    private void bindWebhookTarget(UcpCheckoutSession session) {
        if (orderCreatedNotifier != null && session != null) {
            orderCreatedNotifier.bindWebhookTarget(session);
        }
    }
    private final ObjectMapper objectMapper = new ObjectMapper();
    private static final int STRIPE_COUNT = 256;
    private static final int MAX_LINE_ITEMS = 100;
    private final Object[] sessionStripes = new Object[STRIPE_COUNT];
    private final Object[] cartStripes = new Object[STRIPE_COUNT];

    public UcpCheckoutApplicationService(
            UcpCheckoutSessionPort sessionPort,
            CartOperationsPort cartPort,
            PricingQueryPort pricingPort,
            CatalogQueryPort catalogQueryPort,
            OrderPlacementPort orderPlacementPort,
            UcpSchemaValidationPort schemaValidator,
            UcpProtocolPolicy protocolPolicy,
            Clock clock) {
        this(sessionPort, cartPort, pricingPort, catalogQueryPort, orderPlacementPort, schemaValidator,
                protocolPolicy, clock, null, null, null);
    }

    public UcpCheckoutApplicationService(
            UcpCheckoutSessionPort sessionPort,
            CartOperationsPort cartPort,
            PricingQueryPort pricingPort,
            CatalogQueryPort catalogQueryPort,
            OrderPlacementPort orderPlacementPort,
            UcpSchemaValidationPort schemaValidator,
            UcpProtocolPolicy protocolPolicy,
            Clock clock,
            AddressLookupPort addressLookupPort) {
        this(sessionPort, cartPort, pricingPort, catalogQueryPort, orderPlacementPort, schemaValidator,
                protocolPolicy, clock, addressLookupPort, null, null);
    }

    public UcpCheckoutApplicationService(
            UcpCheckoutSessionPort sessionPort,
            CartOperationsPort cartPort,
            PricingQueryPort pricingPort,
            CatalogQueryPort catalogQueryPort,
            OrderPlacementPort orderPlacementPort,
            UcpSchemaValidationPort schemaValidator,
            UcpProtocolPolicy protocolPolicy,
            Clock clock,
            AddressLookupPort addressLookupPort,
            CheckoutQuotePort checkoutQuotePort) {
        this(sessionPort, cartPort, pricingPort, catalogQueryPort, orderPlacementPort, schemaValidator,
                protocolPolicy, clock, addressLookupPort, checkoutQuotePort, null);
    }

    public UcpCheckoutApplicationService(
            UcpCheckoutSessionPort sessionPort,
            CartOperationsPort cartPort,
            PricingQueryPort pricingPort,
            CatalogQueryPort catalogQueryPort,
            OrderPlacementPort orderPlacementPort,
            UcpSchemaValidationPort schemaValidator,
            UcpProtocolPolicy protocolPolicy,
            Clock clock,
            AddressLookupPort addressLookupPort,
            CheckoutQuotePort checkoutQuotePort,
            PaymentInitiationPort paymentInitiationPort) {
        this(sessionPort, cartPort, pricingPort, catalogQueryPort, orderPlacementPort, schemaValidator,
                protocolPolicy, clock, addressLookupPort, checkoutQuotePort, paymentInitiationPort, null);
    }

    @Autowired
    public UcpCheckoutApplicationService(
            UcpCheckoutSessionPort sessionPort,
            CartOperationsPort cartPort,
            PricingQueryPort pricingPort,
            CatalogQueryPort catalogQueryPort,
            OrderPlacementPort orderPlacementPort,
            UcpSchemaValidationPort schemaValidator,
            UcpProtocolPolicy protocolPolicy,
            Clock clock,
            @Autowired(required = false) AddressLookupPort addressLookupPort,
            @Autowired(required = false) CheckoutQuotePort checkoutQuotePort,
            @Autowired(required = false) PaymentInitiationPort paymentInitiationPort,
            @Autowired(required = false) SavedPaymentMethodQueryPort savedPaymentMethodQueryPort) {
        this.sessionPort = sessionPort;
        this.cartPort = cartPort;
        this.pricingPort = pricingPort;
        this.catalogQueryPort = catalogQueryPort;
        this.orderPlacementPort = orderPlacementPort;
        this.schemaValidator = schemaValidator;
        this.protocolPolicy = protocolPolicy;
        this.clock = clock;
        this.addressLookupPort = addressLookupPort;
        this.checkoutQuotePort = checkoutQuotePort;
        this.paymentInitiationPort = paymentInitiationPort;
        this.savedPaymentMethodQueryPort = savedPaymentMethodQueryPort;
        for (int i = 0; i < STRIPE_COUNT; i++) {
            sessionStripes[i] = new Object();
            cartStripes[i] = new Object();
        }
    }

    private Object getSessionLock(String checkoutId) {
        int hash = checkoutId != null ? checkoutId.hashCode() : 0;
        return sessionStripes[(hash & 0x7FFFFFFF) % STRIPE_COUNT];
    }

    private Object getCartLock(String cartId) {
        int hash = cartId != null ? cartId.hashCode() : 0;
        return cartStripes[(hash & 0x7FFFFFFF) % STRIPE_COUNT];
    }

    public UcpCheckoutResponse createCheckout(UcpCheckoutRequest request, String authenticatedUserId) {
        if (request == null) {
            throw new UcpProtocolException(400, "invalid_request", "Checkout request must not be null",
                    SEVERITY_ERROR, PATH_LINE_ITEMS);
        }
        validateRequestSchema(CHECKOUT_CREATE_SCHEMA, request);

        Instant now = clock.instant();
        String userId = resolveUserId(authenticatedUserId);

        if (request.cartId() != null && !request.cartId().isBlank()) {
            return createOrReuseFromCart(request, userId, authenticatedUserId, now);
        }

        return createFromDirectItems(request, userId, now);
    }

    private String resolveUserId(String authenticatedUserId) {
        return (authenticatedUserId != null && !authenticatedUserId.isBlank())
                ? authenticatedUserId
                : "ucp:guest:" + IdGenerator.ulid();
    }

    private UcpCheckoutResponse createOrReuseFromCart(UcpCheckoutRequest request, String userId,
            String authenticatedUserId, Instant now) {
        String cartId = request.cartId();
        CartOperationsPort.CartSnapshot cart = cartPort.findCartById(cartId)
                .orElseThrow(() -> new UcpProtocolException(404, "cart_not_found",
                        "Cart not found: " + cartId, SEVERITY_ERROR, PATH_CART_ID));
        verifyOwnership(cart.userId(), authenticatedUserId, PATH_CART_ID);

        if (cart.items() == null || cart.items().isEmpty()) {
            throw new UcpProtocolException(400, "cart_empty", "Cannot convert empty cart to checkout",
                    SEVERITY_ERROR, PATH_CART_ID);
        }

        // Cart quantities obey the same per-item limit as direct line items.
        List<UcpMessage> adjustments = new ArrayList<>();
        Map<String, Integer> items = clampQuantities(cart.items(), adjustments);

        synchronized (getCartLock(cartId)) {
            // Reuse an incomplete session for the same cart to avoid conflicting sessions.
            Optional<UcpCheckoutSession> existingSession = sessionPort.findIncompleteByCartId(cartId);
            if (existingSession.isPresent() && !existingSession.get().isExpired(now)) {
                UcpCheckoutSession session = existingSession.get();
                verifyOwnership(session.userId(), authenticatedUserId, PATH_CART_ID);
                ValidatedPricing validated = validateItemsAndDeterminePricing(items);
                List<String> voucherCodes = resolveDiscountCodes(request, cart.voucherCodes());
                UcpCheckoutSession updated = session.withUpdatedItems(items, request.buyer(), request.context(),
                        validated.currency(), now, validated.priceSnapshot(),
                        UcpPaymentSanitizer.sanitize(request.payment()), request.fulfillment(),
                        voucherCodes);
                updated = filterUnappliedVoucherCodes(updated);
                boolean saved = sessionPort.updateIfMatches(updated, session.version(), session.status());
                if (!saved) {
                    throw new UcpProtocolException(409, "conflict",
                            "Checkout session was modified concurrently", SEVERITY_ERROR, PATH_CART_ID);
                }
                bindWebhookTarget(updated);
                UcpCheckoutResponse response = buildCheckoutResponse(updated, adjustments);
                validateResponseSchema(response);
                return response;
            }

            ValidatedPricing validated = validateItemsAndDeterminePricing(items);
            String checkoutId = "chk_" + IdGenerator.ulid();
            Instant expiresAt = now.plus(protocolPolicy.checkoutTtl());
            List<String> voucherCodes = resolveDiscountCodes(request, cart.voucherCodes());

            UcpCheckoutSession session = filterUnappliedVoucherCodes(new UcpCheckoutSession(
                    checkoutId,
                    userId,
                    cartId,
                    "incomplete",
                    validated.currency(),
                    items,
                    request.buyer(),
                    request.context(),
                    null,
                    now,
                    now,
                    expiresAt,
                    validated.priceSnapshot(),
                    UcpPaymentSanitizer.sanitize(request.payment()),
                    request.fulfillment(),
                    voucherCodes,
                    1L));

            sessionPort.save(session);
            bindWebhookTarget(session);
            UcpCheckoutResponse response = buildCheckoutResponse(session, adjustments);
            validateResponseSchema(response);
            return response;
        }
    }

    private UcpCheckoutResponse createFromDirectItems(UcpCheckoutRequest request, String userId, Instant now) {
        if (request.lineItems() == null || request.lineItems().isEmpty()) {
            throw new UcpProtocolException(400, "invalid_request",
                    "Checkout must contain line_items or a valid cart_id", SEVERITY_ERROR, PATH_LINE_ITEMS);
        }

        List<UcpMessage> adjustments = new ArrayList<>();
        Map<String, Integer> items = clampQuantities(extractSkuQuantities(request.lineItems()), adjustments);
        ValidatedPricing validated = validateItemsAndDeterminePricing(items);
        String checkoutId = "chk_" + IdGenerator.ulid();
        Instant expiresAt = now.plus(protocolPolicy.checkoutTtl());

        UcpCheckoutSession session = filterUnappliedVoucherCodes(new UcpCheckoutSession(
                checkoutId,
                userId,
                null,
                "incomplete",
                validated.currency(),
                items,
                request.buyer(),
                request.context(),
                null,
                now,
                now,
                expiresAt,
                validated.priceSnapshot(),
                UcpPaymentSanitizer.sanitize(request.payment()),
                request.fulfillment(),
                UcpDiscountCodes.from(request.discounts()).orElse(List.of()),
                1L));

        sessionPort.save(session);
        bindWebhookTarget(session);
        UcpCheckoutResponse response = buildCheckoutResponse(session, adjustments);
        validateResponseSchema(response);
        return response;
    }

    public UcpCheckoutResponse getCheckout(String checkoutId, String authenticatedUserId) {
        UcpCheckoutSession session = sessionPort.findById(checkoutId)
                .orElseThrow(() -> new UcpProtocolException(404, CODE_CHECKOUT_NOT_FOUND,
                        MSG_CHECKOUT_NOT_FOUND + checkoutId, SEVERITY_ERROR, PATH_ID));
        verifyOwnership(session.userId(), authenticatedUserId, PATH_ID);
        if (session.isCompleteInProgress()) {
            session = refreshPendingPayment(session, clock.instant());
        }

        UcpCheckoutResponse response = buildCheckoutResponse(session);
        validateResponseSchema(response);
        return response;
    }

    public UcpCheckoutResponse updateCheckout(String checkoutId, UcpCheckoutRequest request,
            String authenticatedUserId) {
        synchronized (getSessionLock(checkoutId)) {
            Instant now = clock.instant();
            UcpCheckoutSession existing = sessionPort.findById(checkoutId)
                    .orElseThrow(() -> new UcpProtocolException(404, CODE_CHECKOUT_NOT_FOUND,
                            MSG_CHECKOUT_NOT_FOUND + checkoutId, SEVERITY_ERROR, PATH_ID));
            verifyOwnership(existing.userId(), authenticatedUserId, PATH_ID);

            if (existing.isCompleted() || existing.isCanceled() || existing.isCompleting()
                    || existing.isCompleteInProgress() || existing.isExpired(now)) {
                throw new UcpProtocolException(400, "invalid_state",
                        "Cannot update checkout session in status: " + existing.status(), SEVERITY_ERROR, PATH_STATUS);
            }

            if (request == null) {
                throw new UcpProtocolException(400, "invalid_request", "Checkout must contain at least one line item",
                        SEVERITY_ERROR, PATH_LINE_ITEMS);
            }
            validateRequestSchema(CHECKOUT_UPDATE_SCHEMA, request);
            if (request.lineItems() == null || request.lineItems().isEmpty()) {
                throw new UcpProtocolException(400, "invalid_request", "Checkout must contain at least one line item",
                        SEVERITY_ERROR, PATH_LINE_ITEMS);
            }

            List<UcpMessage> adjustments = new ArrayList<>();
            Map<String, Integer> items = clampQuantities(extractSkuQuantities(request.lineItems()), adjustments);
            ValidatedPricing validated = validateItemsAndDeterminePricing(items);

            UcpCheckoutSession updated = existing.withUpdatedItems(
                    items,
                    request.buyer() != null ? request.buyer() : existing.buyer(),
                    request.context() != null ? request.context() : existing.context(),
                    validated.currency(),
                    now,
                    validated.priceSnapshot(),
                    request.payment() != null
                            ? UcpPaymentSanitizer.sanitize(request.payment())
                            : existing.payment(),
                    request.fulfillment() != null ? request.fulfillment() : existing.fulfillment(),
                    UcpDiscountCodes.from(request.discounts()).orElse(existing.voucherCodes()));
            if (request.discounts() != null) {
                updated = filterUnappliedVoucherCodes(updated);
            }

            boolean saved = sessionPort.updateIfMatches(updated, existing.version(), existing.status());
            if (!saved) {
                throw new UcpProtocolException(409, "conflict",
                        "Checkout session was modified concurrently", SEVERITY_ERROR, PATH_STATUS);
            }

            UcpCheckoutResponse response = buildCheckoutResponse(updated, adjustments);
            validateResponseSchema(response);
            return response;
        }
    }

    public UcpCheckoutResponse completeCheckout(String checkoutId, String authenticatedUserId) {
        return completeCheckout(checkoutId, null, authenticatedUserId);
    }

    public UcpCheckoutResponse completeCheckout(String checkoutId, UcpCheckoutRequest request,
            String authenticatedUserId) {
        synchronized (getSessionLock(checkoutId)) {
            Instant now = clock.instant();
            UcpCheckoutSession existing = sessionPort.findById(checkoutId)
                    .orElseThrow(() -> new UcpProtocolException(404, CODE_CHECKOUT_NOT_FOUND,
                            MSG_CHECKOUT_NOT_FOUND + checkoutId, SEVERITY_ERROR, PATH_ID));
            verifyOwnership(existing.userId(), authenticatedUserId, PATH_ID);

            if (existing.isCompleted()) {
                UcpCheckoutResponse response = buildCheckoutResponse(existing);
                validateResponseSchema(response);
                return response;
            }

            boolean resumingAbandonedCompletion = existing.isCompleting()
                    && isAbandonedCompleting(existing, now);
            if (existing.isCompleteInProgress() || (existing.isCompleting() && !resumingAbandonedCompletion)) {
                // 'completing' is an internal durable reservation; never expose it or start
                // another completion while the accepted request is still in flight.
                return completionInProgressResponse(existing, now);
            }

            if (existing.isCanceled() || existing.isExpired(now)) {
                throw new UcpProtocolException(400, "invalid_state",
                        "Cannot complete checkout session in status: " + existing.status(), SEVERITY_ERROR,
                        PATH_STATUS);
            }
            if (request == null) {
                throw new UcpProtocolException(400, "payment_required",
                        "Complete Checkout requires a payment instrument", SEVERITY_ERROR, PATH_PAYMENT);
            }
            validateRequestSchema(CHECKOUT_COMPLETE_SCHEMA, request);

            // Persist supplied fields before reserving the completing transition so the order matches.
            UcpCheckoutSession effective = mergeCompleteRequest(existing, request, now);

            Map<String, Object> executionPayment = request.payment();
            Map<String, Object> selectedInstrument = UcpPaymentSanitizer.selectInstrument(executionPayment);
            String selectedHandlerId = selectedInstrument == null ? null : str(selectedInstrument.get("handler_id"));
            boolean stripeFlow = UcpPaymentHandlers.isStripeHandler(selectedHandlerId);
            boolean vnpayFlow = UcpPaymentHandlers.isVnpayHandler(selectedHandlerId);
            boolean codFlow = UcpPaymentHandlers.isCodHandler(selectedHandlerId);
            boolean mockFlow = mockPaymentHandlerEnabled && UcpPaymentHandlers.isMockHandler(selectedHandlerId);
            if (selectedInstrument == null || selectedHandlerId == null
                    || (!stripeFlow && !codFlow && !vnpayFlow && !mockFlow)) {
                throw new UcpProtocolException(400, selectedInstrument == null ? "payment_required" : "invalid_request",
                        selectedInstrument == null
                                ? "Complete Checkout requires a selected payment instrument"
                                : "Unsupported payment handler: " + selectedHandlerId,
                        SEVERITY_ERROR, PATH_PAYMENT);
            }
            if (mockFlow) {
                // The mock handler declines every token except success_token, before any order exists.
                verifyMockPaymentToken(selectedInstrument);
            }
            String savedPaymentMethodId = stripeFlow ? extractSavedPaymentMethodId(selectedInstrument) : null;
            if (stripeFlow && paymentInitiationPort == null) {
                throw new UcpProtocolException(503, "payment_unavailable",
                        "Saved card payment is not configured", SEVERITY_ERROR, PATH_PAYMENT);
            }
            if (stripeFlow) {
                validateSavedPaymentMethod(savedPaymentMethodId, effective.userId());
            }
            if (vnpayFlow && paymentInitiationPort == null) {
                throw new UcpProtocolException(503, "payment_unavailable",
                        "VNPay payment is not configured", SEVERITY_ERROR, PATH_PAYMENT);
            }

            ValidatedPricing validated = validateItemsAndDeterminePricing(effective.items());
            // Complete Checkout only accepts a checkout that is publicly ready_for_complete
            // (checkout/index.md, Status Values; Complete Checkout). Required information and
            // blocking messages are evaluated with the same derivation used for responses.
            // A resumed reservation may already have placed the order and reserved its stock, so
            // catalog availability must not block the idempotent placement replay.
            UcpCheckoutResponse readiness = buildCheckoutResponse(effective, List.of(), !resumingAbandonedCompletion);
            if (!STATUS_READY_FOR_COMPLETE.equals(readiness.status())) {
                throw notReadyToComplete(effective, readiness.status());
            }

            // Validate the destination before reserving 'completing' so an invalid address never
            // leaves the session stuck reserved; reuse the resolved address for the order command.
            OrderPlacementPort.PlaceCommand.ShippingAddress shippingAddress;
            try {
                shippingAddress = resolveShippingAddress(effective);
            } catch (RuntimeException ex) {
                if (resumingAbandonedCompletion) {
                    revertCompleting(existing, now);
                }
                throw ex;
            }

            // Reserve (or reclaim, when abandoned) a durable 'completing' lease before placeHeadless.
            UcpCheckoutSession completing = effective.withCompleting(now);
            String expectedReservationStatus = resumingAbandonedCompletion
                    ? existing.status()
                    : effective.status();
            boolean reserved = sessionPort.updateIfMatches(completing, effective.version(),
                    expectedReservationStatus);
            if (!reserved) {
                Optional<UcpCheckoutSession> latest = sessionPort.findById(checkoutId);
                if (latest.isPresent() && latest.get().isCompleted()) {
                    UcpCheckoutResponse response = buildCheckoutResponse(latest.get());
                    validateResponseSchema(response);
                    return response;
                }
                if (latest.isPresent() && (latest.get().isCompleting() || latest.get().isCompleteInProgress())) {
                    return completionInProgressResponse(latest.get(), now);
                }
                throw new UcpProtocolException(409, "conflict",
                        "Checkout session was modified concurrently", SEVERITY_ERROR, PATH_STATUS);
            }

            List<OrderPlacementPort.PlaceCommand.Line> orderLines = completing.items().entrySet().stream()
                    .map(e -> new OrderPlacementPort.PlaceCommand.Line(e.getKey(), e.getValue()))
                    .toList();

            String paymentMethodId = stripeFlow
                    ? UcpPaymentHandlers.STRIPE_HANDLER_ID
                    : vnpayFlow ? UcpPaymentHandlers.VNPAY_HANDLER_ID : UcpPaymentHandlers.COD_HANDLER_ID;

            List<String> voucherCodes = completing.voucherCodes();
            OrderPlacementPort.PlaceCommand command = new OrderPlacementPort.PlaceCommand(
                    completing.userId(),
                    orderLines,
                    voucherCodes.size() == 1 ? voucherCodes.get(0) : null,
                    paymentMethodId,
                    completing.currency(),
                    shippingAddress,
                    checkoutId,
                    voucherCodes);

            OrderPlacementPort.PlacedOrder placedOrder;
            try {
                placedOrder = orderPlacementPort.placeHeadless(command);
            } catch (RuntimeException ex) {
                revertCompleting(completing, now);
                throw ex;
            }
            Map<String, Long> completedPriceSnapshot = placedOrder.linePrices() != null
                    && !placedOrder.linePrices().isEmpty()
                            ? placedOrder.linePrices().entrySet().stream()
                                    .collect(Collectors.toMap(
                                            Map.Entry::getKey,
                                            e -> UcpCurrencyUtil.toMinorUnits(e.getValue(), placedOrder.currency()),
                                            (k1, k2) -> k1,
                                            LinkedHashMap::new))
                            : validated.priceSnapshot();

            if ((stripeFlow || vnpayFlow) && !isPaymentCaptured(completing.payment())) {
                // Stripe 3DS hands off to a hosted challenge URL; VNPay hands off to its hosted payment page.
                PaymentInitiationPort.Result paymentResult;
                try {
                    paymentResult = stripeFlow
                            ? paymentInitiationPort.initiateSavedCardPayment(
                                    placedOrder.orderId(), completing.userId(), savedPaymentMethodId,
                                    paymentReturnUrl(placedOrder.orderId()), checkoutId)
                            : paymentInitiationPort.initiateVnpayPayment(
                                    placedOrder.orderId(), completing.userId(), null, checkoutId);
                } catch (RuntimeException ex) {
                    revertCompleting(completing, placedOrder.orderId(), false, now);
                    throw ex;
                }
                if (paymentResult == null || !paymentResult.captured()) {
                    String paymentStatus = paymentResult == null ? null : paymentResult.status();
                    boolean failed = paymentResult == null
                            || "FAILED".equalsIgnoreCase(paymentStatus)
                            || "CANCELED".equalsIgnoreCase(paymentStatus)
                            || "REFUNDED".equalsIgnoreCase(paymentStatus);
                    if (!failed && paymentResult.redirectUrl() != null
                            && !paymentResult.redirectUrl().isBlank()) {
                        Map<String, Object> paymentWithAction = new LinkedHashMap<>();
                        Map<String, Object> safePayment = UcpPaymentSanitizer.sanitize(completing.payment());
                        if (safePayment != null) {
                            paymentWithAction.putAll(safePayment);
                        }
                        String instrumentId = selectedInstrument == null ? null : str(selectedInstrument.get("id"));
                        paymentWithAction.put(INTERNAL_PAYMENT_ID, paymentResult.paymentId());
                        paymentWithAction.put(INTERNAL_ACTION_URL, paymentResult.redirectUrl());
                        paymentWithAction.put(INTERNAL_ACTION_ID,
                                (vnpayFlow ? "vnpay_" : "three_ds_") + paymentResult.paymentId());
                        paymentWithAction.put(INTERNAL_INSTRUMENT_ID,
                                instrumentId == null || instrumentId.isBlank()
                                        ? (vnpayFlow ? "vnpay_bank" : "stripe_card")
                                        : instrumentId);
                        paymentWithAction.put(INTERNAL_ACTION_KIND,
                                vnpayFlow ? ACTION_KIND_REDIRECT : ACTION_KIND_THREE_DS);
                        UcpCheckoutSession pending = completing.withPaymentAction(
                                placedOrder.orderId(), paymentWithAction, now, completedPriceSnapshot);
                        boolean savedPending = sessionPort.updateIfMatches(
                                pending, completing.version(), completing.status());
                        if (!savedPending) {
                            Optional<UcpCheckoutSession> latest = sessionPort.findById(checkoutId);
                            if (latest.isPresent() && (latest.get().isCompleted()
                                    || latest.get().isCompleteInProgress())) {
                                UcpCheckoutResponse response = buildCheckoutResponse(latest.get());
                                validateResponseSchema(response);
                                return response;
                            }
                            throw new UcpProtocolException(409, "conflict",
                                    "Checkout session was modified concurrently", SEVERITY_ERROR, PATH_STATUS);
                        }
                        UcpCheckoutResponse response = buildCheckoutResponse(pending);
                        validateResponseSchema(response);
                        return response;
                    }
                    // Best-effort cleanup: ask the backend to fail any pending payment so the
                    // placed order can be cancelled; uncancellable redirect payments (VNPay)
                    // are failed by the backend payment timeout sweep (20 minutes on prod).
                    cancelPendingPaymentBestEffort(placedOrder.orderId());
                    UcpCheckoutSession canceled = completing.withCanceledForOrder(
                            placedOrder.orderId(), now, completing.priceSnapshot());
                    boolean canceledSaved = sessionPort.updateIfMatches(
                            canceled, completing.version(), completing.status());
                    if (!canceledSaved) {
                        Optional<UcpCheckoutSession> latest = sessionPort.findById(checkoutId);
                        if (latest.isPresent() && latest.get().isCompleted()) {
                            UcpCheckoutResponse response = buildCheckoutResponse(latest.get());
                            validateResponseSchema(response);
                            return response;
                        }
                    }
                    String reason = paymentResult != null && paymentResult.errorReason() != null
                            && !paymentResult.errorReason().isBlank()
                                    ? paymentResult.errorReason()
                                    : "Payment was not completed";
                    throw new UcpProtocolException(402, "payment_failed", reason, SEVERITY_ERROR, PATH_PAYMENT);
                }
            }

            UcpCheckoutSession completed = completing.withCompleted(placedOrder.orderId(), now, completedPriceSnapshot);
            // Queue the order-created webhook before the completed state is saved: if queueing fails
            // nothing is marked completed and the caller can retry, and once queued the poller owns it.
            try {
                announceOrderCreated(completed);
            } catch (RuntimeException ex) {
                // Keep the placed order and the captured-payment flag so a retry reconciles through
                // the idempotent placement replay without charging again.
                revertCompleting(completing, placedOrder.orderId(), stripeFlow || vnpayFlow, now);
                throw ex;
            }
            boolean saved = sessionPort.updateIfMatches(completed, completing.version(), completing.status());
            if (!saved) {
                // CAS failed: associate the placed order with the latest session and complete it.
                Optional<UcpCheckoutSession> latest = sessionPort.findById(checkoutId);
                if (latest.isPresent() && latest.get().isCompleted()) {
                    UcpCheckoutResponse response = buildCheckoutResponse(latest.get());
                    validateResponseSchema(response);
                    return response;
                }
                UcpCheckoutSession recovered = latest
                        .map(s -> s.withCompleted(placedOrder.orderId(), now, completedPriceSnapshot))
                        .orElse(completed);
                sessionPort.save(recovered);
                UcpCheckoutResponse response = buildCheckoutResponse(recovered);
                validateResponseSchema(response);
                return response;
            }

            UcpCheckoutResponse response = buildCheckoutResponse(completed);
            validateResponseSchema(response);
            return response;
        }
    }

    public UcpCheckoutResponse cancelCheckout(String checkoutId, String authenticatedUserId) {
        synchronized (getSessionLock(checkoutId)) {
            Instant now = clock.instant();
            UcpCheckoutSession existing = sessionPort.findById(checkoutId)
                    .orElseThrow(() -> new UcpProtocolException(404, CODE_CHECKOUT_NOT_FOUND,
                            MSG_CHECKOUT_NOT_FOUND + checkoutId, SEVERITY_ERROR, PATH_ID));
            verifyOwnership(existing.userId(), authenticatedUserId, PATH_ID);

            if (existing.isCompleted() || existing.isCompleting() || existing.isCompleteInProgress()) {
                throw new UcpProtocolException(400, "invalid_state", "Cannot cancel completed checkout session",
                        SEVERITY_ERROR, PATH_STATUS);
            }

            if (existing.isCanceled()) {
                UcpCheckoutResponse response = buildCheckoutResponse(existing);
                validateResponseSchema(response);
                return response;
            }

            Map<String, Long> priceSnapshot = existing.priceSnapshot();
            if (priceSnapshot == null || priceSnapshot.isEmpty()) {
                ValidatedPricing validated = validateItemsAndDeterminePricing(existing.items());
                priceSnapshot = validated.priceSnapshot();
            }

            UcpCheckoutSession canceled = existing.withCanceled(now, priceSnapshot);
            boolean saved = sessionPort.updateIfMatches(canceled, existing.version(), existing.status());
            if (!saved) {
                throw new UcpProtocolException(409, "conflict",
                        "Checkout session was modified concurrently", SEVERITY_ERROR, PATH_STATUS);
            }

            UcpCheckoutResponse response = buildCheckoutResponse(canceled);
            validateResponseSchema(response);
            return response;
        }
    }

    private void verifyOwnership(String resourceUserId, String authenticatedUserId, String path) {
        if (authenticatedUserId != null && !authenticatedUserId.isBlank()) {
            if (!authenticatedUserId.equals(resourceUserId)) {
                throw new UcpProtocolException(403, "access_denied",
                        "You are not authorized to access this checkout session", SEVERITY_ERROR, path);
            }
        } else if (!resourceUserId.startsWith("ucp:guest:")) {
            throw new UcpProtocolException(403, "access_denied",
                    "You are not authorized to access this checkout session", SEVERITY_ERROR, path);
        }
    }





    private UcpCheckoutSession mergeCompleteRequest(UcpCheckoutSession existing, UcpCheckoutRequest request,
            Instant now) {
        if (request == null) {
            return existing;
        }
        boolean hasUpdates = request.payment() != null;
        if (!hasUpdates && !existing.isCompleting()) {
            return existing;
        }
        Map<String, Object> payment = request.payment() != null
                ? preserveCapturedPaymentFlag(existing.payment(), UcpPaymentSanitizer.sanitize(request.payment()))
                : existing.payment();
        // A stale 'completing' reservation is evaluated as an incomplete checkout for readiness;
        // the CAS below still expects the durable 'completing' status to claim the takeover.
        String effectiveStatus = existing.isCompleting() ? "incomplete" : existing.status();
        return new UcpCheckoutSession(
                existing.id(),
                existing.userId(),
                existing.cartId(),
                effectiveStatus,
                existing.currency(),
                existing.items(),
                existing.buyer(),
                existing.context(),
                existing.orderId(),
                existing.createdAt(),
                now,
                existing.expiresAt(),
                existing.priceSnapshot(),
                payment,
                existing.fulfillment(),
                existing.voucherCodes(),
                existing.version());
    }

    private Map<String, Object> preserveCapturedPaymentFlag(Map<String, Object> existingPayment,
            Map<String, Object> sanitizedPayment) {
        if (existingPayment == null || existingPayment.get(INTERNAL_PAYMENT_CAPTURED) == null) {
            return sanitizedPayment;
        }
        Map<String, Object> copy = sanitizedPayment != null
                ? new LinkedHashMap<>(sanitizedPayment)
                : new LinkedHashMap<>();
        copy.put(INTERNAL_PAYMENT_CAPTURED, existingPayment.get(INTERNAL_PAYMENT_CAPTURED));
        return copy;
    }

    private static boolean isPaymentCaptured(Map<String, Object> payment) {
        return internalValue(payment, INTERNAL_PAYMENT_CAPTURED) != null;
    }

    private boolean isAbandonedCompleting(UcpCheckoutSession session, Instant now) {
        Instant reservedAt = session.updatedAt();
        Duration timeout = completingTimeout != null ? completingTimeout : DEFAULT_COMPLETING_TIMEOUT;
        return reservedAt == null || !now.isBefore(reservedAt.plus(timeout));
    }

    private UcpCheckoutResponse completionInProgressResponse(UcpCheckoutSession session, Instant now) {
        UcpCheckoutSession refreshed = session.isCompleteInProgress()
                ? refreshPendingPayment(session, now)
                : session;
        if (refreshed.isCompleted()) {
            UcpCheckoutResponse response = buildCheckoutResponse(refreshed);
            validateResponseSchema(response);
            return response;
        }
        if (refreshed.isCanceled()) {
            throw new UcpProtocolException(402, "payment_failed",
                    "Payment authentication failed", SEVERITY_ERROR, PATH_PAYMENT);
        }
        UcpCheckoutResponse response = buildCheckoutResponse(refreshed);
        validateResponseSchema(response);
        return response;
    }

    private List<String> resolveDiscountCodes(UcpCheckoutRequest request, List<String> fallbackCodes) {
        return UcpDiscountCodes.from(request == null ? null : request.discounts())
                .orElseGet(() -> fallbackCodes == null ? List.of() : List.copyOf(fallbackCodes));
    }

    /**
     * Mirrors the UCP sample mock handler: a raw card credential with a number is accepted, a token
     * credential is accepted only as {@code success_token}, anything else is declined.
     */
    private static void verifyMockPaymentToken(Map<String, Object> instrument) {
        Object credential = instrument.get("credential");
        if (credential instanceof Map<?, ?> map && "card".equals(map.get("type"))
                && map.get("number") instanceof String number && !number.isBlank()) {
            return;
        }
        String token = credential instanceof Map<?, ?> map && map.get("token") != null
                ? String.valueOf(map.get("token"))
                : null;
        if (!UcpPaymentHandlers.MOCK_SUCCESS_TOKEN.equals(token)) {
            throw new UcpProtocolException(402, "payment_declined",
                    "Payment declined by the mock payment handler", SEVERITY_ERROR, PATH_PAYMENT);
        }
    }

    private String extractSavedPaymentMethodId(Map<String, Object> instrument) {
        Object credentialObj = instrument.get("credential");
        if (!(credentialObj instanceof Map<?, ?> credentialValues)) {
            throw new UcpProtocolException(400, "invalid_request",
                    "Selected card instrument requires a saved payment method credential",
                    SEVERITY_ERROR, "$.payment.instruments");
        }
        Map<String, Object> credential = stringKeyedMap(credentialValues);
        String type = str(credential.get("type"));
        if (!"saved_payment_method".equals(type)) {
            throw new UcpProtocolException(400, "invalid_request",
                    "Unsupported card credential type; use saved_payment_method",
                    SEVERITY_ERROR, "$.payment.instruments");
        }
        String methodId = str(credential.get("id"));
        if (methodId == null || methodId.isBlank() || methodId.length() > 128) {
            throw new UcpProtocolException(400, "invalid_request",
                    "Invalid saved payment method id",
                    SEVERITY_ERROR, "$.payment.instruments");
        }
        return methodId;
    }

    private void validateSavedPaymentMethod(String paymentMethodId, String userId) {
        if (savedPaymentMethodQueryPort == null) {
            return;
        }
        List<SavedPaymentMethodQueryPort.SavedPaymentMethod> methods =
                savedPaymentMethodQueryPort.listVerifiedForUser(userId);
        boolean owned = methods != null && methods.stream()
                .anyMatch(method -> paymentMethodId.equals(method.methodId())
                        && (method.status() == null || "VERIFIED".equalsIgnoreCase(method.status())));
        if (!owned) {
            throw new UcpProtocolException(400, "invalid_request",
                    "Saved payment method not found for buyer; call list_payment_methods and select a saved card",
                    SEVERITY_ERROR, "$.payment.instruments");
        }
    }





    private OrderPlacementPort.PlaceCommand.ShippingAddress resolveShippingAddress(UcpCheckoutSession session) {
        Map<String, Object> fulfillment = session.fulfillment();
        if (fulfillment == null) {
            return null;
        }
        Object methodsObj = fulfillment.get("methods");
        if (!(methodsObj instanceof List<?> methods)) {
            return null;
        }
        for (Object o : methods) {
            if (!(o instanceof Map<?, ?> values)) {
                continue;
            }
            Map<String, Object> method = stringKeyedMap(values);
            Object type = method.get("type");
            if (!(type instanceof String t) || !"shipping".equalsIgnoreCase(t)) {
                continue;
            }
            Map<String, Object> destination = pickDestination(method);
            if (destination != null) {
                return toShippingAddress(destination);
            }
        }
        return null;
    }

    private Map<String, Object> pickDestination(Map<String, Object> method) {
        Object destinationsObj = method.get("destinations");
        if (!(destinationsObj instanceof List<?> destinations) || destinations.isEmpty()) {
            return null;
        }
        Object selectedId = method.get("selected_destination_id");
        if (selectedId instanceof String sid && !sid.isBlank()) {
            for (Object destinationObject : destinations) {
                if (destinationObject instanceof Map<?, ?> values) {
                    Map<String, Object> destination = stringKeyedMap(values);
                    if (sid.equals(destination.get("id"))) {
                        return destination;
                    }
                }
            }
        }
        for (Object destinationObject : destinations) {
            if (destinationObject instanceof Map<?, ?> values) {
                return stringKeyedMap(values);
            }
        }
        return null;
    }

    private static Map<String, Object> stringKeyedMap(Map<?, ?> values) {
        Map<String, Object> result = new LinkedHashMap<>();
        values.forEach((key, value) -> {
            if (key instanceof String name) {
                result.put(name, value);
            }
        });
        return result;
    }

    private OrderPlacementPort.PlaceCommand.ShippingAddress toShippingAddress(Map<String, Object> dest) {
        String contactName = joinNames(str(dest.get("first_name")), str(dest.get("last_name")));
        String region = str(dest.get("address_region"));
        String locality = str(dest.get("address_locality"));
        String country = str(dest.get("address_country"));
        String wardCode = locality;
        String districtCode = null;
        String provinceCode = region;

        if (addressLookupPort != null && isVietnam(country)) {
            if (region == null || locality == null) {
                throw new UcpProtocolException(400, "invalid_address",
                        "Shipping address requires address_region and address_locality",
                        SEVERITY_ERROR, "$.fulfillment.methods[].destinations[]");
            }
            var resolved = addressLookupPort.resolveByNames(country, region, locality);
            if (resolved.isEmpty()) {
                throw new UcpProtocolException(400, "invalid_address",
                        "Cannot resolve shipping province/locality to administrative codes: "
                                + region + " / " + locality,
                        SEVERITY_ERROR, "$.fulfillment.methods[].destinations[]");
            }
            wardCode = resolved.get().wardCode();
            districtCode = resolved.get().districtCode();
            provinceCode = resolved.get().provinceCode();
        }

        return new OrderPlacementPort.PlaceCommand.ShippingAddress(
                str(dest.get("id")),
                contactName,
                str(dest.get("phone_number")),
                buildDetailAddress(dest),
                wardCode,
                districtCode,
                provinceCode,
                country);
    }

    private static boolean isVietnam(String country) {
        if (country == null || country.isBlank()) {
            return true;
        }
        String normalized = country.trim().toLowerCase(java.util.Locale.ROOT);
        return "vn".equals(normalized) || "vietnam".equals(normalized) || "viet nam".equals(normalized);
    }

    private String buildDetailAddress(Map<String, Object> dest) {
        String street = str(dest.get("street_address"));
        String extended = str(dest.get("extended_address"));
        String postal = str(dest.get("postal_code"));
        StringBuilder sb = new StringBuilder();
        if (street != null) {
            sb.append(street);
        }
        if (extended != null) {
            if (sb.length() > 0) {
                sb.append(", ");
            }
            sb.append(extended);
        }
        if (postal != null) {
            if (sb.length() > 0) {
                sb.append(" ");
            }
            sb.append(postal);
        }
        return sb.length() > 0 ? sb.toString() : street;
    }

    private String joinNames(String first, String last) {
        if (first == null && last == null) {
            return null;
        }
        if (first == null) {
            return last;
        }
        if (last == null) {
            return first;
        }
        return first + " " + last;
    }

    private String str(Object o) {
        return o instanceof String s && !s.isBlank() ? s.trim() : null;
    }

    private record ValidatedPricing(String currency, Map<String, Long> priceSnapshot) {
    }

    private ValidatedPricing validateItemsAndDeterminePricing(Map<String, Integer> items) {
        if (items == null || items.isEmpty()) {
            throw new UcpProtocolException(400, "invalid_request", "Items cannot be empty",
                    SEVERITY_ERROR, PATH_LINE_ITEMS);
        }

        List<String> skuIds = new ArrayList<>(items.keySet());
        Map<String, PricingQueryPort.SkuPricing> pricingMap = pricingPort.resolvePricing(skuIds);

        String commonCurrency = null;
        Map<String, Long> snapshot = new LinkedHashMap<>();

        for (int i = 0; i < skuIds.size(); i++) {
            String skuId = skuIds.get(i);
            PricingQueryPort.SkuPricing pricing = pricingMap.get(skuId);
            if (pricing == null || !pricing.active() || pricing.price() == null) {
                throw new UcpProtocolException(400, "item_not_found",
                        "Item not found, inactive, or missing price: " + skuId,
                        SEVERITY_ERROR, "$.line_items[" + i + "].item.id");
            }
            if (pricing.currency() != null) {
                if (commonCurrency != null && !commonCurrency.equalsIgnoreCase(pricing.currency())) {
                    throw new UcpProtocolException(400, "mixed_currency_not_supported",
                            "All checkout items must use the same currency. Found: " + commonCurrency + " and "
                                    + pricing.currency(),
                            SEVERITY_ERROR, "$.line_items[" + i + "]");
                }
                commonCurrency = pricing.currency();
            }
            String resolvedCurrency = commonCurrency != null ? commonCurrency : protocolPolicy.marketCurrency();
            snapshot.put(skuId, UcpCurrencyUtil.toMinorUnits(pricing.price(), resolvedCurrency));
        }
        return new ValidatedPricing(commonCurrency != null ? commonCurrency : protocolPolicy.marketCurrency(),
                snapshot);
    }

    private Map<String, Integer> extractSkuQuantities(List<UcpLineItemRequest> lineItems) {
        if (lineItems.size() > MAX_LINE_ITEMS) {
            throw new UcpProtocolException(400, "invalid_request",
                    "Checkout must contain at most " + MAX_LINE_ITEMS + " line items", SEVERITY_ERROR, PATH_LINE_ITEMS);
        }
        Map<String, Integer> quantities = new LinkedHashMap<>();
        for (int i = 0; i < lineItems.size(); i++) {
            UcpLineItemRequest item = lineItems.get(i);
            if (item == null || item.item() == null || item.item().id() == null || item.item().id().isBlank()) {
                throw new UcpProtocolException(400, "invalid_item", "Line item ID must not be blank",
                        SEVERITY_ERROR, "$.line_items[" + i + "].item.id");
            }
            if (item.quantity() == null || item.quantity() < 1) {
                throw new UcpProtocolException(400, "invalid_quantity", "Quantity must be at least 1",
                        SEVERITY_ERROR, "$.line_items[" + i + "].quantity");
            }

            String skuId = item.item().id();
            int qty = item.quantity();
            quantities.compute(skuId, (k, current) -> {
                if (current == null) {
                    return qty;
                }
                long sum = (long) current + (long) qty;
                if (sum > Integer.MAX_VALUE) {
                    throw new UcpProtocolException(400, "invalid_quantity",
                            "Aggregated quantity for item " + skuId + " exceeds maximum allowed",
                            SEVERITY_ERROR, PATH_LINE_ITEMS);
                }
                return (int) sum;
            });
        }
        return quantities;
    }

    // Drops voucher codes the promotion preview did not apply (for example minimum order
    // not met or wrong shop) so they cannot poison a later order placement.
    private UcpCheckoutSession filterUnappliedVoucherCodes(UcpCheckoutSession session) {
        if (checkoutQuotePort == null || session.voucherCodes().isEmpty()) {
            return session;
        }
        CheckoutQuotePort.Quote quote = quoteCheckout(session);
        if (quote == null || (quote.discountMinor() > 0 && quote.appliedDiscounts().isEmpty())) {
            return session;
        }
        Set<String> applied = quote.appliedDiscounts().stream()
                .map(CheckoutQuotePort.AppliedDiscount::code)
                .filter(Objects::nonNull)
                .map(code -> code.toLowerCase(Locale.ROOT))
                .collect(Collectors.toSet());
        List<String> filtered = session.voucherCodes().stream()
                .filter(code -> applied.contains(code.toLowerCase(Locale.ROOT)))
                .toList();
        if (filtered.size() == session.voucherCodes().size()) {
            return session;
        }
        return session.withVoucherCodes(filtered);
    }

    private CheckoutQuotePort.Quote quoteCheckout(UcpCheckoutSession session) {
        if (checkoutQuotePort == null) {
            return null;
        }
        OrderPlacementPort.PlaceCommand.ShippingAddress destination;
        try {
            destination = resolveShippingAddress(session);
        } catch (RuntimeException ex) {
            // An incomplete address must not make a price preview fail; completion will validate
            // it again with a clear protocol error.
            destination = null;
        }
        // Without a destination the quote still prices the merchandise and its discounts; only the
        // shipping fee (and a shipping voucher) needs an address.
        CheckoutQuotePort.ShippingAddress quoteAddress = destination == null ? null
                : new CheckoutQuotePort.ShippingAddress(
                        destination.addressId(),
                        destination.contactName(),
                        destination.phone(),
                        destination.detailAddress(),
                        destination.wardCode(),
                        destination.districtCode(),
                        destination.provinceCode(),
                        destination.countryCode());
        List<CheckoutQuotePort.Line> quoteLines = session.items().entrySet().stream()
                .map(entry -> new CheckoutQuotePort.Line(entry.getKey(), entry.getValue()))
                .toList();
        try {
            List<String> voucherCodes = session.voucherCodes();
            CheckoutQuotePort.Quote quote = checkoutQuotePort.quote(new CheckoutQuotePort.QuoteRequest(
                    session.userId(),
                    quoteLines,
                    session.currency(),
                    voucherCodes.size() == 1 ? voucherCodes.get(0) : null,
                    quoteAddress,
                    voucherCodes,
                    session.orderId()));
            if (quote == null || quote.currency() == null
                    || !quote.currency().equals(session.currency())
                    || quote.subtotalMinor() <= 0) {
                return null;
            }
            return quote;
        } catch (RuntimeException ex) {
            return null;
        }
    }

    /**
     * Business outcomes for quantities: a line asking for more than {@code maxLineItemQuantity} units is
     * clamped, and the response explains it with a {@code quantity_adjusted} warning.
     */
    private Map<String, Integer> clampQuantities(Map<String, Integer> items, List<UcpMessage> adjustments) {
        Map<String, Integer> clamped = new LinkedHashMap<>();
        int index = 0;
        for (Map.Entry<String, Integer> entry : items.entrySet()) {
            int qty = entry.getValue();
            if (qty > maxLineItemQuantity) {
                adjustments.add(UcpMessage.warning("quantity_adjusted",
                        "Quantity reduced from " + qty + " to the per-item limit of " + maxLineItemQuantity,
                        "$.line_items[" + index + "].quantity"));
                qty = maxLineItemQuantity;
            }
            clamped.put(entry.getKey(), qty);
            index++;
        }
        return clamped;
    }

    /**
     * Public checkout status per the UCP Checkout Status Lifecycle (checkout/index.md):
     * terminal states stay terminal; accepted completion is complete_in_progress (the internal
     * 'completing' reservation is mapped here and never exposed); messages with severity
     * requires_buyer_input/requires_buyer_review escalate; missing required information or
     * recoverable errors keep the session incomplete; otherwise it is ready_for_complete.
     */
    private String derivePublicStatus(UcpCheckoutSession session, List<UcpMessage> messages) {
        if (session.isCompleted()) {
            return STATUS_COMPLETED;
        }
        if (session.isCanceled()) {
            return STATUS_CANCELED;
        }
        if (session.isCompleting() || session.isCompleteInProgress()) {
            return STATUS_COMPLETE_IN_PROGRESS;
        }
        boolean requiresEscalation = messages.stream().anyMatch(message ->
                UcpMessage.SEVERITY_REQUIRES_BUYER_INPUT.equals(message.severity())
                        || UcpMessage.SEVERITY_REQUIRES_BUYER_REVIEW.equals(message.severity()));
        if (requiresEscalation) {
            return STATUS_REQUIRES_ESCALATION;
        }
        boolean hasBlockingError = messages.stream()
                .anyMatch(message -> "error".equalsIgnoreCase(message.type()));
        if (hasBlockingError || !hasRequiredCheckoutInfo(session)) {
            return STATUS_INCOMPLETE;
        }
        return STATUS_READY_FOR_COMPLETE;
    }

    /** Every order ships: line items and a selected shipping destination are the required checkout data. */
    private boolean hasRequiredCheckoutInfo(UcpCheckoutSession session) {
        return session.items() != null && !session.items().isEmpty()
                && hasShippingDestination(session);
    }

    private boolean hasShippingDestination(UcpCheckoutSession session) {
        Map<String, Object> fulfillment = session.fulfillment();
        if (fulfillment == null || !(fulfillment.get("methods") instanceof List<?> methods)) {
            return false;
        }
        for (Object entry : methods) {
            if (!(entry instanceof Map<?, ?> values)) {
                continue;
            }
            Map<String, Object> method = stringKeyedMap(values);
            if (method.get("type") instanceof String type && "shipping".equalsIgnoreCase(type)
                    && pickDestination(method) != null) {
                return true;
            }
        }
        return false;
    }

    private UcpProtocolException notReadyToComplete(UcpCheckoutSession session, String publicStatus) {
        if (STATUS_REQUIRES_ESCALATION.equals(publicStatus)) {
            return new UcpProtocolException(409, "requires_escalation",
                    "Checkout requires buyer input before completion; hand off via continue_url",
                    UcpMessage.SEVERITY_REQUIRES_BUYER_INPUT, PATH_STATUS);
        }
        if (!hasShippingDestination(session)) {
            return new UcpProtocolException(400, "missing",
                    "A shipping destination is required: select one under fulfillment.methods",
                    UcpMessage.SEVERITY_REQUIRES_BUYER_INPUT, "$.fulfillment");
        }
        return new UcpProtocolException(400, "invalid_state",
                "Cannot complete checkout session in status: " + publicStatus, SEVERITY_ERROR, PATH_STATUS);
    }

    private String checkoutHandoffUrl(String checkoutId) {
        String base = protocolPolicy.storefrontBaseUrl();
        if (base == null || base.isBlank()) {
            base = "https://aionn.vn";
        }
        return base.replaceAll("/+$", "") + "/checkout-sessions/" + checkoutId;
    }

    private UcpCheckoutResponse buildCheckoutResponse(UcpCheckoutSession session) {
        return buildCheckoutResponse(session, List.of());
    }

    private UcpCheckoutResponse buildCheckoutResponse(UcpCheckoutSession session, List<UcpMessage> extraMessages) {
        return buildCheckoutResponse(session, extraMessages, true);
    }

    private UcpCheckoutResponse buildCheckoutResponse(UcpCheckoutSession session, List<UcpMessage> extraMessages,
            boolean checkStockAvailability) {
        List<UcpMessage> messages = new ArrayList<>(extraMessages);
        List<String> skuIds = new ArrayList<>(session.items().keySet());
        Map<String, PricingQueryPort.SkuPricing> pricingMap = null;

        List<UcpLineItemResponse> lineItemResponses = new ArrayList<>();
        long calculatedSubtotal = 0;
        int itemIndex = 1;

        CheckoutQuotePort.Quote quote = quoteCheckout(session);
        Map<String, Long> quotedUnitPrices = quote == null ? Map.of()
                : quote.lines().stream().collect(Collectors.toMap(
                        CheckoutQuotePort.LinePrice::skuId,
                        CheckoutQuotePort.LinePrice::unitPriceMinor,
                        (first, second) -> first));

        for (Map.Entry<String, Integer> entry : session.items().entrySet()) {
            String skuId = entry.getKey();
            int qty = entry.getValue();

            long unitPriceMinor;
            Long quotedUnitPrice = quotedUnitPrices.get(skuId);
            if (quotedUnitPrice != null) {
                unitPriceMinor = quotedUnitPrice;
            } else if (session.priceSnapshot() != null && session.priceSnapshot().containsKey(skuId)) {
                unitPriceMinor = session.priceSnapshot().get(skuId);
            } else {
                if (pricingMap == null) {
                    pricingMap = skuIds.isEmpty() ? Map.of() : pricingPort.resolvePricing(skuIds);
                }
                PricingQueryPort.SkuPricing pricing = pricingMap.get(skuId);
                if (pricing == null || !pricing.active() || pricing.price() == null) {
                    throw new UcpProtocolException(409, "item_not_found",
                            "Item no longer available: " + skuId, SEVERITY_ERROR, PATH_LINE_ITEMS);
                }
                unitPriceMinor = UcpCurrencyUtil.toMinorUnits(pricing.price(), session.currency());
            }

            String title = "Product Item";
            String imageUrl = null;
            var productViewOpt = catalogQueryPort.findByProductOrSkuId(skuId);
            if (productViewOpt.isPresent()) {
                var productView = productViewOpt.get();
                title = productView.name();
                if (productView.imageUrls() != null && !productView.imageUrls().isEmpty()) {
                    imageUrl = productView.imageUrls().get(0);
                }
                // An open session reports lines that can no longer be bought (no sellable stock).
                // Once an order exists its stock is already reserved, so availability must not
                // block reconciling or completing that placed order.
                if (checkStockAvailability && session.orderId() == null
                        && !session.isCompleted() && !session.isCanceled()
                        && isOutOfStock(productView, skuId)) {
                    messages.add(UcpMessage.error("out_of_stock", "Item is out of stock: " + title,
                            UcpMessage.SEVERITY_REQUIRES_BUYER_INPUT, "$.line_items[" + (itemIndex - 1) + "]"));
                }
            }

            long itemTotal = unitPriceMinor * qty;
            calculatedSubtotal += itemTotal;

            UcpItemResponse itemResponse = new UcpItemResponse(skuId, title, unitPriceMinor, imageUrl);
            List<UcpTotalResponse> itemTotals = List.of(
                    UcpTotalResponse.subtotal(itemTotal),
                    UcpTotalResponse.total(itemTotal));

            lineItemResponses.add(new UcpLineItemResponse(
                    "li_" + itemIndex++,
                    itemResponse,
                    qty,
                    itemTotals));
        }

        long shippingMinor = quote == null ? 0L : quote.shippingMinor();
        long discountMinor = quote == null ? 0L : quote.discountMinor();
        long grandTotal = quote == null ? calculatedSubtotal : quote.totalMinor();

        List<UcpTotalResponse> checkoutTotals = new ArrayList<>();
        checkoutTotals.add(UcpTotalResponse.subtotal(calculatedSubtotal));
        if (discountMinor > 0) {
            checkoutTotals.add(UcpTotalResponse.discount(-discountMinor));
        }
        if (shippingMinor > 0) {
            checkoutTotals.add(UcpTotalResponse.fulfillment(shippingMinor, "Shipping"));
        }
        checkoutTotals.add(UcpTotalResponse.total(grandTotal));

        List<UcpLinkResponse> links = List.of(
                UcpLinkResponse.termsOfService(protocolPolicy.storefrontBaseUrl()),
                UcpLinkResponse.privacyPolicy(protocolPolicy.storefrontBaseUrl()));

        UcpOrderConfirmationResponse orderConfirmation = session.isCompleted() && session.orderId() != null
                ? UcpOrderConfirmationResponse.of(session.orderId(), protocolPolicy.storefrontBaseUrl())
                : null;

        UcpResponseMetadata ucpMetadata = UcpResponseMetadata.checkoutSuccess(
                UcpProtocolConstants.VERSION, paymentHandlerEnvironment, mockPaymentHandlerEnabled);

        String publicStatus = derivePublicStatus(session, messages);

        Map<String, List<Map<String, Object>>> actions = null;
        String continueUrl = null;
        if (session.isCompleteInProgress()) {
            String actionUrl = internalValue(session.payment(), INTERNAL_ACTION_URL);
            String actionId = internalValue(session.payment(), INTERNAL_ACTION_ID);
            String instrumentId = internalValue(session.payment(), INTERNAL_INSTRUMENT_ID);
            if (actionUrl != null && actionId != null) {
                String actionKind = internalValue(session.payment(), INTERNAL_ACTION_KIND);
                continueUrl = actionUrl;
                // Hosted-page handoffs (VNPay) only expose continue_url; 3DS emits its Action as well.
                if (!ACTION_KIND_REDIRECT.equals(actionKind)) {
                    Map<String, Object> config = new LinkedHashMap<>();
                    config.put("payment_instrument_id",
                            instrumentId == null || instrumentId.isBlank() ? "stripe_card" : instrumentId);
                    config.put("url", actionUrl);
                    Map<String, Object> instance = new LinkedHashMap<>();
                    instance.put("id", actionId);
                    instance.put("config", config);
                    actions = new LinkedHashMap<>();
                    actions.put(THREE_DS_ACTION, List.of(instance));
                }
            }
        }
        if (STATUS_REQUIRES_ESCALATION.equals(publicStatus) && continueUrl == null) {
            // Businesses MUST provide continue_url when returning requires_escalation
            // (checkout/index.md, Continue URL): hand off to the storefront checkout UI.
            continueUrl = checkoutHandoffUrl(session.id());
        }

        Map<String, Object> discounts = null;
        List<String> voucherCodes = session.voucherCodes();
        List<CheckoutQuotePort.AppliedDiscount> quoteDiscounts = quote == null || quote.appliedDiscounts() == null
                ? List.of()
                : quote.appliedDiscounts();
        if (!voucherCodes.isEmpty() || discountMinor > 0 || !quoteDiscounts.isEmpty()) {
            List<Map<String, Object>> applied = new ArrayList<>();
            if (!quoteDiscounts.isEmpty()) {
                for (CheckoutQuotePort.AppliedDiscount appliedDiscount : quoteDiscounts) {
                    Map<String, Object> entry = new LinkedHashMap<>();
                    if (appliedDiscount.code() != null) {
                        entry.put("code", appliedDiscount.code());
                    }
                    entry.put("title", appliedDiscount.freeShipping() ? "Free shipping" : "Discount");
                    entry.put("amount", appliedDiscount.amountMinor());
                    applied.add(entry);
                }
            } else if (discountMinor > 0) {
                Map<String, Object> entry = new LinkedHashMap<>();
                if (voucherCodes.size() == 1) {
                    entry.put("code", voucherCodes.get(0));
                }
                entry.put("title", "Discount");
                entry.put("amount", discountMinor);
                applied.add(entry);
            }
            discounts = new LinkedHashMap<>();
            discounts.put("applied", applied);
        }

        return new UcpCheckoutResponse(
                ucpMetadata,
                session.id(),
                publicStatus,
                session.currency(),
                lineItemResponses,
                checkoutTotals,
                links,
                session.buyer(),
                session.context(),
                UcpPaymentSanitizer.sanitize(session.payment()),
                responseFulfillment(session, quote, lineItemResponses),
                orderConfirmation,
                session.expiresAt() != null ? session.expiresAt().toString() : null,
                messages.isEmpty() ? null : List.copyOf(messages),
                discounts,
                actions,
                continueUrl);
    }

    static final String STANDARD_OPTION_ID = "standard";
    static final String STANDARD_OPTION_TITLE = "Standard Delivery";

    /**
     * The fulfillment the platform chose, completed with what the business decides: method and
     * group ids, the line items they cover and, once a shippable destination is selected, the
     * shipping option the store offers with its quoted fee.
     */
    @SuppressWarnings("unchecked")
    private Map<String, Object> responseFulfillment(UcpCheckoutSession session, CheckoutQuotePort.Quote quote,
            List<UcpLineItemResponse> lines) {
        Map<String, Object> requested = session.fulfillment();
        if (requested == null || !(requested.get("methods") instanceof List<?> methods)) {
            return requested;
        }
        List<String> lineIds = lines.stream().map(UcpLineItemResponse::id).toList();
        long fee = quote == null ? 0L : quote.shippingMinor();
        List<Map<String, Object>> outMethods = new ArrayList<>();
        int methodIndex = 1;
        for (Object raw : methods) {
            if (!(raw instanceof Map<?, ?> rawMethod)) {
                continue;
            }
            Map<String, Object> method = new LinkedHashMap<>((Map<String, Object>) rawMethod);
            method.putIfAbsent("id", "method_" + methodIndex++);
            method.putIfAbsent("type", "shipping");
            method.put("line_item_ids", lineIds);
            // Eligibility is judged on this method's own destination, not on another method's.
            if ("shipping".equals(method.get("type")) && method.get("selected_destination_id") != null
                    && isShippableMethod(method)) {
                Map<String, Object> option = new LinkedHashMap<>();
                option.put("id", STANDARD_OPTION_ID);
                option.put("title", STANDARD_OPTION_TITLE);
                option.put("totals", List.of(
                        Map.of("type", "fulfillment", "display_text", "Shipping", "amount", fee),
                        Map.of("type", "total", "amount", fee)));
                Map<String, Object> group = new LinkedHashMap<>();
                group.put("id", groupId(method.get("groups")));
                group.put("line_item_ids", lineIds);
                group.put("options", List.of(option));
                // The store offers a single shipping option and already prices its fee into the
                // totals, so it is always the selected one.
                group.put("selected_option_id", STANDARD_OPTION_ID);
                method.put("groups", List.of(group));
            }
            outMethods.add(method);
        }
        Map<String, Object> out = new LinkedHashMap<>(requested);
        out.put("methods", outMethods);
        return out;
    }

    /**
     * The store ships within Vietnam to a method's destination when it resolves to administrative
     * codes. Evaluated per method so one method's destination never makes another method shippable.
     */
    private boolean isShippableMethod(Map<String, Object> method) {
        try {
            Map<String, Object> destination = pickDestination(method);
            if (destination == null) {
                return false;
            }
            OrderPlacementPort.PlaceCommand.ShippingAddress address = toShippingAddress(destination);
            return address != null && isVietnam(address.countryCode())
                    && address.provinceCode() != null && address.wardCode() != null;
        } catch (RuntimeException ex) {
            return false;
        }
    }

    private static String groupId(Object groups) {
        if (groups instanceof List<?> list && !list.isEmpty() && list.get(0) instanceof Map<?, ?> group
                && group.get("id") instanceof String id && !id.isBlank()) {
            return id;
        }
        return "group_1";
    }

    private static boolean isOutOfStock(CatalogQueryPort.ProductView view, String skuId) {
        if (view.variants() == null) {
            return false;
        }
        return view.variants().stream()
                .filter(variant -> skuId.equals(variant.skuId()))
                .findFirst()
                .map(variant -> !variant.available())
                .orElse(false);
    }

    private UcpCheckoutSession refreshPendingPayment(UcpCheckoutSession session, Instant now) {
        String paymentId = internalValue(session.payment(), INTERNAL_PAYMENT_ID);
        if (paymentId == null || paymentInitiationPort == null) {
            return session;
        }
        PaymentInitiationPort.Result result;
        try {
            result = paymentInitiationPort.syncPayment(paymentId, session.userId());
        } catch (RuntimeException ex) {
            return session;
        }
        if (result == null) {
            return session;
        }
        boolean paid = result.captured() || "PAID".equalsIgnoreCase(result.status());
        if (paid) {
            UcpCheckoutSession completed = session.withCompleted(
                    session.orderId(), now, session.priceSnapshot());
            announceOrderCreated(completed);
            if (sessionPort.updateIfMatches(completed, session.version(), session.status())) {
                return completed;
            }
            return sessionPort.findById(session.id()).orElse(completed);
        }
        boolean failed = "FAILED".equalsIgnoreCase(result.status())
                || "CANCELED".equalsIgnoreCase(result.status())
                || "REFUNDED".equalsIgnoreCase(result.status());
        if (failed) {
            UcpCheckoutSession canceled = session.withCanceled(now, session.priceSnapshot());
            if (sessionPort.updateIfMatches(canceled, session.version(), session.status())) {
                return canceled;
            }
            return sessionPort.findById(session.id()).orElse(canceled);
        }
        return session;
    }

    private void revertCompleting(UcpCheckoutSession completing, Instant now) {
        if (!completing.isCompleting()) {
            return;
        }
        try {
            sessionPort.updateIfMatches(completing.withIncomplete(now), completing.version(), completing.status());
        } catch (RuntimeException ignored) {
            // Best-effort recovery; a failed placement leaves no completed order and the
            // session can still expire or be retried.
        }
    }

    private void revertCompleting(UcpCheckoutSession completing, String placedOrderId,
            boolean paymentCaptured, Instant now) {
        if (!completing.isCompleting()) {
            return;
        }
        try {
            Map<String, Object> payment = completing.payment();
            if (paymentCaptured && !isPaymentCaptured(payment)) {
                Map<String, Object> withFlag = new LinkedHashMap<>();
                if (payment != null) {
                    withFlag.putAll(payment);
                }
                withFlag.put(INTERNAL_PAYMENT_CAPTURED, "true");
                payment = withFlag;
            }
            String orderId = placedOrderId != null ? placedOrderId : completing.orderId();
            UcpCheckoutSession reverted = completing.withIncompleteForOrder(orderId, payment, now);
            sessionPort.updateIfMatches(reverted, completing.version(), completing.status());
        } catch (RuntimeException ignored) {
            // Best-effort recovery; the order id and captured-payment flag let a retry reconcile
            // through the idempotent placement replay.
        }
    }

    private void cancelPendingPaymentBestEffort(String orderId) {
        if (paymentInitiationPort == null) {
            return;
        }
        try {
            paymentInitiationPort.cancelPendingForOrder(orderId, "PAYMENT_FAILED",
                    "Payment authentication could not be presented");
        } catch (RuntimeException ignored) {
            // The backend payment failure listener or auto-cancel worker reconciles the order.
        }
    }

    private String paymentReturnUrl(String orderId) {
        String base = protocolPolicy.storefrontBaseUrl();
        if (base == null || base.isBlank()) {
            base = "https://aionn.vn";
        }
        return base.replaceAll("/+$", "") + "/payments/return?orderId=" + orderId;
    }

    private static String internalValue(Map<String, Object> payment, String key) {
        if (payment == null) {
            return null;
        }
        Object value = payment.get(key);
        return value instanceof String s && !s.isBlank() ? s : null;
    }

    private void validateRequestSchema(String schemaUri, Object request) {
        if (schemaValidator == null) {
            return;
        }
        try {
            schemaValidator.validateRequest(schemaUri, objectMapper.valueToTree(request));
        } catch (RuntimeException ex) {
            String message = ex.getMessage() == null ? "Request payload is invalid" : ex.getMessage();
            if (message.length() > 300) {
                message = message.substring(0, 300);
            }
            throw new UcpProtocolException(400, "invalid_request",
                    "Request failed schema validation: " + message, SEVERITY_ERROR, null);
        }
    }

    private void validateResponseSchema(UcpCheckoutResponse response) {
        if (schemaValidator == null) {
            return;
        }
        try {
            schemaValidator.validate(
                    UcpProtocolConstants.SCHEMA_PREFIX + "shopping/discount.json#/$defs/dev.ucp.shopping.checkout",
                    objectMapper.valueToTree(response));
            if (response.actions() != null) {
                schemaValidator.validate(PAYMENT_AUTH_SCHEMA_URI, objectMapper.valueToTree(response));
            }
        } catch (UcpProtocolException e) {
            throw e;
        } catch (Exception e) {
            throw new UcpProtocolException(500, "schema_validation_failed",
                    "Response schema validation error: " + e.getMessage(), SEVERITY_ERROR, null);
        }
    }
}
