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

import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Outbound transport contract between UCP and the commerce backend.
 * Implementations: REST (legacy, default) and gRPC (same contract for modulith/microservices).
 */
public interface CommerceTransport {

    List<CatalogQueryPort.ProductView> search(CatalogQueryPort.SearchCriteria criteria);

    Optional<CatalogQueryPort.ProductView> findCatalog(String id);

    CatalogQueryPort.LookupResult lookup(List<String> ids);

    Map<String, PricingQueryPort.SkuPricing> resolvePricing(List<String> skuIds);

    Optional<CartOperationsPort.CartSnapshot> findCart(String cartId);

    CartOperationsPort.CartSnapshot applyCartVoucher(String cartId, String userId, String voucherCode);

    CartOperationsPort.CartSnapshot applyCartVouchers(String cartId, String userId, List<String> voucherCodes);

    CartOperationsPort.CartSnapshot saveCart(String cartId, String userId, Map<String, Integer> items);

    CartOperationsPort.CartSnapshot clearCart(String cartId, String userId);

    CheckoutQuotePort.Quote quote(CheckoutQuotePort.QuoteRequest request);

    OrderPlacementPort.PlacedOrder place(OrderPlacementPort.PlaceCommand command);

    PaymentInitiationPort.Result initiateSavedCardPayment(String orderId, String userId, String paymentMethodId,
            String returnUrl, String idempotencyKey);

    List<SavedPaymentMethodQueryPort.SavedPaymentMethod> listPaymentMethods(String userId);

    VoucherWalletQueryPort.VoucherPage listVouchers(String userId, List<String> statuses, int page, int limit);

    PaymentInitiationPort.Result initiateVnpayPayment(String orderId, String userId, String returnUrl,
            String idempotencyKey);

    PaymentInitiationPort.Result syncPayment(String paymentId, String userId);

    void cancelPendingForOrder(String orderId, String reasonCode, String reason);

    Optional<OrderSnapshotQueryPort.OrderSnapshot> findOrder(String orderId);

    Optional<AddressLookupPort.ResolvedAddress> resolveAddress(String countryCode, String province, String locality);

    Optional<AgentCredentialPort.AgentCredential> authenticateAgent(String apiKey);

    boolean hasRole(String userId, String role);

    Optional<AionnCommerceClient.AuthUser> authenticateBuyer(String authorization);
}
