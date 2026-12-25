package com.aionn.ucp.application.cart;

import com.aionn.ucp.application.port.out.commerce.CatalogQueryPort;
import com.aionn.ucp.application.port.out.commerce.PricingQueryPort;
import com.aionn.ucp.application.port.out.commerce.CartOperationsPort;

import com.aionn.ucp.infrastructure.support.IdGenerator;
import com.aionn.ucp.adapter.rest.dto.cart.request.UcpCartRequest;
import com.aionn.ucp.adapter.rest.dto.cart.response.UcpCartResponse;
import com.aionn.ucp.adapter.rest.dto.cart.response.UcpItemResponse;
import com.aionn.ucp.adapter.rest.dto.cart.request.UcpLineItemRequest;
import com.aionn.ucp.adapter.rest.dto.cart.response.UcpLineItemResponse;
import com.aionn.ucp.adapter.rest.dto.cart.UcpResponseMetadata;
import com.aionn.ucp.adapter.rest.dto.cart.response.UcpTotalResponse;
import com.aionn.ucp.application.UcpDiscountCodes;
import com.aionn.ucp.application.UcpProtocolConstants;
import com.aionn.ucp.application.policy.UcpProtocolPolicy;
import com.aionn.ucp.application.port.out.UcpSchemaValidationPort;
import com.aionn.ucp.domain.exception.UcpProtocolException;
import com.aionn.ucp.domain.util.UcpCurrencyUtil;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.stereotype.Service;

@Service
public class UcpCartApplicationService {

    public static final String CART_SCHEMA_URI = UcpProtocolConstants.CART_SCHEMA_URI;
    private static final String CAP_CART = "dev.ucp.shopping.cart";
    private static final String CAP_DISCOUNT = "dev.ucp.shopping.discount";
    private static final String CART_CREATE_SCHEMA = "https://ucp.dev/schemas/requests/cart-create.json";
    private static final String CART_UPDATE_SCHEMA = "https://ucp.dev/schemas/requests/cart-update.json";
    private static final int MAX_LINE_ITEMS = 100;

    private final CartOperationsPort cartPort;
    private final PricingQueryPort pricingPort;
    private final CatalogQueryPort catalogQueryPort;
    private final UcpSchemaValidationPort schemaValidator;
    private final UcpProtocolPolicy protocolPolicy;
    private final Clock clock;
    private final ObjectMapper objectMapper;

    public UcpCartApplicationService(
            CartOperationsPort cartPort,
            PricingQueryPort pricingPort,
            CatalogQueryPort catalogQueryPort,
            UcpSchemaValidationPort schemaValidator,
            UcpProtocolPolicy protocolPolicy,
            Clock clock) {
        this.cartPort = cartPort;
        this.pricingPort = pricingPort;
        this.catalogQueryPort = catalogQueryPort;
        this.schemaValidator = schemaValidator;
        this.protocolPolicy = protocolPolicy;
        this.clock = clock;
        this.objectMapper = new ObjectMapper();
    }

    public UcpCartResponse createCart(UcpCartRequest request, String authenticatedUserId) {
        validateRequestSchema(CART_CREATE_SCHEMA, request);
        validateLineItems(request.lineItems());

        String cartId = "cart_" + IdGenerator.ulid().toLowerCase();
        String userId = (authenticatedUserId != null && !authenticatedUserId.isBlank())
                ? authenticatedUserId
                : "ucp:guest:" + cartId;

        Optional<List<String>> requestedCodes = UcpDiscountCodes.from(request.discounts());
        Map<String, Integer> skuQuantities = extractSkuQuantities(request.lineItems());
        if (requestedCodes.isPresent()) {
            // Validate/classify voucher codes first so invalid codes leave no partial cart state.
            cartPort.applyVoucherCodes(cartId, userId, requestedCodes.get());
        }
        CartOperationsPort.CartSnapshot saved = cartPort.saveCartItems(cartId, userId, skuQuantities);

        UcpCartResponse response = buildCartResponse(saved);
        validateResponseSchema(response);
        return response;
    }

    public UcpCartResponse getCart(String cartId, String authenticatedUserId) {
        CartOperationsPort.CartSnapshot snapshot = cartPort.findCartById(cartId)
                .orElseThrow(() -> new UcpProtocolException(404, "cart_not_found", "Cart not found: " + cartId, "error",
                        "$.id"));
        verifyOwnership(snapshot, authenticatedUserId);

        UcpCartResponse response = buildCartResponse(snapshot);
        validateResponseSchema(response);
        return response;
    }

