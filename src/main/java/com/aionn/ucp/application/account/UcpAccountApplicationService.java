package com.aionn.ucp.application.account;

import com.aionn.ucp.adapter.rest.dto.account.UcpAccountModels.MoneyView;
import com.aionn.ucp.adapter.rest.dto.account.UcpAccountModels.SavedPaymentMethodItem;
import com.aionn.ucp.adapter.rest.dto.account.UcpAccountModels.SavedPaymentMethodsResponse;
import com.aionn.ucp.adapter.rest.dto.account.UcpAccountModels.VoucherItem;
import com.aionn.ucp.adapter.rest.dto.account.UcpAccountModels.VoucherWalletResponse;
import com.aionn.ucp.application.port.out.commerce.SavedPaymentMethodQueryPort;
import com.aionn.ucp.application.port.out.commerce.VoucherWalletQueryPort;
import com.aionn.ucp.domain.exception.UcpProtocolException;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Locale;
import java.util.Set;

@Service
@RequiredArgsConstructor
public class UcpAccountApplicationService {

    private static final int DEFAULT_LIMIT = 20;
    private static final int MAX_LIMIT = 50;
    private static final Set<String> VOUCHER_STATUSES = Set.of(
            "CLAIMED", "RESERVED", "APPLIED", "RELEASED", "EXPIRED");

    private final SavedPaymentMethodQueryPort savedPaymentMethodQueryPort;
    private final VoucherWalletQueryPort voucherWalletQueryPort;

    public SavedPaymentMethodsResponse listPaymentMethods(String userId) {
        List<SavedPaymentMethodQueryPort.SavedPaymentMethod> methods =
                savedPaymentMethodQueryPort.listVerifiedForUser(userId);
        List<SavedPaymentMethodItem> items = methods == null ? List.of()
                : methods.stream()
                        .map(method -> new SavedPaymentMethodItem(
                                method.methodId(),
                                method.provider(),
                                method.last4Digits(),
                                method.status(),
                                method.verifiedAt() == null ? null : method.verifiedAt().toString()))
                        .toList();
        return new SavedPaymentMethodsResponse(items);
    }

    public VoucherWalletResponse listVouchers(String userId, String status, int page, int limit) {
        List<String> statuses = normalizeStatus(status);
        int safePage = Math.max(0, page);
        int safeLimit = limit <= 0 ? DEFAULT_LIMIT : Math.min(limit, MAX_LIMIT);
        VoucherWalletQueryPort.VoucherPage wallet =
                voucherWalletQueryPort.listVouchers(userId, statuses, safePage, safeLimit);
        List<VoucherWalletQueryPort.Voucher> content = wallet == null || wallet.content() == null
                ? List.of()
                : wallet.content();
        List<VoucherItem> vouchers = content.stream().map(UcpAccountApplicationService::toVoucherItem).toList();
        long total = wallet == null ? 0L : wallet.totalElements();
        return new VoucherWalletResponse(vouchers, total, safePage, safeLimit);
    }

    private static List<String> normalizeStatus(String status) {
        if (status == null || status.isBlank()) {
            return List.of();
        }
        String normalized = status.trim().toUpperCase(Locale.ROOT);
        if (!VOUCHER_STATUSES.contains(normalized)) {
            throw new UcpProtocolException(400, "invalid_request",
                    "Unsupported voucher status: " + status, "error", "$.status");
        }
        return List.of(normalized);
    }

    private static VoucherItem toVoucherItem(VoucherWalletQueryPort.Voucher voucher) {
        MoneyView discount = voucher.discountAmount() == null ? null
                : new MoneyView(voucher.discountAmount(), voucher.currency());
        MoneyView minOrder = voucher.minOrderValue() == null ? null
                : new MoneyView(voucher.minOrderValue(), voucher.currency());
        return new VoucherItem(
                voucher.code(),
                voucher.status(),
                voucher.scope(),
                voucher.type(),
                discount,
                minOrder,
                voucher.validUntil() == null ? null : voucher.validUntil().toString(),
                voucher.usable(),
                voucher.unusableReason());
    }
}
