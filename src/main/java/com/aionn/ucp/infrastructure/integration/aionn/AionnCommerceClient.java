package com.aionn.ucp.infrastructure.integration.aionn;

import com.aionn.ucp.application.port.out.commerce.AddressLookupPort;
import com.aionn.ucp.application.port.out.commerce.AgentCredentialPort;
import com.aionn.ucp.application.port.out.commerce.CartOperationsPort;
import com.aionn.ucp.application.port.out.commerce.CatalogQueryPort;
import com.aionn.ucp.application.port.out.commerce.CheckoutQuotePort;
import com.aionn.ucp.application.port.out.commerce.OrderPlacementPort;
import com.aionn.ucp.application.port.out.commerce.OrderSnapshotQueryPort;
import com.aionn.ucp.application.port.out.commerce.PaymentInitiationPort;
import com.aionn.ucp.application.port.out.commerce.PricingQueryPort;
import com.aionn.ucp.application.port.out.commerce.SavedPaymentMethodQueryPort;
import com.aionn.ucp.application.port.out.commerce.VoucherWalletQueryPort;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Stable facade used by UCP application adapters/filters.
 * The underlying transport is selected by commerce.transport: http (default) or grpc.
 */
@Component
@RequiredArgsConstructor
public class AionnCommerceClient {

    private final CommerceTransport transport;

    public List<CatalogQueryPort.ProductView> search(CatalogQueryPort.SearchCriteria criteria) {
        return transport.search(criteria);
    }

    public Optional<CatalogQueryPort.ProductView> findCatalog(String id) {
        return transport.findCatalog(id);
    }

    public CatalogQueryPort.LookupResult lookup(List<String> ids) {
        return transport.lookup(ids);
    }

    public Map<String, PricingQueryPort.SkuPricing> resolvePricing(List<String> skuIds) {
        return transport.resolvePricing(skuIds);
    }

    public Optional<CartOperationsPort.CartSnapshot> findCart(String cartId) {
        return transport.findCart(cartId);
    }

    public CartOperationsPort.CartSnapshot applyCartVoucher(String cartId, String userId, String voucherCode) {
        return transport.applyCartVoucher(cartId, userId, voucherCode);
    }

    public CartOperationsPort.CartSnapshot applyCartVouchers(String cartId, String userId,
            List<String> voucherCodes) {
        return transport.applyCartVouchers(cartId, userId, voucherCodes);
    }

    public CartOperationsPort.CartSnapshot saveCart(String cartId, String userId, Map<String, Integer> items) {
        return transport.saveCart(cartId, userId, items);
    }

    public CartOperationsPort.CartSnapshot clearCart(String cartId, String userId) {
        return transport.clearCart(cartId, userId);
    }

    public CheckoutQuotePort.Quote quote(CheckoutQuotePort.QuoteRequest request) {
        return transport.quote(request);
    }

    public OrderPlacementPort.PlacedOrder place(OrderPlacementPort.PlaceCommand command) {
        return transport.place(command);
    }

    public PaymentInitiationPort.Result initiateSavedCardPayment(String orderId, String userId,
            String paymentMethodId, String returnUrl, String idempotencyKey) {
        return transport.initiateSavedCardPayment(orderId, userId, paymentMethodId, returnUrl, idempotencyKey);
    }

    public List<SavedPaymentMethodQueryPort.SavedPaymentMethod> listPaymentMethods(String userId) {
        return transport.listPaymentMethods(userId);
    }

    public VoucherWalletQueryPort.VoucherPage listVouchers(String userId, List<String> statuses, int page,
            int limit) {
        return transport.listVouchers(userId, statuses, page, limit);
    }

    public PaymentInitiationPort.Result initiateVnpayPayment(String orderId, String userId, String returnUrl,
            String idempotencyKey) {
        return transport.initiateVnpayPayment(orderId, userId, returnUrl, idempotencyKey);
    }

    public PaymentInitiationPort.Result syncPayment(String paymentId, String userId) {
        return transport.syncPayment(paymentId, userId);
    }

    public void cancelPendingForOrder(String orderId, String reasonCode, String reason) {
        transport.cancelPendingForOrder(orderId, reasonCode, reason);
    }

    public Optional<OrderSnapshotQueryPort.OrderSnapshot> findOrder(String orderId) {
        return transport.findOrder(orderId);
    }

    public Optional<AddressLookupPort.ResolvedAddress> resolveAddress(String countryCode, String province,
            String locality) {
        return transport.resolveAddress(countryCode, province, locality);
    }

    public Optional<AgentCredentialPort.AgentCredential> authenticateAgent(String apiKey) {
        return transport.authenticateAgent(apiKey);
    }

    public boolean hasRole(String userId, String role) {
        return transport.hasRole(userId, role);
    }

    public Optional<AuthUser> authenticateBuyer(String authorization) {
        return transport.authenticateBuyer(authorization);
    }

    public record CartSaveRequest(String userId, Map<String, Integer> items) {
    }

    public record CartVoucherRequest(String userId, String voucherCode) {
    }

    public record CartVouchersRequest(String userId, List<String> voucherCodes) {
    }

    public record SavedPaymentRequest(String orderId, String userId, String paymentMethodId, String gateway,
            String idempotencyKey, String returnUrl) {
    }

    public record RedirectPaymentRequest(String orderId, String userId, String gateway,
            String idempotencyKey, String returnUrl) {
    }

    public record CancelPendingPaymentRequest(String orderId, String reasonCode, String reason) {
    }

    public record RoleResponse(boolean allowed) {
    }

    public record AuthUser(String userId, List<String> roles) {
        public Set<String> roleSet() {
            return roles == null ? Set.of() : Set.copyOf(roles);
        }
    }
}
