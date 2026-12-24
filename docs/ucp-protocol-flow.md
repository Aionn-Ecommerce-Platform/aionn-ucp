# Universal Commerce Protocol (UCP) Integration & Flow Guide

## 1. Overview & Architectural Role

The **Universal Commerce Protocol (UCP)** adapter (`aionn-ucp`) is a **standalone interoperability service** in front of the Aionn commerce microservices. It enables external AI agents, autonomous buyers, and remote commerce platforms to interact with Aionn's commerce engine without bypassing domain rules. Its only commerce integration boundary is `aionn-ordering-service`.

```
       [ External AI Agent / UCP Client ]
                       │  HTTPS + REST / MCP (UCP 2026-08-25) via gateway
                       ▼
┌─────────────────────────────────────────────────────────┐
│                     aionn-ucp                         │
│  ┌───────────────────────────────────────────────────┐  │
│  │ UcpHeaderFilter (MDC, X-Request-Id, UCP-Agent)    │  │
│  └─────────────────────────┬─────────────────────────┘  │
│                            ▼                            │
│  ┌───────────────────────────────────────────────────┐  │
│  │ REST Controllers (Discovery, Cart, Checkout, etc) │  │
│  └─────────────────────────┬─────────────────────────┘  │
│                            ▼                            │
│  ┌───────────────────────────────────────────────────┐  │
│  │ Application Services & Schema Validation Pipeline │  │
│  │ (Pinned JSON Schema 2026-08-25, Offline Resolver) │  │
│  └─────────────────────────┬─────────────────────────┘  │
└────────────────────────────┼────────────────────────────┘
                             │ HTTP /internal/ucp/** or gRPC :9092
                             │ (ucp-commerce-contracts)
                             ▼
┌─────────────────────────────────────────────────────────┐
│              aionn-ordering-service                     │
│   /internal/ucp/** · UCP gRPC server · order lifecycle  │
└────────────────────────────┬────────────────────────────┘
                             │ contract ports
                             ▼
┌─────────────────────────────────────────────────────────┐
│  aionn microservices: catalog · inventory · promotion   │
│  payment · shipping · identity · notification           │
└─────────────────────────────────────────────────────────┘
```

---

## 2. End-to-End Agentic Commerce Flows

Below is the complete purchasing lifecycle through UCP:

```mermaid
sequenceDiagram
    autonumber
    actor Agent as External AI Agent
    participant UCP as aionn-ucp
    participant Val as Pinned Schema Validator
    participant Ord as aionn-ordering-service<br/>(internal UCP API)
    participant Target as Agent Webhook Endpoint

    %% 1. Discovery
    Note over Agent,Target: 1. Discovery Phase
    Agent->>UCP: GET /.well-known/ucp
    UCP-->>Agent: 200 OK (Advertised Capabilities & Endpoints)

    %% 2. Search & Catalog
    Note over Agent,Target: 2. Catalog Discovery
    Agent->>UCP: POST /ucp/v1/catalog/search { query: "smartphone" }
    UCP->>UCP: Bind request DTO + Bean Validation
    UCP->>Ord: /internal/ucp/catalog/search (HTTP or gRPC)
    Ord-->>UCP: Search Results
    UCP->>Val: Validate Response payload
    UCP-->>Agent: 200 OK (Product List with Canonical Schemas)

    %% 3. Cart Management
    Note over Agent,Target: 3. Cart Operations
    Agent->>UCP: POST /ucp/v1/carts (items: [sku, qty])
    UCP->>Ord: /internal/ucp/carts/{cartId} (HTTP or gRPC)
    Ord-->>UCP: Cart Snapshot (recalculated minor units)
    UCP-->>Agent: 201 Created (UCP Cart Snapshot)

    %% 4. Checkout Session
    Note over Agent,Target: 4. Checkout Negotiation
    Agent->>UCP: POST /ucp/v1/checkout-sessions (cart_id/line_items, context.webhook_url, ...)
    UCP->>Ord: POST /internal/ucp/checkout/quote (HTTP or gRPC)
    Ord-->>UCP: Quote (totals, discounts, availability)
    UCP->>UCP: Create & Persist Protocol Session State
    UCP-->>Agent: 201 Created (Session ID, Totals, Actions)

    %% 5. Complete Order
    Note over Agent,Target: 5. Headless Order Placement
    Agent->>UCP: POST /ucp/v1/checkout-sessions/{id}/complete
    UCP->>Ord: OrderPlacementPort.placeHeadless(...) via /internal/ucp/orders/headless (HTTP or gRPC)
    Ord->>Ord: Coordinate stock, vouchers, payment, shipping; create order + outbox event
    Ord-->>UCP: Order Reference ID
    UCP-->>Agent: 200 OK (Order Confirmation)

    %% 6. Async Webhook
    Note over Agent,Target: 6. Asynchronous Lifecycle Updates
    Ord->>UCP: POST /internal/ucp/events (OrderPlaced / OrderApproved / OrderShipped / ...)
    UCP->>Target: POST context.webhook_url (Order Event Payload)
    Target-->>UCP: 200 OK
```

