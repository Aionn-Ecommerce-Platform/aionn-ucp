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
    UCP->>Val: Validate Request against catalog_search.json
    UCP->>Mod: CatalogQueryPort.searchProducts(...)
    Mod-->>UCP: Search Results
    UCP->>Val: Validate Response
    UCP-->>Agent: 200 OK (Product List with Canonical Schemas)

    %% 3. Cart Management
    Note over Agent,Target: 3. Cart Operations
    Agent->>UCP: POST /ucp/v1/carts (items: [sku, qty])
    UCP->>Mod: CartOperationsPort.createOrUpdateCart(...)
    Mod-->>UCP: Cart Snapshot (recalculated minor units)
    UCP-->>Agent: 201 Created (UCP Cart Snapshot)

    %% 4. Checkout Session
    Note over Agent,Target: 4. Checkout Negotiation
    Agent->>UCP: POST /ucp/v1/checkout-sessions (cart_id, webhook_url)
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
- **Validation**: Strict response verification against pinned `schemas/shopping/catalog_search.json` and `catalog_lookup.json`. Prices are converted into minor units.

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
  - `POST /ucp/v1/checkout-sessions`: Initialize checkout session from a Cart ID or explicit items.
  - `GET /ucp/v1/checkout-sessions/{id}`: Query session state, fees, and required actions.
  - `PUT /ucp/v1/checkout-sessions/{id}`: Update shipping address, email, or discounts.
  - `POST /ucp/v1/checkout-sessions/{id}/complete`: Finalize checkout.
  - `POST /ucp/v1/checkout-sessions/{id}/cancel`: Cancel session.
- **Controller**: [`UcpCheckoutController`](../../src/main/java/com/aionn/ucp/adapter/rest/controller/UcpCheckoutController.java)
- **Application Service**: [`UcpCheckoutApplicationService`](../../src/main/java/com/aionn/ucp/application/checkout/UcpCheckoutApplicationService.java)
- **Session Store**: `UcpCheckoutSessionPort` tracks protocol lifecycle states (`incomplete`, `completing`, `completed`, `canceled`). Expired incomplete sessions are evicted; completed/canceled sessions are retained for `aionn.ucp.session-cleanup.retention-days` so order lookups, webhooks, and idempotent `complete` retries still resolve.
- **Order Placement**: Completion resolves the selected payment handler (`handler_id`/`type`, fallback `cod`) and shipping destination, reserves `completing` via CAS, then delegates to `OrderPlacementPort.placeHeadless(...)` with the checkout ID as idempotency key. The backend creates the real order and owns pricing, stock, payment and outbox behavior; UCP stores the returned order ID and marks the session `completed`. Replaying `complete` returns the stored session.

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

### Strict Schema Validation Pipeline

All incoming payloads and outgoing responses are validated against canonical UCP schemas (`src/main/resources/ucp/2026-08-25/`):

- **Authority Binding**: Restricts `$ref` schema references to canonical `https://ucp.dev/schemas/...`.
- **SSRF & Offline Resolution**: Completely avoids outbound network calls during schema validation; references are resolved against locally pinned classpath assets.
- **Path Traversal Protection**: Rejects schema paths containing `..` or external protocol references.

### Protocol Error Handling (`UcpControllerAdvice`)

Internal system exceptions are never exposed to external clients. All errors are mapped to canonical UCP error envelopes (`schemas/common/error_response.json`):

```json
{
  "ucp": {
    "version": "2026-08-25"
  },
  "status": "error",
  "messages": [
    {
      "code": "ITEM_OUT_OF_STOCK",
      "message": "Requested item quantity exceeds available stock",
      "path": "/items/0/quantity",
      "recoverable": true
    }
  ],
  "correlation_id": "c61b0a88-d635-47e8-b648-5c1cfdcaec57"
}
```

### Authentication, Scopes & Identity Resolution

Every protected UCP request (everything except discovery and `catalog.*`) passes through
[`UcpAgentAuthenticationFilter`](../../src/main/java/com/aionn/ucp/adapter/rest/filter/UcpAgentAuthenticationFilter.java):

1. **Buyer JWT** (existing `BearerAuthenticationFilter`): the principal is the Aionn customer.
2. **Agent API key** (`X-UCP-Api-Key`): resolved through the `AgentCredentialPort`, implemented by
   `aionn-modulith-backend/modules/identity` against `agent_identities` (SHA-256 key hash, `ACTIVE` status, expiry). The
   agent authenticates **as its owner**, so a cart/checkout/order always belongs to a real customer.
3. **Provisioned platform key** (`UCP_PLATFORM_API_KEYS`): authenticates the platform itself.
   Without `X-UCP-Subject` the request keeps the isolated `ucp:platform:<id>` guest principal;
   with a subject the platform must own an `ACTIVE`, unexpired identity link, otherwise the request
   fails closed with `identity_link_required` / `identity_link_inactive`.

The `UCP-Agent` profile header is kept for observability/correlation only. Credentials are
provisioned by the business, so a self-asserted platform profile is never treated as identity;
the effective platform comes from the API key, and the buyer comes from the JWT/agent owner or a
durable identity link.

Scopes are enforced per capability by [`UcpScopePolicy`](../../src/main/java/com/aionn/ucp/application/policy/UcpScopePolicy.java).
The agent identity store is the source of truth; UCP-specific scopes are preferred, and the legacy
permission names remain accepted for compatibility.

| Operation | UCP scope | Legacy permission |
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
