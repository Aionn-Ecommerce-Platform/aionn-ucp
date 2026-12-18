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
import com.aionn.ucp.application.port.out.commerce.UserRoleQueryPort;
import com.aionn.ucp.application.port.out.commerce.VoucherWalletQueryPort;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;

@Configuration
@RequiredArgsConstructor
public class AionnCommerceAdapters {

    private final AionnCommerceClient client;

    @Bean
    public CatalogQueryPort catalogQueryPort() {
        return new CatalogQueryPort() {
            @Override
            public List<ProductView> search(SearchCriteria criteria) {
                return client.search(criteria);
            }

            @Override
            public Optional<ProductView> findByProductOrSkuId(String id) {
                return client.findCatalog(id);
            }

            @Override
            public LookupResult lookupByProductOrSkuIds(List<String> ids) {
                return client.lookup(ids);
            }
        };
    }

    @Bean
    public PricingQueryPort pricingQueryPort() {
        return client::resolvePricing;
    }

    @Bean
    public CartOperationsPort cartOperationsPort() {
        return new CartOperationsPort() {
            @Override
            public CartSnapshot getOrCreateCart(String cartId, String userId) {
                return client.findCart(cartId)
                        .orElseGet(() -> client.saveCart(cartId, userId, Map.of()));
            }

            @Override
            public Optional<CartSnapshot> findCartById(String cartId) {
                return client.findCart(cartId);
            }

            @Override
            public CartSnapshot saveCartItems(String cartId, String userId, Map<String, Integer> skuQuantities) {
                return client.saveCart(cartId, userId, skuQuantities);
            }

            @Override
            public CartSnapshot applyVoucher(String cartId, String userId, String voucherCode) {
                return client.applyCartVoucher(cartId, userId, voucherCode);
            }

            @Override
            public CartSnapshot applyVoucherCodes(String cartId, String userId, List<String> voucherCodes) {
                return client.applyCartVouchers(cartId, userId, voucherCodes);
            }

            @Override
            public CartSnapshot clearCart(String cartId, String userId) {
                return client.clearCart(cartId, userId);
            }

            @Override
            public void removeSkuFromCarts(Collection<String> skuIds) {
                throw new UnsupportedOperationException("removeSkuFromCarts is not part of the UCP surface");
            }
        };
    }

    @Bean
    public CheckoutQuotePort checkoutQuotePort() {
        return client::quote;
    }

    @Bean
    public OrderPlacementPort orderPlacementPort() {
        return client::place;
    }

    @Bean
    public PaymentInitiationPort paymentInitiationPort() {
        return new PaymentInitiationPort() {
            @Override
            public Result initiateSavedCardPayment(String orderId, String userId, String paymentMethodId,
                    String returnUrl, String idempotencyKey) {
                return client.initiateSavedCardPayment(orderId, userId, paymentMethodId, returnUrl, idempotencyKey);
            }

            @Override
            public Result initiateVnpayPayment(String orderId, String userId, String returnUrl,
                    String idempotencyKey) {
                return client.initiateVnpayPayment(orderId, userId, returnUrl, idempotencyKey);
            }

            @Override
            public Result syncPayment(String paymentId, String userId) {
                return client.syncPayment(paymentId, userId);
            }

            @Override
            public void cancelPendingForOrder(String orderId, String reasonCode, String reason) {
                client.cancelPendingForOrder(orderId, reasonCode, reason);
            }
        };
    }

    @Bean
    public OrderSnapshotQueryPort orderSnapshotQueryPort() {
        return client::findOrder;
    }

    @Bean
    public AddressLookupPort addressLookupPort() {
        return new AddressLookupPort() {
            @Override
            public Optional<ResolvedAddress> resolve(String provinceCode, String districtCode, String wardCode) {
                return Optional.empty();
            }

            @Override
            public Optional<ResolvedAddress> resolveByNames(String countryCode, String province, String locality) {
                return client.resolveAddress(countryCode, province, locality);
            }

            @Override
            public Optional<ResolvedProvince> resolveProvince(String provinceCode) {
                return Optional.empty();
            }
        };
    }

    @Bean
    public AgentCredentialPort agentCredentialPort() {
        return client::authenticateAgent;
    }

    @Bean
    public UserRoleQueryPort userRoleQueryPort() {
        return client::hasRole;
    }

    @Bean
    public SavedPaymentMethodQueryPort savedPaymentMethodQueryPort() {
        return client::listPaymentMethods;
    }

    @Bean
    public VoucherWalletQueryPort voucherWalletQueryPort() {
        return client::listVouchers;
    }
}
