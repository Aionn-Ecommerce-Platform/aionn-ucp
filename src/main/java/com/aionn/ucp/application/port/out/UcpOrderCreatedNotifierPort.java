package com.aionn.ucp.application.port.out;

import com.aionn.ucp.domain.model.UcpCheckoutSession;

/** Announces a newly placed order to the platform that completed the checkout. */
public interface UcpOrderCreatedNotifierPort {

    /** Best effort: never throws, so a webhook problem cannot fail the completed checkout. */
    void orderCreated(UcpCheckoutSession completedSession);
}
