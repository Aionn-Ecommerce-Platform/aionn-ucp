package com.aionn.ucp.application.port.out.commerce;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

public interface VoucherWalletQueryPort {

    VoucherPage listVouchers(String userId, List<String> statuses, int page, int limit);

    record VoucherPage(List<Voucher> content, long totalElements) {
    }

    record Voucher(
            String code,
            String status,
            String scope,
            String type,
            BigDecimal discountAmount,
            String currency,
            BigDecimal minOrderValue,
            Instant validUntil,
            boolean usable,
            String unusableReason) {
    }
}
