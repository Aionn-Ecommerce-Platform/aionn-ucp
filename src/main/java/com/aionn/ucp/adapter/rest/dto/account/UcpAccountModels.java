package com.aionn.ucp.adapter.rest.dto.account;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;

import java.math.BigDecimal;
import java.util.List;

public final class UcpAccountModels {

    private UcpAccountModels() {
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record SavedPaymentMethodsResponse(
            @JsonProperty("payment_methods") List<SavedPaymentMethodItem> paymentMethods) {
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record SavedPaymentMethodItem(
            @JsonProperty("id") String id,
            @JsonProperty("brand") String brand,
            @JsonProperty("last4") String last4,
            @JsonProperty("status") String status,
            @JsonProperty("verified_at") String verifiedAt) {
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record VoucherWalletResponse(
            @JsonProperty("vouchers") List<VoucherItem> vouchers,
            @JsonProperty("total") long total,
            @JsonProperty("page") int page,
            @JsonProperty("limit") int limit) {
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record MoneyView(
            @JsonProperty("amount") BigDecimal amount,
            @JsonProperty("currency") String currency) {
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record VoucherItem(
            @JsonProperty("code") String code,
            @JsonProperty("status") String status,
            @JsonProperty("scope") String scope,
            @JsonProperty("type") String type,
            @JsonProperty("discount_amount") MoneyView discountAmount,
            @JsonProperty("min_order_value") MoneyView minOrderValue,
            @JsonProperty("valid_until") String validUntil,
            @JsonProperty("usable") boolean usable,
            @JsonProperty("unusable_reason") String unusableReason) {
    }
}