---

## 3. Detailed Step-by-Step Interactions

### Flow 1: Business Profile Discovery

- **Endpoint**: `GET /.well-known/ucp`
- **Controller**: [`DiscoveryController`](../src/main/java/com/aionn/ucp/adapter/rest/controller/DiscoveryController.java)
- **Validation**: `BusinessProfileValidationPort` (`PinnedBusinessProfileValidator`) validates the generated profile against the pinned UCP schema at construction time and enforces UCP authority binding for every advertised capability and payment-handler `schema` URL; `UcpSigningPort` publishes the Ed25519 public JWK set when signing is configured.
- **Mechanism**:
  1. Reads service endpoint, active capability flags and signing keys from `UcpProperties` / `UcpSigningPort`.
  2. Builds the root discovery response for UCP protocol `2026-08-25`.
  3. Advertises the six implemented core capabilities (`cart`, `checkout`, `catalog.lookup`, `catalog.search`, `identity_linking`, `order`) when enabled via matching `aionn.ucp.capabilities.*` flags; when checkout is enabled it also advertises the Discount extension (`dev.ucp.shopping.discount`) and the Payment Authentication extension (`dev.ucp.common.payment.authentication`); remaining optional extensions are not advertised.
  4. Requires a nonblank `UCP_REST_ENDPOINT`; if it is blank, discovery returns no services, capabilities, or payment handlers even when the flags are enabled.
  5. Publishes the Stripe saved-card payment handler (`vn.id.tuantranpro.api.stripe_tokenizer`, `UCP_PAYMENT_HANDLER_ENVIRONMENT` controls the advertised `test`/`live` environment label), the VNPay hosted-page handler (`vn.id.tuantranpro.api.vnpay`) and the Cash on Delivery handler (`vn.id.tuantranpro.api.cod`), each with its config, spec and schema URLs.
  6. Advertises both transports for `dev.ucp.shopping`: REST (`<UCP_REST_ENDPOINT>`) and Streamable HTTP MCP (`<endpoint base>/mcp`, derived from `UCP_REST_ENDPOINT` by replacing a trailing `/v1` with `/mcp`).

### Flow 2: Identity Linking

UCP identity linking has two paths that share the same `ucp_identity_links` records.

#### 2a. OAuth 2.0 identity linking (adapter-hosted authorization server)

- **Discovery**:
  - `GET /.well-known/oauth-authorization-server` (and OIDC discovery alias `/.well-known/openid-configuration`): `issuer`, `authorization_endpoint`, `token_endpoint`, `revocation_endpoint`, `registration_endpoint`, `scopes_supported`, `code_challenge_methods_supported: ["S256"]`, `authorization_response_iss_parameter_supported: true`, and supported client authentication methods (`client_secret_basic`, `client_secret_post`, `none`).
  - `GET /.well-known/oauth-protected-resource` (and path-specific `/.well-known/oauth-protected-resource/**`): `resource` set to `<issuer>/ucp/mcp`, `authorization_servers: [issuer]`, the supported scopes and `bearer_methods_supported: ["header"]`.
- **Supported scopes**:
  - `dev.ucp.shopping.cart:manage` → cart read/write (`CART_READ`, `CART_WRITE`)
  - `dev.ucp.shopping.checkout:manage` → checkout read/write/complete and account read (`CHECKOUT_READ`, `CHECKOUT_WRITE`, `CHECKOUT_COMPLETE`, `ACCOUNT_READ`)
  - `dev.ucp.shopping.order:read` → order read (`ORDER_READ`)
