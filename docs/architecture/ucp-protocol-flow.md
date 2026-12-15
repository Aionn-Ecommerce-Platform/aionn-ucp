# Universal Commerce Protocol (UCP) Integration & Flow Guide

## 1. Overview & Architectural Role

The **Universal Commerce Protocol (UCP)** adapter (`aionn-ucp`) is a **standalone interoperability service** in front of the Aionn commerce backend. It enables external AI agents, autonomous buyers, and remote commerce platforms to interact with Aionn's commerce engine without bypassing domain rules.

```
       [ External AI Agent / UCP Client ]
                       │  HTTPS + REST (UCP 2026-08-25)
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
                             │ HTTP /internal/ucp/**
                             ▼
┌─────────────────────────────────────────────────────────┐
│              aionn-modulith-backend                     │
│  catalog · ordering · identity · payment · shipping     │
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
    participant Mod as Commerce backend
    participant Target as Agent Webhook Endpoint

    %% 1. Discovery
    Note over Agent,Target: 1. Discovery Phase
    Agent->>UCP: GET /.well-known/ucp
    UCP-->>Agent: 200 OK (Advertised Capabilities & Endpoints)

    %% 2. Search & Catalog
    Note over Agent,Target: 2. Catalog Discovery
    Agent->>UCP: POST /ucp/v1/catalog/search { query: "smartphone" }
    UCP->>UCP: Bind request DTO + Bean Validation
    UCP->>Mod: CatalogQueryPort.searchProducts(...)
    Mod-->>UCP: Search Results
    UCP->>Val: Validate Response payload
    UCP-->>Agent: 200 OK (Product List with Canonical Schemas)

    %% 3. Cart Management
    Note over Agent,Target: 3. Cart Operations
    Agent->>UCP: POST /ucp/v1/carts (items: [sku, qty])
    UCP->>Mod: CartOperationsPort.createOrUpdateCart(...)
    Mod-->>UCP: Cart Snapshot (recalculated minor units)
    UCP-->>Agent: 201 Created (UCP Cart Snapshot)

    %% 4. Checkout Session
    Note over Agent,Target: 4. Checkout Negotiation
    Agent->>UCP: POST /ucp/v1/checkout-sessions (cart_id/line_items, context.webhook_url, ...)
    UCP->>UCP: Create & Persist Protocol Session State
    UCP-->>Agent: 201 Created (Session ID, Totals, Actions)

    %% 5. Complete Order
    Note over Agent,Target: 5. Headless Order Placement
    Agent->>UCP: POST /ucp/v1/checkout-sessions/{id}/complete
    UCP->>Mod: OrderPlacementPort.placeHeadless(...)
    Mod->>Mod: Atomic Order Creation + Outbox Event
    Mod-->>UCP: Order Reference ID
    UCP-->>Agent: 200 OK (Order Confirmation)

    %% 6. Async Webhook
    Note over Agent,Target: 6. Asynchronous Lifecycle Updates
    Mod->>UCP: Domain Event: OrderApproved / OrderShipped
    UCP->>Target: POST context.webhook_url (Order Event Payload)
    Target-->>UCP: 200 OK
```

---

## 3. Detailed Step-by-Step Interactions

### Flow 1: Business Profile Discovery

- **Endpoint**: `GET /.well-known/ucp`
- **Controller**: [`DiscoveryController`](../../src/main/java/com/aionn/ucp/adapter/rest/controller/DiscoveryController.java)
- **Validation**: `BusinessProfileValidationPort` (`PinnedBusinessProfileValidator`) validates the generated profile against the pinned UCP schema at construction time; `UcpSigningPort` publishes the Ed25519 public JWK set when signing is configured.
- **Mechanism**:
  1. Reads service endpoint, active capability flags and signing keys from `UcpProperties` / `UcpSigningPort`.
  2. Builds the root discovery response for UCP protocol `2026-08-25`.
  3. Advertises the six implemented core capabilities (`cart`, `checkout`, `catalog.lookup`, `catalog.search`, `identity_linking`, `order`) when enabled via matching `aionn.ucp.capabilities.*` flags; optional extensions are not advertised.
  4. Requires a nonblank `UCP_REST_ENDPOINT`; if it is blank, discovery returns no services or capabilities even when the flags are enabled.
  5. Publishes an empty `payment_handlers` map; handler configuration and opaque payment-instrument acquisition are not implemented in the current adapter.

### Flow 2: Identity Linking

- **Endpoints**:
  - `POST /ucp/v1/identity/links`: Establish connection between an external platform subject and internal Aionn customer.
  - `GET /ucp/v1/identity/links/{platformId}/{platformSubject}`: Query link status.
  - `DELETE /ucp/v1/identity/links/{platformId}/{platformSubject}`: Revoke link.
