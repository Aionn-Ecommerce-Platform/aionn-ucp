package com.aionn.ucp.infrastructure.webhook;

import com.aionn.ucp.application.port.out.UcpWebhookEvent;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.util.List;

@Component
@RequiredArgsConstructor
public class UcpWebhookDeliveryStore {

    private final JdbcTemplate jdbcTemplate;
    private final ObjectMapper objectMapper;

    public record PendingDelivery(String deliveryId, String webhookUrl, String payload, int attempts) {
    }

    public void enqueue(String webhookUrl, UcpWebhookEvent event) {
        enqueue(webhookUrl, event, null);
    }

    /**
     * Stores the delivery once per event id.
     *
     * @param firstAttemptAt when the poller may first pick it up; null for now. A caller that
     *                       delivers right away itself pushes this out so the poller does not send
     *                       the same event concurrently.
     * @return true when this call stored it, false when the event was already queued
     */
    public boolean enqueue(String webhookUrl, UcpWebhookEvent event, Instant firstAttemptAt) {
        try {
            return jdbcTemplate.update("""
                    INSERT INTO ucp_webhook_deliveries
                        (delivery_id, event_type, order_id, webhook_url, payload, next_attempt_at)
                    VALUES (?, ?, ?, ?, ?::jsonb, COALESCE(?, NOW()))
                    ON CONFLICT (delivery_id) DO NOTHING
                    """,
                    event.eventId(),
                    event.eventType(),
                    event.orderId(),
                    webhookUrl,
                    objectMapper.writeValueAsString(event),
                    firstAttemptAt == null ? null : java.sql.Timestamp.from(firstAttemptAt)) > 0;
        } catch (JsonProcessingException exception) {
            throw new IllegalArgumentException("Unable to serialize UCP webhook " + event.eventId(), exception);
        }
    }

    /** The pending delivery with this id, if it has not been delivered or given up on. */
    public java.util.Optional<PendingDelivery> findPendingById(String deliveryId) {
        return jdbcTemplate.query("""
                SELECT delivery_id, webhook_url, payload, attempts
                  FROM ucp_webhook_deliveries
                 WHERE delivery_id = ? AND status = 'PENDING'
                """,
                (rs, rowNum) -> toPending(rs),
                deliveryId).stream().findFirst();
    }

    /** Where this order's events go: the target its first event was sent to. */
    public java.util.Optional<String> findWebhookUrlForOrder(String orderId) {
        return jdbcTemplate.query("""
                SELECT webhook_url
                  FROM ucp_webhook_deliveries
                 WHERE order_id = ?
                 ORDER BY created_at
                 LIMIT 1
                """,
                (rs, rowNum) -> rs.getString("webhook_url"),
                orderId).stream().findFirst();
    }

    public List<PendingDelivery> findPending(int limit) {
        return jdbcTemplate.query("""
                SELECT delivery_id, webhook_url, payload, attempts
                  FROM ucp_webhook_deliveries
                 WHERE status = 'PENDING' AND next_attempt_at <= NOW()
                 ORDER BY created_at
                 LIMIT ?
                """,
                (rs, rowNum) -> toPending(rs),
                limit);
    }

    /**
     * Takes the immediate-delivery lease on a row that is still pending and not yet due for the
     * poller: pushes its next attempt out by the lease so the poller leaves it alone while this
     * sender works. Returns false when the row is not pending or the poller already owns it.
     */
    public boolean claimForImmediateDelivery(String deliveryId, Duration lease) {
        return jdbcTemplate.update("""
                UPDATE ucp_webhook_deliveries
                   SET next_attempt_at = NOW() + (? * INTERVAL '1 millisecond'), updated_at = NOW()
                 WHERE delivery_id = ? AND status = 'PENDING' AND next_attempt_at > NOW()
                """, Math.max(0L, lease.toMillis()), deliveryId) > 0;
    }

    // Terminal state is monotonic: a late or stale failure can never undo DELIVERED or DEAD.
    public void markDelivered(String deliveryId) {
        jdbcTemplate.update("""
                UPDATE ucp_webhook_deliveries
                   SET status = 'DELIVERED', updated_at = NOW(), last_error = NULL
                 WHERE delivery_id = ? AND status = 'PENDING'
                """, deliveryId);
    }

    public void markFailed(String deliveryId, int attempts, Instant nextAttemptAt, String error, boolean dead) {
        jdbcTemplate.update("""
                UPDATE ucp_webhook_deliveries
                   SET status = ?, attempts = ?, next_attempt_at = ?, last_error = ?, updated_at = NOW()
                 WHERE delivery_id = ? AND status = 'PENDING'
                """,
                dead ? "DEAD" : "PENDING",
                attempts,
                java.sql.Timestamp.from(nextAttemptAt),
                truncate(error),
                deliveryId);
    }

    private static PendingDelivery toPending(ResultSet rs) throws SQLException {
        return new PendingDelivery(
                rs.getString("delivery_id"),
                rs.getString("webhook_url"),
                rs.getString("payload"),
                rs.getInt("attempts"));
    }

    private static String truncate(String error) {
        if (error == null) {
            return null;
        }
        return error.length() <= 2000 ? error : error.substring(0, 2000);
    }
}
