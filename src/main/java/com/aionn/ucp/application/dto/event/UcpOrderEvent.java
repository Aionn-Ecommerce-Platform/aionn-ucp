package com.aionn.ucp.application.dto.event;

import java.time.Instant;
import java.util.Map;

public record UcpOrderEvent(
        String eventId,
        String eventType,
        String orderId,
        Instant occurredAt,
        Map<String, Object> payload) {
}
