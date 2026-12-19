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
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.HttpHeaders;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;

import java.util.List;
import java.util.Map;
import java.util.Optional;

@RequiredArgsConstructor
public class HttpCommerceTransport implements CommerceTransport {

    private final RestClient commerceRestClient;

    @Override
    public List<CatalogQueryPort.ProductView> search(CatalogQueryPort.SearchCriteria criteria) {
        return commerceRestClient.post()
                .uri("/internal/ucp/catalog/search")
                .body(criteria)
                .retrieve()
                .body(new ParameterizedTypeReference<>() {
                });
    }

    @Override
    public Optional<CatalogQueryPort.ProductView> findCatalog(String id) {
        try {
            return Optional.ofNullable(commerceRestClient.get()
                    .uri("/internal/ucp/catalog/{id}", id)
                    .retrieve()
                    .body(CatalogQueryPort.ProductView.class));
        } catch (RestClientResponseException ex) {
            if (ex.getStatusCode().value() == 404) {
                return Optional.empty();
            }
            throw ex;
        }
    }

    @Override
    public CatalogQueryPort.LookupResult lookup(List<String> ids) {
        return commerceRestClient.post()
                .uri("/internal/ucp/catalog/lookup")
                .body(ids)
                .retrieve()
                .body(CatalogQueryPort.LookupResult.class);
    }

    @Override
    public Map<String, PricingQueryPort.SkuPricing> resolvePricing(List<String> skuIds) {
        return commerceRestClient.post()
                .uri("/internal/ucp/pricing/resolve")
                .body(skuIds)
                .retrieve()
                .body(new ParameterizedTypeReference<>() {
                });
    }

    @Override
    public Optional<CartOperationsPort.CartSnapshot> findCart(String cartId) {
        try {
            return Optional.ofNullable(commerceRestClient.get()
                    .uri("/internal/ucp/carts/{cartId}", cartId)
                    .retrieve()
                    .body(CartOperationsPort.CartSnapshot.class));
        } catch (RestClientResponseException ex) {
            if (ex.getStatusCode().value() == 404) {
                return Optional.empty();
            }
            throw ex;
        }
    }

    @Override
    public CartOperationsPort.CartSnapshot applyCartVoucher(String cartId, String userId, String voucherCode) {
        return commerceRestClient.post()
                .uri("/internal/ucp/carts/{cartId}/voucher", cartId)
                .body(new AionnCommerceClient.CartVoucherRequest(userId, voucherCode))
                .retrieve()
                .body(CartOperationsPort.CartSnapshot.class);
    }

    @Override
    public CartOperationsPort.CartSnapshot applyCartVouchers(String cartId, String userId,
            List<String> voucherCodes) {
        return commerceRestClient.post()
                .uri("/internal/ucp/carts/{cartId}/vouchers", cartId)
                .body(new AionnCommerceClient.CartVouchersRequest(userId, voucherCodes))
                .retrieve()
                .body(CartOperationsPort.CartSnapshot.class);
    }

    @Override
    public CartOperationsPort.CartSnapshot saveCart(String cartId, String userId, Map<String, Integer> items) {
        return commerceRestClient.post()
                .uri("/internal/ucp/carts/{cartId}", cartId)
                .body(new AionnCommerceClient.CartSaveRequest(userId, items))
                .retrieve()
                .body(CartOperationsPort.CartSnapshot.class);
    }

    @Override
    public CartOperationsPort.CartSnapshot clearCart(String cartId, String userId) {
        return commerceRestClient.delete()
                .uri(uri -> uri.path("/internal/ucp/carts/{cartId}").queryParam("userId", userId).build(cartId))
                .retrieve()
                .body(CartOperationsPort.CartSnapshot.class);
    }

    @Override
    public CheckoutQuotePort.Quote quote(CheckoutQuotePort.QuoteRequest request) {
        return commerceRestClient.post()
                .uri("/internal/ucp/checkout/quote")
                .body(request)
                .retrieve()
                .body(CheckoutQuotePort.Quote.class);
    }

    @Override
    public OrderPlacementPort.PlacedOrder place(OrderPlacementPort.PlaceCommand command) {
        return commerceRestClient.post()
                .uri("/internal/ucp/orders/headless")
                .body(command)
                .retrieve()
                .body(OrderPlacementPort.PlacedOrder.class);
    }

    @Override
    public PaymentInitiationPort.Result initiateSavedCardPayment(String orderId, String userId,
            String paymentMethodId, String returnUrl, String idempotencyKey) {
        return commerceRestClient.post()
                .uri("/internal/ucp/payments/initiate-saved")
                .body(new AionnCommerceClient.SavedPaymentRequest(orderId, userId, paymentMethodId, "STRIPE",
                        idempotencyKey, returnUrl))
                .retrieve()
                .body(PaymentInitiationPort.Result.class);
    }

    @Override
    public List<SavedPaymentMethodQueryPort.SavedPaymentMethod> listPaymentMethods(String userId) {
        return commerceRestClient.get()
                .uri("/internal/ucp/users/{userId}/payment-methods", userId)
                .retrieve()
                .body(new ParameterizedTypeReference<>() {
                });
    }

