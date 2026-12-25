package com.aionn.ucp.infrastructure.webhook;

import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/** The order-event webhook target bound to a checkout, first writer wins. */
@Component
@RequiredArgsConstructor
class UcpCheckoutWebhookTargetStore {

    private final JdbcTemplate jdbcTemplate;

    Optional<String> find(String checkoutId) {
        if (checkoutId == null || checkoutId.isBlank()) {
            return Optional.empty();
        }
        return jdbcTemplate.query("""
                SELECT webhook_url
                  FROM ucp_checkout_webhook_targets
                 WHERE checkout_id = ?
                """,
                (rs, rowNum) -> rs.getString("webhook_url"),
                checkoutId).stream().findFirst();
    }

    void recordIfAbsent(String checkoutId, String webhookUrl) {
        if (checkoutId == null || checkoutId.isBlank() || webhookUrl == null || webhookUrl.isBlank()) {
            return;
        }
        jdbcTemplate.update("""
                INSERT INTO ucp_checkout_webhook_targets (checkout_id, webhook_url)
                VALUES (?, ?)
                ON CONFLICT (checkout_id) DO NOTHING
                """,
                checkoutId, webhookUrl);
    }
}