- **Dynamic Client Registration (RFC 7591)** — `POST /ucp/oauth2/register`:
  - Accepts public (`token_endpoint_auth_method: "none"`) and confidential (`client_secret_basic` / `client_secret_post`) clients. Redirect URIs must be HTTPS (HTTP is accepted only for loopback native clients), without fragments or userinfo, up to 10 URIs.
  - Optional `scope` restricts the client to those scopes; omitted means all supported scopes. Returns `client_id` and a one-time `client_secret` for confidential clients (only its SHA-256 hash is stored).
  - Admission control: 100 registrations per hour per caller and at most 2000 dynamically registered clients.
- **Authorization** — `GET /ucp/oauth2/authorize`:
  - Validates `client_id`, exact `redirect_uri`, `response_type=code`, PKCE (`code_challenge` with `code_challenge_method=S256`) and the requested scopes. When `scope` is omitted (for example Gemini custom apps), it defaults to every supported scope the client is allowed.
  - A valid request redirects the browser to the storefront consent page (`<storefront>/oauth/consent`) with the original parameters; errors about the client or redirect URI are never redirected, while other errors redirect back with `error`, `error_description`, `state` and `iss` (RFC 9207).
- **Consent** — storefront `/oauth/consent` + adapter `GET/POST /ucp/oauth2/consent`:
  - `GET /ucp/oauth2/consent` returns the client name and requested scope descriptions for the consent screen.
  - `POST /ucp/oauth2/consent` requires a signed-in `BUYER`, records `approve`/`deny`, and returns the redirect target: `code` + `state` + `iss` on approval, `error=access_denied` on denial.
- **Code exchange / refresh / revocation**:
  - `POST /ucp/oauth2/token` (`grant_type=authorization_code`): redeems the single-use code with `code_verifier`, creates/reactivates the identity link and issues an opaque access token (`ucpat_...`, default 1 hour) and refresh token (`ucprt_...`, default 30 days). `grant_type=refresh_token` issues a new access token within the original grant without rotating the refresh token.
  - `POST /ucp/oauth2/revoke` (RFC 7009): revokes a token; revoking a live refresh token also revokes the identity link and all tokens issued under it. Replaying an already revoked/expired refresh token is acknowledged without touching a replacement grant.
- **Link lifecycle and ownership**:
  - A successful code exchange upserts the link with `platformSubject = oauth_<clientId>_<customerId>` and metadata `link_type=oauth`, `client_id`, `client_name`.
  - Re-authorizing the same client or re-saving the link through the REST API revokes tokens from the previous grant. Access tokens are valid only while their parent refresh token and identity link remain active.
  - A client cannot take over a subject bound to a different customer. Revoking the link from the customer account invalidates every token immediately.
- **Protected-resource use**:
  - Send `Authorization: Bearer ucpat_...` to `/ucp/v1/**` or `/ucp/mcp`. Invalid/expired/revoked tokens receive `401 identity_required` with `WWW-Authenticate: Bearer realm="<issuer>", error="invalid_token", resource_metadata="..."`.
  - OAuth tokens are limited to the link's scopes; out-of-scope REST calls return `403 insufficient_scope` and out-of-scope MCP tools return HTTP `403` with `WWW-Authenticate: Bearer error="insufficient_scope", scope="..."`.
- **Implementation**: [`UcpOAuthController`](../src/main/java/com/aionn/ucp/adapter/rest/controller/UcpOAuthController.java), [`UcpOAuthApplicationService`](../src/main/java/com/aionn/ucp/application/oauth/UcpOAuthApplicationService.java), [`UcpOAuthClientRegistrationService`](../src/main/java/com/aionn/ucp/application/oauth/UcpOAuthClientRegistrationService.java), [`UcpOAuthBearerFilter`](../src/main/java/com/aionn/ucp/adapter/rest/filter/UcpOAuthBearerFilter.java); persistence via `JpaUcpOAuthStoreAdapter`, `UcpOAuthClientRegistryAdapter` and Flyway `V902`/`V903`.

#### 2b. Direct REST linking (platform credentials)

- **Endpoints**:
  - `POST /ucp/v1/identity/links`: Establish connection between an external platform subject and internal Aionn customer.
  - `GET /ucp/v1/identity/links/{platformId}/{platformSubject}`: Query link status.
  - `DELETE /ucp/v1/identity/links/{platformId}/{platformSubject}`: Revoke link.
  - `GET /ucp/v1/identity/links`: List the signed-in customer's links.
