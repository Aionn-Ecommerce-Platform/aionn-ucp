-- Where order events for a checkout go. Chosen once, when the checkout is created, from the
-- platform profile (dev.ucp.shopping.order config.webhook_url) or the checkout context, so the
-- recipient is bound to the platform that opened the checkout rather than to whichever request
-- happens to complete it later.
CREATE TABLE ucp_checkout_webhook_targets (
    checkout_id VARCHAR(80) PRIMARY KEY,
    webhook_url TEXT        NOT NULL,
    created_at  TIMESTAMPTZ NOT NULL DEFAULT NOW()
);
