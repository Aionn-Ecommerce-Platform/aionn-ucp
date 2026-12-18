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
import org.springframework.http.HttpHeaders;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

@Component
@RequiredArgsConstructor
public class AionnCommerceClient {

    private final RestClient commerceRestClient;

    public List<CatalogQueryPort.ProductView> search(CatalogQueryPort.SearchCriteria criteria) {
        return commerceRestClient.post()
                .uri("/internal/ucp/catalog/search")
                .body(criteria)
                .retrieve()
                .body(new org.springframework.core.ParameterizedTypeReference<>() {
                });
    }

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

    public CatalogQueryPort.LookupResult lookup(List<String> ids) {
        return commerceRestClient.post()
                .uri("/internal/ucp/catalog/lookup")
                .body(ids)
                .retrieve()
                .body(CatalogQueryPort.LookupResult.class);
    }

    public Map<String, PricingQueryPort.SkuPricing> resolvePricing(List<String> skuIds) {
        return commerceRestClient.post()
                .uri("/internal/ucp/pricing/resolve")
                .body(skuIds)
                .retrieve()
                .body(new org.springframework.core.ParameterizedTypeReference<>() {
                });
    }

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

    public CartOperationsPort.CartSnapshot applyCartVoucher(String cartId, String userId, String voucherCode) {
        return commerceRestClient.post()
                .uri("/internal/ucp/carts/{cartId}/voucher", cartId)
                .body(new CartVoucherRequest(userId, voucherCode))
                .retrieve()
                .body(CartOperationsPort.CartSnapshot.class);
    }

    public CartOperationsPort.CartSnapshot applyCartVouchers(String cartId, String userId,
            List<String> voucherCodes) {
        return commerceRestClient.post()
                .uri("/internal/ucp/carts/{cartId}/vouchers", cartId)
                .body(new CartVouchersRequest(userId, voucherCodes))
                .retrieve()
                .body(CartOperationsPort.CartSnapshot.class);
    }

    public CartOperationsPort.CartSnapshot saveCart(String cartId, String userId,
            Map<String, Integer> items) {
        return commerceRestClient.post()
                .uri("/internal/ucp/carts/{cartId}", cartId)
                .body(new CartSaveRequest(userId, items))
                .retrieve()
                .body(CartOperationsPort.CartSnapshot.class);
    }

    public CartOperationsPort.CartSnapshot clearCart(String cartId, String userId) {
        return commerceRestClient.delete()
                .uri(uri -> uri.path("/internal/ucp/carts/{cartId}").queryParam("userId", userId).build(cartId))
                .retrieve()
                .body(CartOperationsPort.CartSnapshot.class);
    }

    public CheckoutQuotePort.Quote quote(CheckoutQuotePort.QuoteRequest request) {
        return commerceRestClient.post()
                .uri("/internal/ucp/checkout/quote")
                .body(request)
                .retrieve()
                .body(CheckoutQuotePort.Quote.class);
    }

    public OrderPlacementPort.PlacedOrder place(OrderPlacementPort.PlaceCommand command) {
        return commerceRestClient.post()
                .uri("/internal/ucp/orders/headless")
                .body(command)
                .retrieve()
                .body(OrderPlacementPort.PlacedOrder.class);
    }

    public PaymentInitiationPort.Result initiateSavedCardPayment(String orderId, String userId,
            String paymentMethodId, String returnUrl, String idempotencyKey) {
        try {
            return commerceRestClient.post()
                    .uri("/internal/ucp/payments/initiate-saved")
                    .body(new SavedPaymentRequest(orderId, userId, paymentMethodId, "STRIPE", idempotencyKey,
                            returnUrl))
                    .retrieve()
                    .body(PaymentInitiationPort.Result.class);
        } catch (RestClientResponseException ex) {
            int status = ex.getStatusCode().value();
            // Terminal client errors become FAILED results so checkout cancels and reconciles;
            // timeouts, throttling and 5xx stay retryable for the agent.
            if (status >= 400 && status < 500 && status != 408 && status != 429) {
                return new PaymentInitiationPort.Result(
                        null, "FAILED", false, null, null, "STRIPE_INITIATION_REJECTED",
                        "Saved card payment could not be initiated");
            }
            throw ex;
        }
    }

    public List<SavedPaymentMethodQueryPort.SavedPaymentMethod> listPaymentMethods(String userId) {
        return commerceRestClient.get()
                .uri("/internal/ucp/users/{userId}/payment-methods", userId)
                .retrieve()
                .body(new org.springframework.core.ParameterizedTypeReference<>() {
                });
    }

    public VoucherWalletQueryPort.VoucherPage listVouchers(String userId, List<String> statuses,
            int page, int limit) {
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

    public PaymentInitiationPort.Result initiateVnpayPayment(String orderId, String userId, String returnUrl,
            String idempotencyKey) {
        try {
            return commerceRestClient.post()
                    .uri("/internal/ucp/payments/initiate-redirect")
                    .body(new RedirectPaymentRequest(orderId, userId, "VNPAY", idempotencyKey, returnUrl))
                    .retrieve()
                    .body(PaymentInitiationPort.Result.class);
        } catch (RestClientResponseException ex) {
            int status = ex.getStatusCode().value();
            // Terminal client errors become FAILED results so checkout cancels and reconciles;
            // timeouts, throttling and 5xx stay retryable for the agent.
            if (status >= 400 && status < 500 && status != 408 && status != 429) {
                return new PaymentInitiationPort.Result(
                        null, "FAILED", false, null, null, "VNPAY_INITIATION_REJECTED",
                        "VNPay payment could not be initiated");
            }
            throw ex;
        }
    }

    public PaymentInitiationPort.Result syncPayment(String paymentId, String userId) {
        return commerceRestClient.post()
                .uri(uri -> uri.path("/internal/ucp/payments/{paymentId}/sync")
                        .queryParam("userId", userId).build(paymentId))
                .retrieve()
                .body(PaymentInitiationPort.Result.class);
    }

    public void cancelPendingForOrder(String orderId, String reasonCode, String reason) {
        commerceRestClient.post()
                .uri("/internal/ucp/payments/cancel-pending")
                .body(new CancelPendingPaymentRequest(orderId, reasonCode, reason))
                .retrieve()
                .toBodilessEntity();
    }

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

    public Optional<AddressLookupPort.ResolvedAddress> resolveAddress(String countryCode,
            String province, String locality) {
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

    public boolean hasRole(String userId, String role) {
        RoleResponse response = commerceRestClient.get()
                .uri("/internal/ucp/users/{userId}/roles/{role}", userId, role)
                .retrieve()
                .body(RoleResponse.class);
        return response != null && response.allowed();
    }

    public Optional<AuthUser> authenticateBuyer(String authorization) {
        try {
            return Optional.ofNullable(commerceRestClient.get()
                    .uri("/internal/ucp/auth/me")
                    .header(HttpHeaders.AUTHORIZATION, authorization)
                    .retrieve()
                    .body(AuthUser.class));
        } catch (RestClientResponseException ex) {
            if (ex.getStatusCode().value() == 401 || ex.getStatusCode().value() == 403) {
                return Optional.empty();
            }
            throw ex;
        }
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