- **Controller**: [`UcpIdentityController`](../src/main/java/com/aionn/ucp/adapter/rest/controller/UcpIdentityController.java)
- **Port**: `UcpIdentityLinkPort` (durable `JpaUcpIdentityLinkAdapter` is primary; the in-memory adapter remains for tests)
- **Security**: IDOR protection ensures callers can only manipulate links authorized for their authenticated subject context.
- **Consumption**: Cart, checkout and order requests resolve the linked customer via [`UcpCallerResolver`](../src/main/java/com/aionn/ucp/adapter/rest/support/UcpCallerResolver.java). A platform credential sends `X-UCP-Subject`; the platform id is always taken from the credential, never from the header.

### Flow 3: Catalog Search & Lookup

- **Endpoints**:
  - `POST /ucp/v1/catalog/search`: Multi-criteria search with keywords, category, and price range.
  - `POST /ucp/v1/catalog/lookup`: Batch lookup of items by SKUs/IDs.
  - `POST /ucp/v1/catalog/product`: Detailed view of a single product.
- **Controller**: [`UcpCatalogController`](../src/main/java/com/aionn/ucp/adapter/rest/controller/UcpCatalogController.java)
- **Application Service**: [`UcpCatalogApplicationService`](../src/main/java/com/aionn/ucp/application/catalog/UcpCatalogApplicationService.java), backed by `CatalogQueryPort` over ordering-service's internal UCP API (HTTP or gRPC).
- **Validation**: Incoming requests are validated against the pinned canonical request schemas (`requests/catalog-search.json`, `catalog-lookup.json`, `catalog-product.json`) in addition to DTO binding; failures return `400 invalid_request`. Outgoing responses are verified against pinned `schemas/shopping/catalog_search.json` and `catalog_lookup.json`; prices are converted into minor units.

### Flow 4: Cart Lifecycle

- **Endpoints**:
  - `POST /ucp/v1/carts`: Create cart with line items.
  - `GET /ucp/v1/carts/{id}`: Retrieve cart status and line items.
  - `PUT /ucp/v1/carts/{id}`: Replace/update line items.
  - `POST /ucp/v1/carts/{id}/cancel`: Clear/abandon cart.
- **Controller**: [`UcpCartController`](../src/main/java/com/aionn/ucp/adapter/rest/controller/UcpCartController.java)
- **Application Service**: [`UcpCartApplicationService`](../src/main/java/com/aionn/ucp/application/cart/UcpCartApplicationService.java), backed by `CartOperationsPort` over ordering-service's internal UCP API (HTTP or gRPC).
- **Integrity**: Ownership verification prevents cross-customer access; mixed-currency carts are rejected fail-closed. Mutating cart calls require `Idempotency-Key`.
- **Discount extension**: Cart create/update accepts `discounts.codes` (up to three unique codes: platform, shop, and free-shipping voucher; applied through ordering-service `cartPort.applyVoucherCodes`, which stores platform/shop/shipping voucher slots on the cart). `codes: []` clears all voucher slots and omitting `codes` leaves them unchanged. Cart responses emit `discounts.codes` for all populated slots and validate against the Discount-composed cart schema.

### Flow 5: Checkout Negotiation & Headless Placement

- **Endpoints**:
  - `POST /ucp/v1/checkout-sessions`: Initialize checkout from `cart_id` or explicit `line_items`; put the webhook callback in `context.webhook_url` (top-level `webhook_url` is ignored).
  - `GET /ucp/v1/checkout-sessions/{id}`: Query session state, fees, and required actions.
  - `PUT /ucp/v1/checkout-sessions/{id}`: Update checkout fields; every update must include a nonempty `line_items` list, while `buyer`, `context`, `payment`, `fulfillment`, and `discounts` are optional updates.
  - `POST /ucp/v1/checkout-sessions/{id}/complete`: Finalize checkout with a required `payment` object; the schema accepts `signals`/`attribution` and the service applies the payment instrument before placement.
  - `POST /ucp/v1/checkout-sessions/{id}/cancel`: Cancel an incomplete session.