- **Controller**: [`UcpIdentityController`](../../src/main/java/com/aionn/ucp/adapter/rest/controller/UcpIdentityController.java)
- **Port**: `UcpIdentityLinkPort` (durable `JpaUcpIdentityLinkAdapter` is primary; the in-memory adapter remains for tests)
- **Security**: IDOR protection ensures callers can only manipulate links authorized for their authenticated subject context.
- **Consumption**: Cart, checkout and order requests resolve the linked customer via [`UcpCallerResolver`](../../src/main/java/com/aionn/ucp/adapter/rest/support/UcpCallerResolver.java). A platform credential sends `X-UCP-Subject`; the platform id is always taken from the credential, never from the header.

### Flow 3: Catalog Search & Lookup

- **Endpoints**:
  - `POST /ucp/v1/catalog/search`: Multi-criteria search with keywords, category, and price range.
  - `POST /ucp/v1/catalog/lookup`: Batch lookup of items by SKUs/IDs.
  - `POST /ucp/v1/catalog/product`: Detailed view of a single product.
- **Controller**: [`UcpCatalogController`](../../src/main/java/com/aionn/ucp/adapter/rest/controller/UcpCatalogController.java)
- **Application Service**: [`UcpCatalogApplicationService`](../../src/main/java/com/aionn/ucp/application/catalog/UcpCatalogApplicationService.java), backed by `CatalogQueryPort` over the internal commerce API.
- **Validation**: Incoming requests use DTO binding and Bean Validation. Outgoing responses are verified against pinned `schemas/shopping/catalog_search.json` and `catalog_lookup.json`; prices are converted into minor units.

### Flow 4: Cart Lifecycle

- **Endpoints**:
  - `POST /ucp/v1/carts`: Create cart with line items.
  - `GET /ucp/v1/carts/{id}`: Retrieve cart status and line items.
  - `PUT /ucp/v1/carts/{id}`: Replace/update line items.
  - `POST /ucp/v1/carts/{id}/cancel`: Clear/abandon cart.
- **Controller**: [`UcpCartController`](../../src/main/java/com/aionn/ucp/adapter/rest/controller/UcpCartController.java)
- **Application Service**: [`UcpCartApplicationService`](../../src/main/java/com/aionn/ucp/application/cart/UcpCartApplicationService.java), backed by `CartOperationsPort` over the internal commerce API.
- **Integrity**: Ownership verification prevents cross-customer access; mixed-currency carts are rejected fail-closed. Mutating cart calls require `Idempotency-Key`.

### Flow 5: Checkout Negotiation & Headless Placement

- **Endpoints**:
  - `POST /ucp/v1/checkout-sessions`: Initialize checkout from `cart_id` or explicit `line_items`; put the webhook callback in `context.webhook_url` (top-level `webhook_url` is ignored).
  - `GET /ucp/v1/checkout-sessions/{id}`: Query session state, fees, and required actions.
  - `PUT /ucp/v1/checkout-sessions/{id}`: Update checkout fields; every update must include a nonempty `line_items` list, while `buyer`, `payment`, `fulfillment`, and `voucher_code` are optional updates.
  - `POST /ucp/v1/checkout-sessions/{id}/complete`: Finalize checkout; optional fields in the complete body are merged before placement.
  - `POST /ucp/v1/checkout-sessions/{id}/cancel`: Cancel an incomplete session.
- **Controller**: [`UcpCheckoutController`](../../src/main/java/com/aionn/ucp/adapter/rest/controller/UcpCheckoutController.java)
- **Application Service**: [`UcpCheckoutApplicationService`](../../src/main/java/com/aionn/ucp/application/checkout/UcpCheckoutApplicationService.java)
- **Session Store**: `UcpCheckoutSessionPort` tracks protocol lifecycle states (`incomplete`, `completing`, `completed`, `canceled`). Expired incomplete sessions are evicted; completed/canceled sessions are retained for `aionn.ucp.session-cleanup.retention-days` so order lookups, webhooks, and idempotent `complete` retries still resolve.
- **Payment fields**: Completion reads the selected entry from `payment.instruments` (prefer `selected=true`, else the first entry), then uses its `handler_id` or `type`, falling back to `cod`. Only that identifier is sent to the backend as `paymentMethodId`; a top-level `payment.handler_id` is not read. The submitted `payment` map is currently persisted as-is in the session JSONB, so raw credentials must not be submitted through this path.
- **Order Placement**: Completion resolves the payment identifier and shipping destination, reserves `completing` via CAS, then delegates to `OrderPlacementPort.placeHeadless(...)` with the checkout ID as idempotency key. The backend creates the real order and owns pricing, stock, payment and outbox behavior; UCP stores the returned order ID and marks the session `completed`. Replaying `complete` returns the stored session.

### Flow 6: Order Snapshots & Webhook Push

