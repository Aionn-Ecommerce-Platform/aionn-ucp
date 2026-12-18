INSERT INTO ucp_identity_links
    (link_id, platform_id, platform_subject, customer_id, status, scopes, linked_at, expires_at, metadata)
SELECT 'UCPLINK_' || lpad(i::text, 5, '0'),
       CASE WHEN i % 2 = 0 THEN 'shopify' ELSE 'tiktok-shop' END,
       'platform-subject-' || i,
       'demo-buyer-' || i,
       'ACTIVE',
       '["checkout:write","orders:read"]'::jsonb,
       NOW() - make_interval(days => i * 3),
       NOW() + INTERVAL '6 months',
       jsonb_build_object('source', 'demo', 'sequence', i)
  FROM generate_series(1, 10) AS i
ON CONFLICT (link_id) DO NOTHING;

INSERT INTO ucp_checkout_sessions
    (id, user_id, cart_id, status, currency, items, buyer, context, order_id,
     created_at, updated_at, expires_at, price_snapshot, payment, fulfillment,
     voucher_codes, version)
SELECT 'UCPSESS_' || lpad(i::text, 5, '0'),
       'demo-buyer-' || i,
       'CART_DEMO_' || lpad(i::text, 4, '0'),
       CASE i % 3 WHEN 0 THEN 'completed' WHEN 1 THEN 'incomplete' ELSE 'canceled' END,
       'VND',
       jsonb_build_object('sku-demo-' || i, 1),
       jsonb_build_object('email', 'buyer-' || i || '@example.test', 'name', 'Demo Buyer ' || i),
       jsonb_build_object('locale', 'vi-VN', 'source', 'ucp-demo'),
       CASE WHEN i % 3 = 0 THEN 'demo-order-' || i END,
       NOW() - make_interval(days => i % 6),
       NOW() - make_interval(days => i % 2),
       CASE WHEN i % 3 = 1 THEN NOW() + INTERVAL '1 hour' END,
       jsonb_build_object('subtotal', 250000, 'shipping', 30000, 'total', 280000),
       CASE WHEN i % 3 = 0 THEN jsonb_build_object('gateway', 'STRIPE', 'status', 'PAID') END,
       CASE WHEN i % 3 = 0 THEN jsonb_build_object('method', 'STANDARD', 'status', 'DELIVERED') END,
       CASE WHEN i % 3 = 0 THEN '["SHOP10-001"]'::jsonb END,
       1
  FROM generate_series(1, 10) AS i
ON CONFLICT (id) DO NOTHING;

INSERT INTO ucp_webhook_deliveries
    (delivery_id, event_type, order_id, webhook_url, payload, status,
     attempts, next_attempt_at, last_error, created_at, updated_at)
SELECT 'UCPDEL_' || lpad(i::text, 5, '0'),
       CASE WHEN i % 2 = 0 THEN 'order.updated' ELSE 'order.created' END,
       'demo-order-' || i,
       'https://merchant.example.test/ucp/webhook',
       jsonb_build_object(
           'event_id', 'UCPDEL_' || lpad(i::text, 5, '0'),
           'event_type', CASE WHEN i % 2 = 0 THEN 'order.updated' ELSE 'order.created' END,
           'order_id', 'demo-order-' || i,
           'data', jsonb_build_object('sequence', i)
       ),
       CASE WHEN i <= 7 THEN 'DELIVERED' ELSE 'DEAD' END,
       CASE WHEN i <= 7 THEN 1 ELSE 10 END,
       NOW(),
       CASE WHEN i > 7 THEN 'Webhook endpoint returned 500 after max retries' END,
       NOW() - make_interval(days => i % 10),
       NOW() - make_interval(days => i % 5)
  FROM generate_series(1, 10) AS i
ON CONFLICT (delivery_id) DO NOTHING;