- **Controller**: [`UcpCheckoutController`](../src/main/java/com/aionn/ucp/adapter/rest/controller/UcpCheckoutController.java)
- **Application Service**: [`UcpCheckoutApplicationService`](../src/main/java/com/aionn/ucp/application/checkout/UcpCheckoutApplicationService.java)
- **Session Store**: `UcpCheckoutSessionPort` tracks protocol lifecycle states (`incomplete`, `completing`, `complete_in_progress`, `completed`, `canceled`). Expired incomplete sessions are evicted; completed/canceled sessions are retained for `aionn.ucp.session-cleanup.retention-days` so order lookups, webhooks, and idempotent `complete` retries still resolve.
- **Discount extension**: Checkout creation/update accepts `discounts.codes` (up to three unique codes per checkout: platform, shop, and free-shipping voucher; `codes: []` clears the list and omitting `codes` leaves it unchanged; checkout creation from `cart_id` inherits the cart's voucher codes unless overridden; the legacy non-canonical `voucher_code` field is no longer read). The checkout session persists the codes in `voucher_codes` (JSONB) and forwards them as `voucherCodes` on completion; ordering-service classifies them from promotion voucher metadata into platform/shop/shipping slots (one per slot, rejecting unknown or duplicate-slot codes). Outgoing checkout responses include `discounts.applied` and validate against the composed Discount extension schema; the `discount` total is emitted as a negative signed amount per the pinned total schema. Ordering-service's `OrderingCheckoutQuoteAdapter` previews each classified voucher through promotion without reserving or consuming it (platform then shop against the remaining goods subtotal, shipping against the shipping fee) and returns per-code `appliedDiscounts`; completed checkouts pass the order ID so already-applied vouchers replay correctly, while the placed order remains the authoritative total.
- **Payment fields**: Completion selects the `selected=true` instrument (or first instrument) and requires a handler ID advertised in discovery; any other handler is rejected with `400 invalid_request` before an order is placed. For the Stripe handler (`stripe_tokenizer`), it validates the `saved_payment_method` credential shape, verifies the saved payment method id belongs to the authenticated buyer (listed via `list_payment_methods`), sends it once to ordering-service's internal saved-payment endpoint (`POST /internal/ucp/payments/initiate-saved`, with a storefront `return_url` for 3DS), and requires a captured Stripe PaymentIntent or a hosted challenge URL before completing. Raw card details and Stripe `pm_...` tokens are rejected. If Stripe requires 3DS, the checkout response is `complete_in_progress` with a `dev.ucp.common.payment.three_ds_challenge` Action and `continue_url`; the agent presents the URL and calls Get Checkout, which syncs the payment via `POST /internal/ucp/payments/{paymentId}/sync` and moves the session to `completed` when captured or `canceled` when authentication fails. Checkout responses carrying Payment Authentication actions are validated against the pinned composed `common/payment_authentication.json` schema. Device data collection is not emitted because the Stripe PaymentIntent flow does not require a separate collection surface. The checkout session persists only display-safe payment metadata (`id`, `handler_id`, `type`, `selected`, `billing_address`, `display`) plus internal payment/action correlation keys hidden from responses; the credential is stripped before persistence, never echoed in responses, and never logged. For the VNPay handler (`vnpay`), no credential is required; UCP places the order with `paymentMethodId=vnpay`, calls ordering-service's internal `POST /internal/ucp/payments/initiate-redirect` endpoint, and returns `complete_in_progress` with the signed VNPay payment URL in `continue_url` (no 3DS Action). The agent or platform presents `continue_url` in a browser-capable surface; after the buyer pays on VNPay, the return/IPN callback confirms or fails the payment and Get Checkout syncs it via `POST /internal/ucp/payments/{paymentId}/sync` to `completed` or `canceled`. For the Cash on Delivery handler (`cod`), no credential is required and the order is placed with `paymentMethodId=cod`.
- **Order Placement**: Completion resolves the payment identifier and shipping destination, reserves `completing` via CAS, then delegates to `OrderPlacementPort.placeHeadless(...)` with the checkout ID as idempotency key. Ordering-service creates the real order (coordinating catalog pricing, inventory stock, promotion vouchers, payment and shipping through its contract ports) and owns the order outbox behavior; UCP stores the returned order ID and marks the session `completed`. Replaying `complete` returns the stored session.
- **Failure recovery**:
  - If `placeHeadless(...)` fails (unknown/duplicate-slot voucher, out of stock, ordering-service error), UCP reverts the session from `completing` back to `incomplete` so the agent can update, cancel, or retry; ordering-service rolls back voucher application and releases reserved stock/flash-sale allocation. Ordering-service 4xx responses map to UCP `invalid_request` / `not_found` / `conflict`, while 5xx or unreachable ordering-service calls return recoverable `503 service_unavailable` without leaking internal details.
  - If Stripe or VNPay payment initiation fails with a transient error, UCP reverts the session to `incomplete` so `complete` can be retried idempotently (same checkout ID replays the order and payment idempotency keys). If the payment result is `FAILED`/`CANCELED`/`REFUNDED` (e.g. declined card or VNPay error), UCP marks the session `canceled` with the placed order ID and returns `402 payment_failed`; `PaymentFailed` from payment-service cancels the pending order and releases stock and all vouchers.
  - If a Stripe payment returns `requires_action` without a hosted challenge URL, or a VNPay payment returns no redirect URL while still pending, UCP calls ordering-service's internal `POST /internal/ucp/payments/cancel-pending` to fail the pending payment, marks the session `canceled`, and returns `402 payment_failed`. On 3DS or VNPay sync failure Get Checkout marks the session `canceled`; payment failure cancels the order.
  - Invalid discount codes fail in ordering-service before cart item mutation (cart voucher replacement happens before `saveCartItems`, which preserves voucher slots) and before order persistence at completion, leaving no partial cart/order state.

### Flow 5b: MCP Binding (`POST /ucp/mcp`)

- **Endpoint**: `POST /ucp/mcp` (Streamable HTTP, JSON-RPC 2.0, stateless; `GET` returns 405 because server-initiated SSE streams are not offered). Protected by OAuth bearer access tokens (`Authorization: Bearer ucpat_...`) or the same `X-UCP-Api-Key`/buyer/platform credential filters as the REST endpoints; unauthenticated calls receive `401` with a `WWW-Authenticate: Bearer ... resource_metadata="..."` challenge for OAuth discovery. `UcpScopePolicy` enforces scopes per MCP tool call.
- **Controller**: [`UcpMcpController`](../src/main/java/com/aionn/ucp/adapter/rest/controller/UcpMcpController.java) implements `initialize` (echoes the client protocol version and includes server instructions for payment handlers/defaults), `notifications/initialized` (202), `ping`, `tools/list`, and `tools/call`.
- **Tools**: `search_catalog`, `lookup_catalog`, `get_product`, `create_cart`, `get_cart`, `update_cart`, `cancel_cart`, `create_checkout`, `get_checkout`, `update_checkout`, `complete_checkout`, `cancel_checkout`, `get_order`, `list_payment_methods`, `list_my_vouchers`. Tools delegate to the same application services as the REST controllers (schema validation, payment redaction, idempotent checkout completion, and failure paths remain in the application layer).
- **Scope mapping**: catalog tools are public; cart tools require `ucp.cart.write`/`WRITE_CART` (or read permission for reads); checkout reads require `ucp.checkout.read`/`READ_CART`; checkout writes require `ucp.checkout.write`/`WRITE_CART`; `complete_checkout` requires `ucp.checkout.complete`/`PLACE_ORDERS` and a `BUYER` owner; `list_payment_methods` requires `READ_PROFILE`/account read; `get_order` requires `ucp.order.read`/`READ_ORDERS`. Agent credentials and OAuth access tokens are checked per tool; buyer JWTs/platform credentials bypass agent scope checks as on REST. An OAuth token outside its granted scope receives HTTP `403` with `WWW-Authenticate: Bearer error="insufficient_scope", scope="<required OAuth scope>", resource_metadata="..."`.
- **Errors**: UCP protocol failures (`UcpProtocolException`) are returned as MCP tool results with `isError: true` and the UCP error code/message/path; malformed JSON-RPC returns standard JSON-RPC errors (`-32700`, `-32600`, `-32601`, `-32602`). OAuth insufficient-scope denials are the exception: they are returned as HTTP `403` responses with the challenge header above.

### Flow 6: Order Snapshots & Webhook Push

- **Endpoints**:
  - Inbound Query: `GET /ucp/v1/orders/{id}` retrieves order status conforming to `schemas/shopping/order.json`.
  - Outbound Webhook: Dispatched to client's `context.webhook_url` when internal order lifecycle events occur.
- **Listener & Dispatcher**:
  - [`UcpInternalEventController`](../src/main/java/com/aionn/ucp/adapter/rest/controller/UcpInternalEventController.java) receives `POST /internal/ucp/events` protected by `X-Internal-Token` (`UCP_INTERNAL_TOKEN`) and forwards the payload to [`UcpOrderEventListener`](../src/main/java/com/aionn/ucp/infrastructure/webhook/UcpOrderEventListener.java). The caller is ordering-service's `UcpOrderEventForwarder`, which posts outbox order events to `UCP_EVENT_URL` (`http://aionn-ucp:8081/internal/ucp/events`) using the shared `INTERNAL_UCP_TOKEN`.
  - `UcpOrderEventListener` handles `order.placed`, `order.approved`, `order.shipped`, `order.completed`, and `order.cancelled` events. It reuses the source event ID/timestamp and writes a durable delivery row only when the order has a UCP checkout session with a `context.webhook_url`.
  - [`UcpWebhookDeliveryScheduler`](../src/main/java/com/aionn/ucp/infrastructure/webhook/UcpWebhookDeliveryScheduler.java): retries pending deliveries with exponential backoff and marks exhausted rows `DEAD`.
  - [`RestClientUcpWebhookDispatcher`](../src/main/java/com/aionn/ucp/infrastructure/webhook/RestClientUcpWebhookDispatcher.java): sends HTTP POST webhooks with SSRF protection (rejecting private/internal/loopback/metadata destinations), timeout enforcement, HMAC `X-UCP-Signature` headers when `UCP_WEBHOOK_SECRET` is configured, and optional RFC 9421 Ed25519 signatures.

---

## 4. Cross-Cutting Technical Guarantees

### Schema Validation Pipeline

Outgoing catalog, cart, checkout (through the composed Discount extension schema) and order responses are validated against canonical UCP schemas (`src/main/resources/ucp/2026-08-25/`), and the discovery profile is validated at startup including authority binding for capabilities and payment handlers. Incoming checkout create/update/complete, cart create/update, and catalog search/lookup/product requests are validated against the pinned canonical operation schemas under `src/main/resources/ucp/2026-08-25/requests/` (derived from the schemas' `ucp_request` annotations, with cart/checkout composed with the Discount extension); validation failures map to `400 invalid_request`. DTO binding and Bean Validation (`@Valid`) still apply, and Stripe credentials receive handler-specific validation beyond the schema (VNPay and COD require no credential). Identity-linking calls keep DTO/Bean Validation only because the pinned identity-linking schema is a capability/config schema and does not define an identity-link response payload schema.

- **Authority Binding**: Restricts `$ref` schema references to canonical `https://ucp.dev/schemas/...`, and `PinnedBusinessProfileValidator` verifies every declared capability/payment-handler `schema` URL is `https` without userinfo and its host's reversed labels are a label-aligned prefix of the entity's reverse-domain name.
- **Offline Resolution**: Completely avoids outbound network calls during schema validation; references are resolved against locally pinned classpath assets.
- **Path Traversal Protection**: Rejects schema paths containing `..` or external protocol references.

### Protocol Error Handling (`UcpControllerAdvice`)

Internal system exceptions are never exposed to external clients. All errors are mapped to canonical UCP error envelopes (`schemas/common/error_response.json`):

```json
{
  "ucp": {
    "version": "2026-08-25",
    "status": "error"
  },
  "messages": [
    {
      "type": "error",
      "code": "item_not_found",
      "content": "Item not found or inactive",
      "severity": "recoverable",
      "path": "$.line_items[0].item.id",
      "content_type": "plain"
    }
  ]
}
```

### Authentication, Scopes & Identity Resolution

Every protected UCP request (everything except discovery and `catalog.*`) is processed by
[`UcpOAuthBearerFilter`](../src/main/java/com/aionn/ucp/adapter/rest/filter/UcpOAuthBearerFilter.java),
[`UcpBuyerAuthenticationFilter`](../src/main/java/com/aionn/ucp/adapter/rest/filter/UcpBuyerAuthenticationFilter.java) and [`UcpAgentAuthenticationFilter`](../src/main/java/com/aionn/ucp/adapter/rest/filter/UcpAgentAuthenticationFilter.java):

1. **OAuth access token** (`Authorization: Bearer ucpat_...`): `UcpOAuthBearerFilter` validates the hashed token, its parent refresh token, its identity link and the client, then authenticates the request as the linked customer with permissions mapped from the token's OAuth scopes. Missing credentials on `/ucp/**` get a `401` with the `resource_metadata` challenge; invalid/revoked tokens get `401 identity_required`.
2. **Buyer JWT** (`Authorization: Bearer ...`): `UcpBuyerAuthenticationFilter` verifies it locally with HMAC using `UCP_BUYER_JWT_SECRET` / `UCP_BUYER_JWT_ISSUER` when configured (the same secret/issuer as the identity service and gateway), falling back to ordering-service's `/internal/ucp/auth/me`; the principal is the Aionn customer. Buyer requests do not run through `UcpScopePolicy`; placing an order still checks that the buyer is not an admin/staff role.
3. **Agent API key** (`X-UCP-Api-Key`): resolved through the `AgentCredentialPort` against `agent_identities` (SHA-256 key hash, `ACTIVE` status, expiry). The agent authenticates **as its owner** and must satisfy `UcpScopePolicy`. Placing an order is buyer-only, so admin/staff owners are rejected.
4. **Provisioned platform key** (`UCP_PLATFORM_API_KEYS`): authenticates the platform itself and does not evaluate `UcpScopePolicy`. Without `X-UCP-Subject` the request keeps the isolated `ucp:platform:<id>` guest principal; with a subject the platform must own an `ACTIVE`, unexpired identity link, otherwise the request fails closed with `identity_link_required` / `identity_link_inactive`.

The `UCP-Agent` profile header is kept for observability/correlation only. Credentials are
provisioned by the business, so a self-asserted platform profile is never treated as identity;
the effective platform comes from the API key, and the buyer comes from the JWT/agent owner or a
durable identity link.

**Agent API key scopes and OAuth scopes** are enforced per capability by [`UcpScopePolicy`](../src/main/java/com/aionn/ucp/application/policy/UcpScopePolicy.java).
OAuth scopes from `UcpOAuthScopes` map onto the same internal permissions (`cart:manage` → cart read/write, `checkout:manage` → checkout read/write/complete + account read, `order:read` → order read); MCP tool denials for OAuth tokens are returned as HTTP `403` with an OAuth challenge. The agent identity store is the source of truth for agent keys; UCP-specific scopes are preferred, and the legacy
permission names remain accepted for compatibility. The table below applies to agent API keys (and the equivalent OAuth permissions);
platform keys bypass it and buyer JWTs use ownership/role checks.

| Operation | Agent UCP scope | Legacy permission |
| --- | --- | --- |
| Catalog search/lookup/product | public | — |
| `GET /carts/**` | `ucp.cart.read` | `READ_CART` |
| `POST/PUT/DELETE /carts/**` | `ucp.cart.write` | `WRITE_CART` |
| `GET /checkout-sessions/**` | `ucp.checkout.read` | `READ_CART` |
| create/update/cancel checkout | `ucp.checkout.write` | `WRITE_CART` |
| `POST /checkout-sessions/{id}/complete` | `ucp.checkout.complete` | `PLACE_ORDERS` |
| `GET /orders/**` | `ucp.order.read` | `READ_ORDERS` |
| identity links | `ucp.identity.link` | `READ_PROFILE` |
| anything unknown under `/ucp/**` | `ucp.full` (fail-closed) | — |

Legacy markers expand as follows: `scope:basic` grants the read-only baseline
(`ucp.cart.read`, `ucp.checkout.read`, `ucp.order.read`); `scope:full` grants `ucp.full`.
A denied request returns `403` with code `insufficient_scope` and
`WWW-Authenticate: Bearer error="insufficient_scope"`.

### Observability & Metrics

- **Prometheus endpoint**: `GET /actuator/prometheus` exposes Micrometer/Prometheus metrics. It requires `X-Metrics-Token` matching `UCP_METRICS_TOKEN` via `UcpMetricsAccessFilter`.
- **Health probes**: `GET /actuator/health` and `/actuator/health/readiness` are unauthenticated for Kubernetes startup/readiness/liveness probes. The ALB health check targets the gateway's hostless readiness Ingress path (`/actuator/health/readiness`) through Traefik, not UCP directly.
- **Micrometer Metrics**:
  - `ucp_requests_total`: Counter tagged by `capability`, `operation`, `status` (`success`, `client_error`, `server_error`).
  - `ucp_requests_duration_seconds`: Timer measuring protocol latency by `capability`, `operation`.
  - `ucp_webhooks_total`: Counter tracking webhook delivery attempts by `event_type`, `success`.
- **Correlation & MDC**: `UcpHeaderFilter` generates/propagates `X-Request-Id` and stores it in SLF4J MDC for the request log stream.
- **In-cluster monitoring**: Prometheus, Grafana, Loki and Jaeger run inside the k3s cluster (`aionn-infra/k8s/monitoring`); Prometheus scrapes `aionn-ucp` with `X-Metrics-Token`, Promtail ships pod logs to Loki, and UCP exports OpenTelemetry traces over OTLP (`OTEL_EXPORTER_OTLP_TRACES_ENDPOINT`) to Jaeger, propagating trace context across gRPC calls via `GrpcTracingClientInterceptor`.