    public UcpCartResponse updateCart(String cartId, UcpCartRequest request, String authenticatedUserId) {
        CartOperationsPort.CartSnapshot existing = cartPort.findCartById(cartId)
                .orElseThrow(() -> new UcpProtocolException(404, "cart_not_found", "Cart not found: " + cartId, "error",
                        "$.id"));
        verifyOwnership(existing, authenticatedUserId);

        if (request == null) {
            throw new UcpProtocolException(400, "invalid_request", "Cart request must not be null", "error",
                    "$.line_items");
        }
        validateRequestSchema(CART_UPDATE_SCHEMA, request);
        validateLineItems(request.lineItems());

        Optional<List<String>> requestedCodes = UcpDiscountCodes.from(request.discounts());
        Map<String, Integer> skuQuantities = extractSkuQuantities(request.lineItems());
        if (requestedCodes.isPresent()) {
            // Voucher codes are replaced before items; backend saveCartItems preserves voucher slots,
            // so an invalid code fails without mutating the cart.
            cartPort.applyVoucherCodes(cartId, existing.userId(), requestedCodes.get());
        }
        CartOperationsPort.CartSnapshot updated = cartPort.saveCartItems(cartId, existing.userId(), skuQuantities);

        UcpCartResponse response = buildCartResponse(updated);
        validateResponseSchema(response);
        return response;
    }

    public UcpCartResponse cancelCart(String cartId, String authenticatedUserId) {
        CartOperationsPort.CartSnapshot existing = cartPort.findCartById(cartId)
                .orElseThrow(() -> new UcpProtocolException(404, "cart_not_found", "Cart not found: " + cartId, "error",
                        "$.id"));
        verifyOwnership(existing, authenticatedUserId);

        // Cancel Cart returns the cart state before deletion (cart spec, Cancel Cart). It must not
        // depend on the items still being available: a cart whose item went out of stock can still
        // be canceled, so an unavailable item is shown at zero rather than failing the cancel.
        UcpCartResponse response = buildCartResponse(existing, true);
        validateResponseSchema(response);
        cartPort.clearCart(cartId, existing.userId());
        return response;
    }

    private void verifyOwnership(CartOperationsPort.CartSnapshot snapshot, String authenticatedUserId) {
        if (authenticatedUserId != null && !authenticatedUserId.isBlank()) {
            if (!authenticatedUserId.equals(snapshot.userId())) {
                throw new UcpProtocolException(403, "access_denied", "You are not authorized to access this cart",
                        "error", "$.id");
            }
        } else if (!snapshot.userId().startsWith("ucp:guest:")) {
            throw new UcpProtocolException(403, "access_denied", "You are not authorized to access this cart", "error",
                    "$.id");
        }
    }

    private void validateLineItems(List<UcpLineItemRequest> lineItems) {
        if (lineItems == null || lineItems.isEmpty()) {
            throw new UcpProtocolException(400, "invalid_request", "Cart must contain at least one line item", "error",
                    "$.line_items");
        }
        if (lineItems.size() > MAX_LINE_ITEMS) {
            throw new UcpProtocolException(400, "invalid_request",
                    "Cart must contain at most " + MAX_LINE_ITEMS + " line items", "error", "$.line_items");
        }

        List<String> skuIds = new ArrayList<>();
        for (int i = 0; i < lineItems.size(); i++) {
            UcpLineItemRequest item = lineItems.get(i);
            if (item.item() == null || item.item().id() == null || item.item().id().isBlank()) {
                throw new UcpProtocolException(400, "invalid_item", "Item ID must not be blank", "error",
                        "$.line_items[" + i + "].item.id");
            }
            if (item.quantity() == null || item.quantity() < 1) {
                throw new UcpProtocolException(400, "invalid_quantity", "Quantity must be at least 1", "error",
                        "$.line_items[" + i + "].quantity");
            }
            skuIds.add(item.item().id());
        }

        Map<String, PricingQueryPort.SkuPricing> pricingMap = pricingPort.resolvePricing(skuIds);
        String commonCurrency = null;
        for (int i = 0; i < skuIds.size(); i++) {
            String skuId = skuIds.get(i);
            PricingQueryPort.SkuPricing pricing = pricingMap.get(skuId);
            if (pricing == null || !pricing.active() || pricing.price() == null) {
                throw new UcpProtocolException(400, "item_not_found", "Item not found or inactive: " + skuId, "error",
                        "$.line_items[" + i + "].item.id");
            }
            if (pricing.currency() != null) {
                if (commonCurrency != null && !commonCurrency.equalsIgnoreCase(pricing.currency())) {
                    throw new UcpProtocolException(400, "mixed_currency_not_supported",
                            "All cart items must use the same currency. Found: " + commonCurrency + " and "
                                    + pricing.currency(),
                            "error", "$.line_items[" + i + "]");
                }
                commonCurrency = pricing.currency();
            }
        }
    }

