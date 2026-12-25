package com.aionn.ucp.application.port.out;

import com.aionn.ucp.domain.model.UcpCheckoutSession;

/** Announces a newly placed order to the platform that completed the checkout. */
public interface UcpOrderCreatedNotifierPort {

    /**
     * Binds the order-event webhook target to the checkout from the platform profile (or checkout
     * context) of this request. First writer wins; kept for the checkout's lifetime so later
     * requests cannot redirect the order's events elsewhere. Never throws.
     */
    void bindWebhookTarget(UcpCheckoutSession session);

    /**
     * Durably queues the "order created" event for the checkout's bound target, then delivers it
     * right away. Called before the completed state is saved: if queueing throws, completion is not
     * saved and can be retried; once queued, the delivery poller retries it independently.
     */
    void orderCreated(UcpCheckoutSession completedSession);
}
