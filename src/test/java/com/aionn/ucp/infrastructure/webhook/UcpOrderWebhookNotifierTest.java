package com.aionn.ucp.infrastructure.webhook;

import com.aionn.ucp.application.port.out.UcpPlatformProfilePort;
import com.aionn.ucp.application.port.out.UcpWebhookEvent;
import com.aionn.ucp.domain.model.UcpCheckoutSession;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class UcpOrderWebhookNotifierTest {

    private static final Instant NOW = Instant.parse("2026-12-25T00:00:00Z");
    private static final String PROFILE = "https://platform.example/profile.json";
    private static final String PLATFORM_HOOK = "https://platform.example/events/order";

    private final UcpOrderWebhookEvents events = mock(UcpOrderWebhookEvents.class);
    private final UcpWebhookDeliveryStore store = mock(UcpWebhookDeliveryStore.class);
    private final UcpWebhookDeliveryScheduler scheduler = mock(UcpWebhookDeliveryScheduler.class);
    private final UcpPlatformProfilePort profiles = mock(UcpPlatformProfilePort.class);
    private UcpOrderWebhookNotifier notifier;
    private MockHttpServletRequest request;

    @BeforeEach
    void setUp() {
        notifier = new UcpOrderWebhookNotifier(events, store, scheduler, Optional.of(profiles),
                Optional.of(Clock.fixed(NOW, ZoneOffset.UTC)));
        request = new MockHttpServletRequest("POST", "/ucp/v1/checkout-sessions/chk_1/complete");
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(request));
        when(events.event(anyString(), anyString(), anyString(), any(Instant.class)))
                .thenAnswer(inv -> Optional.of(new UcpWebhookEvent(inv.getArgument(0), inv.getArgument(1),
                        inv.getArgument(2), inv.getArgument(3), Map.of("id", inv.getArgument(2)))));
        when(store.enqueue(anyString(), any(UcpWebhookEvent.class), any(Instant.class))).thenReturn(true);
        when(profiles.fetch(PROFILE)).thenReturn(Optional.of(
                new UcpPlatformProfilePort.PlatformProfile(PROFILE, "2026-08-25", PLATFORM_HOOK)));
    }

    @AfterEach
    void tearDown() {
        RequestContextHolder.resetRequestAttributes();
    }

    private static UcpCheckoutSession completed(String orderId, Map<String, Object> context) {
        return new UcpCheckoutSession("chk_1", "ucp:guest:1", null, "completed", "VND", Map.of(), Map.of(),
                context, orderId, NOW, NOW, NOW.plusSeconds(3600));
    }

    @Test
    void queuesTheCreatedEventForTheProfilesWebhookAndDeliversItRightAway() {
        request.addHeader("UCP-Agent", "profile=\"" + PROFILE + "\"");

        notifier.orderCreated(completed("ord_1", Map.of()));

        ArgumentCaptor<UcpWebhookEvent> event = ArgumentCaptor.forClass(UcpWebhookEvent.class);
        ArgumentCaptor<Instant> pollerHold = ArgumentCaptor.forClass(Instant.class);
        verify(store).enqueue(eq(PLATFORM_HOOK), event.capture(), pollerHold.capture());
        assertThat(event.getValue().eventId()).isEqualTo(UcpOrderWebhookEvents.createdEventId("ord_1"));
        assertThat(event.getValue().eventType()).isEqualTo(UcpOrderWebhookEvents.ORDER_CREATED);
        assertThat(pollerHold.getValue()).isAfter(NOW);
        verify(scheduler, timeout(2000)).deliverNow(UcpOrderWebhookEvents.createdEventId("ord_1"));
    }

    @Test
    void mcpCallsNameTheirProfileInARequestAttribute() {
        request.setAttribute(UcpPlatformProfilePort.REQUEST_ATTRIBUTE, PROFILE);

        notifier.orderCreated(completed("ord_2", Map.of()));

        verify(store).enqueue(eq(PLATFORM_HOOK), any(UcpWebhookEvent.class), any(Instant.class));
    }

    @Test
    void fallsBackToAWebhookUrlInTheCheckoutContext() {
        notifier.orderCreated(completed("ord_3", Map.of("webhook_url", "https://ctx.example/hook")));

        verify(store).enqueue(eq("https://ctx.example/hook"), any(UcpWebhookEvent.class), any(Instant.class));
    }

    @Test
    void doesNothingWithoutTargetOrderOrWhenTheEventIsAlreadyQueued() {
        notifier.orderCreated(completed("ord_4", Map.of()));
        notifier.orderCreated(completed(null, Map.of()));
        notifier.orderCreated(null);
        verify(store, never()).enqueue(anyString(), any(UcpWebhookEvent.class), any(Instant.class));

        when(store.enqueue(anyString(), any(UcpWebhookEvent.class), any(Instant.class))).thenReturn(false);
        notifier.orderCreated(completed("ord_5", Map.of("webhook_url", "https://ctx.example/hook")));
        verify(scheduler, never()).deliverNow(anyString());
    }

    @Test
    void neverFailsTheCheckoutWhenQueueingFails() {
        when(store.enqueue(anyString(), any(UcpWebhookEvent.class), any(Instant.class)))
                .thenThrow(new IllegalStateException("database down"));

        notifier.orderCreated(completed("ord_6", Map.of("webhook_url", "https://ctx.example/hook")));

        verify(scheduler, never()).deliverNow(anyString());
    }
}
