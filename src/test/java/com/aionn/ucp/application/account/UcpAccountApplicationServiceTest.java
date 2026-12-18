package com.aionn.ucp.application.account;

import com.aionn.ucp.adapter.rest.dto.account.UcpAccountModels.SavedPaymentMethodsResponse;
import com.aionn.ucp.adapter.rest.dto.account.UcpAccountModels.VoucherWalletResponse;
import com.aionn.ucp.application.port.out.commerce.SavedPaymentMethodQueryPort;
import com.aionn.ucp.application.port.out.commerce.VoucherWalletQueryPort;
import com.aionn.ucp.domain.exception.UcpProtocolException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class UcpAccountApplicationServiceTest {

    @Mock
    private SavedPaymentMethodQueryPort savedPaymentMethodQueryPort;
    @Mock
    private VoucherWalletQueryPort voucherWalletQueryPort;

    @Test
    void listsSavedCardsAsBrandAndLast4() {
        Instant verifiedAt = Instant.parse("2026-10-01T00:00:00Z");
        when(savedPaymentMethodQueryPort.listVerifiedForUser("user-1"))
                .thenReturn(List.of(new SavedPaymentMethodQueryPort.SavedPaymentMethod(
                        "method-1", "VISA", "4242", "VERIFIED", verifiedAt)));
        UcpAccountApplicationService service = new UcpAccountApplicationService(
                savedPaymentMethodQueryPort, voucherWalletQueryPort);

        SavedPaymentMethodsResponse response = service.listPaymentMethods("user-1");

        assertThat(response.paymentMethods()).hasSize(1);
        assertThat(response.paymentMethods().get(0).id()).isEqualTo("method-1");
        assertThat(response.paymentMethods().get(0).brand()).isEqualTo("VISA");
        assertThat(response.paymentMethods().get(0).last4()).isEqualTo("4242");
        assertThat(response.paymentMethods().get(0).verifiedAt()).isEqualTo(verifiedAt.toString());
        verify(savedPaymentMethodQueryPort).listVerifiedForUser("user-1");
    }

    @Test
    void handlesMissingSavedCards() {
        when(savedPaymentMethodQueryPort.listVerifiedForUser("user-1")).thenReturn(null);
        UcpAccountApplicationService service = new UcpAccountApplicationService(
                savedPaymentMethodQueryPort, voucherWalletQueryPort);

        SavedPaymentMethodsResponse response = service.listPaymentMethods("user-1");

        assertThat(response.paymentMethods()).isEmpty();
    }

    @Test
    void mapsVoucherWalletWithNormalizedStatusAndPaging() {
        Instant validUntil = Instant.parse("2026-12-31T00:00:00Z");
        VoucherWalletQueryPort.Voucher voucher = new VoucherWalletQueryPort.Voucher(
                "SAVE10", "CLAIMED", "PLATFORM", "ORDER_DISCOUNT",
                new BigDecimal("10000"), "VND", new BigDecimal("50000"), validUntil, true, null);
        when(voucherWalletQueryPort.listVouchers("user-1", List.of("CLAIMED"), 2, 50))
                .thenReturn(new VoucherWalletQueryPort.VoucherPage(List.of(voucher), 5L));
        UcpAccountApplicationService service = new UcpAccountApplicationService(
                savedPaymentMethodQueryPort, voucherWalletQueryPort);

        VoucherWalletResponse response = service.listVouchers("user-1", " claimed ", 2, 500);

        assertThat(response.total()).isEqualTo(5L);
        assertThat(response.page()).isEqualTo(2);
        assertThat(response.limit()).isEqualTo(50);
        assertThat(response.vouchers()).hasSize(1);
        var item = response.vouchers().get(0);
        assertThat(item.code()).isEqualTo("SAVE10");
        assertThat(item.discountAmount().amount()).isEqualByComparingTo("10000");
        assertThat(item.discountAmount().currency()).isEqualTo("VND");
        assertThat(item.minOrderValue().amount()).isEqualByComparingTo("50000");
        assertThat(item.validUntil()).isEqualTo(validUntil.toString());
        assertThat(item.usable()).isTrue();
        verify(voucherWalletQueryPort).listVouchers("user-1", List.of("CLAIMED"), 2, 50);
    }

    @Test
    void defaultsLimitAndPageAndSkipsNullMoneyViews() {
        VoucherWalletQueryPort.Voucher voucher = new VoucherWalletQueryPort.Voucher(
                "SHIPFREE", "CLAIMED", "PLATFORM", "FREE_SHIPPING",
                null, null, null, null, false, "voucher-not-usable");
        when(voucherWalletQueryPort.listVouchers("user-1", List.of(), 0, 20))
                .thenReturn(new VoucherWalletQueryPort.VoucherPage(List.of(voucher), 1L));
        UcpAccountApplicationService service = new UcpAccountApplicationService(
                savedPaymentMethodQueryPort, voucherWalletQueryPort);

        VoucherWalletResponse response = service.listVouchers("user-1", null, -1, 0);

        assertThat(response.page()).isZero();
        assertThat(response.limit()).isEqualTo(20);
        assertThat(response.vouchers().get(0).discountAmount()).isNull();
        assertThat(response.vouchers().get(0).minOrderValue()).isNull();
        assertThat(response.vouchers().get(0).usable()).isFalse();
        assertThat(response.vouchers().get(0).unusableReason()).isEqualTo("voucher-not-usable");
    }

    @Test
    void rejectsUnsupportedVoucherStatus() {
        UcpAccountApplicationService service = new UcpAccountApplicationService(
                savedPaymentMethodQueryPort, voucherWalletQueryPort);

        assertThatThrownBy(() -> service.listVouchers("user-1", "bogus", 0, 20))
                .isInstanceOf(UcpProtocolException.class)
                .satisfies(ex -> {
                    var protocolEx = (UcpProtocolException) ex;
                    assertThat(protocolEx.getStatusCode()).isEqualTo(400);
                    assertThat(protocolEx.getErrorCode()).isEqualTo("invalid_request");
                });
    }
}