- **Endpoints**:
  - Inbound Query: `GET /ucp/v1/orders/{id}` retrieves order status conforming to `schemas/shopping/order.json`.
  - Outbound Webhook: Dispatched to client's `context.webhook_url` when internal order lifecycle events occur.
- **Listener & Dispatcher**:
  - [`UcpInternalEventController`](../../src/main/java/com/aionn/ucp/adapter/rest/controller/UcpInternalEventController.java) receives `POST /internal/ucp/events` protected by `X-Internal-Token` (`UCP_INTERNAL_TOKEN`) and forwards the payload to [`UcpOrderEventListener`](../../src/main/java/com/aionn/ucp/infrastructure/webhook/UcpOrderEventListener.java).
  - `UcpOrderEventListener` handles `order.placed`, `order.approved`, `order.shipped`, `order.completed`, and `order.cancelled` events. It reuses the source event ID/timestamp and writes a durable delivery row only when the order has a UCP checkout session with a `context.webhook_url`.
  - [`UcpWebhookDeliveryScheduler`](../../src/main/java/com/aionn/ucp/infrastructure/webhook/UcpWebhookDeliveryScheduler.java): retries pending deliveries with exponential backoff and marks exhausted rows `DEAD`.
  - [`RestClientUcpWebhookDispatcher`](../../src/main/java/com/aionn/ucp/infrastructure/webhook/RestClientUcpWebhookDispatcher.java): sends HTTP POST webhooks with SSRF protection (rejecting private/internal/loopback/metadata destinations), timeout enforcement, HMAC `X-UCP-Signature` headers when `UCP_WEBHOOK_SECRET` is configured, and optional RFC 9421 Ed25519 signatures.

---

## 4. Cross-Cutting Technical Guarantees

### Schema Validation Pipeline

Outgoing catalog, cart, checkout and order responses are validated against canonical UCP schemas (`src/main/resources/ucp/2026-08-25/`), and the discovery profile is validated at startup. Incoming requests use DTO binding and Bean Validation (`@Valid`) instead of the canonical schema validator; identity-link responses from the identity service are not passed through schema validation.

- **Authority Binding**: Restricts `$ref` schema references to canonical `https://ucp.dev/schemas/...`.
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
`UcpBuyerAuthenticationFilter` and [`UcpAgentAuthenticationFilter`](../../src/main/java/com/aionn/ucp/adapter/rest/filter/UcpAgentAuthenticationFilter.java):

1. **Buyer JWT** (`Authorization: Bearer ...`): `UcpBuyerAuthenticationFilter` validates it through the backend `/internal/ucp/auth/me`; the principal is the Aionn customer. Buyer requests do not run through `UcpScopePolicy`; placing an order still checks that the buyer is not an admin/staff role.
2. **Agent API key** (`X-UCP-Api-Key`): resolved through the `AgentCredentialPort` against `agent_identities` (SHA-256 key hash, `ACTIVE` status, expiry). The agent authenticates **as its owner** and must satisfy `UcpScopePolicy`. Placing an order is buyer-only, so admin/staff owners are rejected.
3. **Provisioned platform key** (`UCP_PLATFORM_API_KEYS`): authenticates the platform itself and does not evaluate `UcpScopePolicy`. Without `X-UCP-Subject` the request keeps the isolated `ucp:platform:<id>` guest principal; with a subject the platform must own an `ACTIVE`, unexpired identity link, otherwise the request fails closed with `identity_link_required` / `identity_link_inactive`.

The `UCP-Agent` profile header is kept for observability/correlation only. Credentials are
provisioned by the business, so a self-asserted platform profile is never treated as identity;
the effective platform comes from the API key, and the buyer comes from the JWT/agent owner or a
durable identity link.

**Agent API key scopes** are enforced per capability by [`UcpScopePolicy`](../../src/main/java/com/aionn/ucp/application/policy/UcpScopePolicy.java).
The agent identity store is the source of truth; UCP-specific scopes are preferred, and the legacy
permission names remain accepted for compatibility. The table below applies to agent API keys only;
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
- **Health probes**: `GET /actuator/health` and `/actuator/health/readiness` are unauthenticated for the ALB and CloudWatch checks.
- **Micrometer Metrics**:
  - `ucp_requests_total`: Counter tagged by `capability`, `operation`, `status` (`success`, `client_error`, `server_error`).
  - `ucp_requests_duration_seconds`: Timer measuring protocol latency by `capability`, `operation`.
  - `ucp_webhooks_total`: Counter tracking webhook delivery attempts by `event_type`, `success`.
- **Correlation & MDC**: `UcpHeaderFilter` generates/propagates `X-Request-Id` and stores it in SLF4J MDC for the request log stream.
- **External monitoring**: the backend Prometheus/Grafana stack scrapes `aionn-ucp` over the private VPC network; see the backend infrastructure monitoring configuration.