    @Override
    public VoucherWalletQueryPort.VoucherPage listVouchers(String userId, List<String> statuses, int page,
            int limit) {
        return commerceRestClient.get()
                .uri(uriBuilder -> {
                    uriBuilder.path("/internal/ucp/users/{userId}/vouchers")
                            .queryParam("page", page)
                            .queryParam("limit", limit);
                    if (statuses != null) {
                        for (String status : statuses) {
                            uriBuilder.queryParam("status", status);
                        }
                    }
                    return uriBuilder.build(userId);
                })
                .retrieve()
                .body(VoucherWalletQueryPort.VoucherPage.class);
    }

    @Override
    public PaymentInitiationPort.Result initiateVnpayPayment(String orderId, String userId, String returnUrl,
            String idempotencyKey) {
        try {
            return commerceRestClient.post()
                    .uri("/internal/ucp/payments/initiate-redirect")
                    .body(new AionnCommerceClient.RedirectPaymentRequest(orderId, userId, "VNPAY", idempotencyKey,
                            returnUrl))
                    .retrieve()
                    .body(PaymentInitiationPort.Result.class);
        } catch (RestClientResponseException ex) {
            int status = ex.getStatusCode().value();
            if (status >= 400 && status < 500 && status != 408 && status != 429) {
                return new PaymentInitiationPort.Result(
                        null, "FAILED", false, null, null, "VNPAY_INITIATION_REJECTED",
                        "VNPay payment could not be initiated");
            }
            throw ex;
        }
    }

    @Override
    public PaymentInitiationPort.Result syncPayment(String paymentId, String userId) {
        return commerceRestClient.post()
                .uri(uri -> uri.path("/internal/ucp/payments/{paymentId}/sync")
                        .queryParam("userId", userId).build(paymentId))
                .retrieve()
                .body(PaymentInitiationPort.Result.class);
    }

    @Override
    public void cancelPendingForOrder(String orderId, String reasonCode, String reason) {
        commerceRestClient.post()
                .uri("/internal/ucp/payments/cancel-pending")
                .body(new AionnCommerceClient.CancelPendingPaymentRequest(orderId, reasonCode, reason))
                .retrieve()
                .toBodilessEntity();
    }

    @Override
    public Optional<OrderSnapshotQueryPort.OrderSnapshot> findOrder(String orderId) {
        try {
            return Optional.ofNullable(commerceRestClient.get()
                    .uri("/internal/ucp/orders/{orderId}", orderId)
                    .retrieve()
                    .body(OrderSnapshotQueryPort.OrderSnapshot.class));
        } catch (RestClientResponseException ex) {
            if (ex.getStatusCode().value() == 404) {
                return Optional.empty();
            }
            throw ex;
        }
    }

    @Override
    public Optional<AddressLookupPort.ResolvedAddress> resolveAddress(String countryCode, String province,
            String locality) {
        try {
            return Optional.ofNullable(commerceRestClient.get()
                    .uri(uri -> uri.path("/internal/ucp/address/resolve")
                            .queryParam("countryCode", countryCode)
                            .queryParam("province", province)
                            .queryParam("locality", locality)
                            .build())
                    .retrieve()
                    .body(AddressLookupPort.ResolvedAddress.class));
        } catch (RestClientResponseException ex) {
            if (ex.getStatusCode().value() == 404) {
                return Optional.empty();
            }
            throw ex;
        }
    }

    @Override
    public Optional<AgentCredentialPort.AgentCredential> authenticateAgent(String apiKey) {
        try {
            return Optional.ofNullable(commerceRestClient.post()
                    .uri("/internal/ucp/agents/authenticate")
                    .header("X-UCP-Api-Key", apiKey)
                    .retrieve()
                    .body(AgentCredentialPort.AgentCredential.class));
        } catch (RestClientResponseException ex) {
            if (ex.getStatusCode().value() == 401) {
                return Optional.empty();
            }
            throw ex;
        }
    }

    @Override
    public boolean hasRole(String userId, String role) {
        RoleResponse response = commerceRestClient.get()
                .uri("/internal/ucp/users/{userId}/roles/{role}", userId, role)
                .retrieve()
                .body(RoleResponse.class);
        return response != null && response.allowed();
    }

    @Override
    public Optional<AionnCommerceClient.AuthUser> authenticateBuyer(String authorization) {
        try {
            return Optional.ofNullable(commerceRestClient.get()
                    .uri("/internal/ucp/auth/me")
                    .header(HttpHeaders.AUTHORIZATION, authorization)
                    .retrieve()
                    .body(AionnCommerceClient.AuthUser.class));
        } catch (RestClientResponseException ex) {
            if (ex.getStatusCode().value() == 401 || ex.getStatusCode().value() == 403) {
                return Optional.empty();
            }
            throw ex;
        }
    }

    private record RoleResponse(boolean allowed) {
    }
}
