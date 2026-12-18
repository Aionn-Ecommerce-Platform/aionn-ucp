package com.aionn.ucp.domain.model;

import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class UcpCheckoutSessionTest {

    @Test
    void paymentActionStoresPlacedPriceSnapshot() {
        Instant now = Instant.parse("2026-09-18T10:00:00Z");
        UcpCheckoutSession session = new UcpCheckoutSession(
                "chk-1", "user-1", "cart-1", "completing", "USD", Map.of("sku-1", 1),
                null, null, null, now, now, now.plusSeconds(3600),
                Map.of("sku-1", 1000L), null, null, List.of(), 2L);

        UcpCheckoutSession pending = session.withPaymentAction(
                "ord-1", Map.of("_ucp_payment_id", "pay-1"), now.plusSeconds(5),
                Map.of("sku-1", 1050L));

        assertThat(pending.status()).isEqualTo("complete_in_progress");
        assertThat(pending.orderId()).isEqualTo("ord-1");
        assertThat(pending.priceSnapshot()).containsEntry("sku-1", 1050L);
        assertThat(pending.version()).isEqualTo(3L);
    }
}