    private Map<String, Integer> extractSkuQuantities(List<UcpLineItemRequest> lineItems) {
        Map<String, Integer> quantities = new LinkedHashMap<>();
        for (UcpLineItemRequest item : lineItems) {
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
                            "error", "$.line_items");
                }
                return (int) sum;
            });
        }
        return quantities;
    }

    private UcpCartResponse buildCartResponse(CartOperationsPort.CartSnapshot snapshot) {
        return buildCartResponse(snapshot, false);
    }

    private UcpCartResponse buildCartResponse(CartOperationsPort.CartSnapshot snapshot,
            boolean tolerateUnavailable) {
        List<String> skuIds = new ArrayList<>(snapshot.items().keySet());
        Map<String, PricingQueryPort.SkuPricing> pricingMap = skuIds.isEmpty() ? Map.of()
                : pricingPort.resolvePricing(skuIds);

        String currency = protocolPolicy.marketCurrency();
        String resolvedCurrency = null;
        List<UcpLineItemResponse> lineItemResponses = new ArrayList<>();
        long calculatedSubtotal = 0;
        int itemIndex = 1;

        for (Map.Entry<String, Integer> entry : snapshot.items().entrySet()) {
            String skuId = entry.getKey();
            int qty = entry.getValue();
            PricingQueryPort.SkuPricing pricing = pricingMap.get(skuId);

            String title = "Product Item";
            String imageUrl = null;
            var productViewOpt = catalogQueryPort.findByProductOrSkuId(skuId);
            if (productViewOpt.isPresent()) {
                var productView = productViewOpt.get();
                title = productView.name();
                if (productView.imageUrls() != null && !productView.imageUrls().isEmpty()) {
                    imageUrl = productView.imageUrls().get(0);
                }
            }

            // A SKU that became unavailable or unpriced between add-to-cart and this
            // read must not be rendered at price 0, except on Cancel Cart where the cart is
            // returned as it stood and then deleted.
            boolean priced = pricing != null && pricing.active() && pricing.price() != null;
            if (!priced && !tolerateUnavailable) {
                throw new UcpProtocolException(400, "item_not_found",
                        "Item no longer available: " + skuId, "error", "$.line_items[].item.id");
            }
            if (priced && pricing.currency() != null) {
                if (resolvedCurrency != null && !resolvedCurrency.equalsIgnoreCase(pricing.currency())) {
                    throw new UcpProtocolException(400, "mixed_currency_not_supported",
                            "Cart contains items with mixed currencies: " + resolvedCurrency + " and "
                                    + pricing.currency(),
                            "error", "$.line_items");
                }
                resolvedCurrency = pricing.currency();
            }
            long unitPriceMinor = priced ? toMinorUnits(pricing.price(),
                    resolvedCurrency != null ? resolvedCurrency : protocolPolicy.marketCurrency()) : 0L;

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

        List<UcpTotalResponse> cartTotals = List.of(
                UcpTotalResponse.subtotal(calculatedSubtotal),
                UcpTotalResponse.total(calculatedSubtotal));

        UcpResponseMetadata ucpMetadata = UcpResponseMetadata.success(UcpProtocolConstants.VERSION,
                CAP_CART, CAP_DISCOUNT);

        Instant expiresAtInstant = (snapshot.createdAt() != null ? snapshot.createdAt() : clock.instant())
                .plus(protocolPolicy.cartExpiry());

        if (resolvedCurrency != null) {
            currency = resolvedCurrency;
        }

        List<String> codes = snapshot.voucherCodes();
        Map<String, Object> discounts = null;
        if (!codes.isEmpty()) {
            discounts = new LinkedHashMap<>();
            discounts.put("codes", codes);
        }

        return new UcpCartResponse(
                ucpMetadata,
                snapshot.cartId(),
                currency,
                lineItemResponses,
                cartTotals,
                expiresAtInstant.toString(),
                null,
                discounts);
    }

    private void validateRequestSchema(String schemaUri, Object request) {
        if (schemaValidator == null || request == null) {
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
                    "Request failed schema validation: " + message, "error", null);
        }
    }

    private long toMinorUnits(BigDecimal price, String currency) {
        return UcpCurrencyUtil.toMinorUnits(price, currency);
    }

    private void validateResponseSchema(UcpCartResponse response) {
        try {
            schemaValidator.validate(
                    UcpProtocolConstants.SCHEMA_PREFIX + "shopping/discount.json#/$defs/dev.ucp.shopping.cart",
                    objectMapper.valueToTree(response));
        } catch (UcpProtocolException e) {
            throw e;
        } catch (Exception e) {
            throw new UcpProtocolException(500, "schema_validation_error",
                    "Generated cart response failed schema validation: " + e.getMessage(), "error");
        }
    }
}
