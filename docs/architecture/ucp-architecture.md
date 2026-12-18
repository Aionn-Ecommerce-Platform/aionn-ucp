# UCP Architecture

## 1. Architectural position

Universal Commerce Protocol (UCP) is an external commerce protocol, not an
Aionn business domain. The UCP adapter runs as a standalone service in front of
Aionn's commerce backend and is the only component that speaks UCP.

```mermaid
flowchart LR
    subgraph External[External systems]
        Agent[AI agent]
        Platform[Commerce platform]
        Credential[Credential provider / tokenizer]
        PSP[PSP / payment processor]
    end

    UCP[UCP adapter service]

    subgraph Backend[Aionn commerce backend]
        Core[Commerce modules]
    end

    Agent -->|UCP REST| UCP
    Platform -->|UCP REST| UCP
    Agent <-->|Acquire opaque instrument<br/>using negotiated handler| Credential
    Platform <-->|Acquire opaque instrument<br/>using negotiated handler| Credential
    Core -->|Process submitted instrument| PSP
    UCP -->|Internal HTTP API<br/>/internal/ucp/**| Core
    Core -->|Order events| UCP
```

The UCP adapter translates and orchestrates protocol operations. It must not
duplicate ownership of products, inventory, orders, payments, shipments,
promotions, or identities.

Aionn remains the Merchant of Record and the authority for product availability,
price, checkout state, order state, fulfillment, payment outcomes, and
post-purchase operations. UCP standardizes how external platforms interact with
those decisions; it does not transfer business-rule ownership to the agent.

A payment handler is a specification that connects platform, business, and any
handler-specific participant; it is not one universal Aionn-to-PSP API. The
adapter advertises three authority-bound handlers:

- **Stripe saved card** (`vn.id.tuantranpro.api.stripe_tokenizer`, schema
  at `https://api.tuantranpro.id.vn/ucp/schemas/stripe-tokenizer.json`).
  Buyers save cards on their Aionn account through the storefront; platforms or
  agents select one through the UCP account/MCP tool `list_payment_methods` and
  submit its saved payment method id in `payment.instruments[].credential`.
  The adapter validates the selected instrument and buyer ownership, forwards
  the saved method id once to the backend internal payment API
  (`POST /internal/ucp/payments/initiate-saved`), and never stores or echoes the
  credential. Raw card numbers and Stripe `pm_...` tokens are rejected.
- **VNPay hosted page** (`vn.id.tuantranpro.api.vnpay`, schema at
  `https://api.tuantranpro.id.vn/ucp/schemas/vnpay.json`). The platform submits a
  selected instrument with `handler_id: "vnpay"` and `type: "bank"`; no
  credential is required. The adapter places the order with backend
  `paymentMethodId=vnpay` and starts a VNPay payment through
  `POST /internal/ucp/payments/initiate-redirect`, returning
  `complete_in_progress` with the signed VNPay URL in `continue_url`.
- **Cash on Delivery** (`vn.id.tuantranpro.api.cod`, schema at
  `https://api.tuantranpro.id.vn/ucp/schemas/cod.json`). The platform submits a
  selected instrument with `handler_id: "cod"` and `type: "cash"`; no
  credential is required and the adapter places the order with backend
  `paymentMethodId=cod`.

Aionn's backend payment module confirms Stripe PaymentIntents and VNPay
return/IPN callbacks and owns all authorization, capture, refund, and payment
state. Any handler other than the three advertised handlers is rejected with
`400 invalid_request`; unsupported payment handlers remain unadvertised.

## 2. Repository structure

This adapter is a standalone Spring Boot service. It reaches the commerce
backend only through the internal `/internal/ucp/**` API; it never accesses the
commerce database directly.

```text
aionn-ucp/
  src/main/java/com/aionn/ucp/
    adapter/rest/
      config/                    Spring Security filter chain
      controller/                Discovery, cart, catalog, checkout, order,
                                 identity and internal event endpoints
      dto/                       UCP request/response models
      filter/                    Header, buyer/agent auth, internal-token and
                                 metrics-token filters
      support/                   Caller/identity resolution
    application/
      cart/, catalog/, checkout/, identity/, order/
      policy/                    Protocol and scope policies
      port/out/                  Commerce, persistence, schema, signing,
                                 webhook and metrics abstractions
      dto/event/                 Internal UCP order event payload
    domain/
      model/                     Checkout session
      exception/                 UCP protocol exceptions
      util/                      Currency conversion
    infrastructure/
      config/                    UCP, internal-token and metrics properties
      integration/aionn/         Commerce backend REST client and adapters
      observability/             Micrometer metrics adapter
      persistence/               JPA/in-memory sessions and identity links
      policy/                    Spring-backed protocol policy
      scheduling/                Expired checkout-session cleanup
      schema/                    Pinned profile and JSON Schema validators
      security/                  Ed25519 HTTP Message Signatures
      webhook/                   Durable webhook delivery and scheduler
  src/main/resources/
    ucp/2026-08-25/              Pinned runtime schemas and profile assets
    db/                          Flyway schema migration
```

The commerce backend (`aionn-modulith-backend`) keeps ownership of identity,
catalog, inventory, ordering, payment, shipping, promotion and notification.

## 3. Runtime component view

```mermaid
flowchart TB
    Client[AI agent / UCP platform]
    Credential[Credential provider / tokenizer]
    PSP[PSP / payment processor]

    subgraph Boundary[UCP adapter]
        Discovery[Discovery profile<br/>/.well-known/ucp]
        Security[Credential auth, identity links,<br/>capability scopes and idempotency]
        Negotiation[Capability negotiation]
        Validation[Schema compose, resolve<br/>and payload validation]
        CatalogAPI[Catalog operations]
        Checkout[Checkout session orchestrator]
        OrderAPI[Order query and webhook adapter]
        Idempotency[Idempotency store]
        Webhook[Signed webhook dispatcher]
    end

    subgraph Core[Aionn business modules]
        Identity[identity]
        Catalog[catalog]
        Promotion[promotion]
        Inventory[inventory]
        Ordering[ordering]
        Payment[payment]
        Shipping[shipping]
        Notification[notification]
    end

    subgraph Infrastructure[Shared runtime infrastructure]
        PostgreSQL[(PostgreSQL)]
        Redis[(Redis)]
        OpenSearch[(OpenSearch)]
        Outbox[Transactional outbox]
    end

    Client --> Discovery
    Client --> Security
    Security --> Negotiation
    Negotiation --> Validation
    Validation --> CatalogAPI
    Validation --> Checkout
    Validation --> OrderAPI

    Security --> Identity
    CatalogAPI --> Catalog
    Checkout --> Catalog
    Checkout --> Promotion
    Checkout --> Inventory
    Checkout --> Ordering
    Checkout --> Payment
    Checkout --> Shipping
    OrderAPI --> Ordering

    Checkout --> Idempotency
    Idempotency --> Redis
    Checkout --> PostgreSQL
    Catalog --> OpenSearch

    Ordering --> Outbox
    Payment --> Outbox
    Shipping --> Outbox
    Outbox --> OrderAPI
    OrderAPI --> Webhook
    Webhook --> Client
    Outbox --> Notification
    Client <-->|Handler-specific instrument acquisition| Credential
    Payment -->|Authorization / capture / refund| PSP
```

Arrows from UCP to business modules represent shared-kernel integration ports,
not imports of another module's private classes. Arrows back to UCP represent
durable integration events where delivery must survive process restarts.

## 4. Discovery and request processing

```mermaid
sequenceDiagram
    participant P as Agent / platform
    participant U as UCP adapter
    participant S as Schema engine
    participant C as Aionn commerce core

    P->>U: GET /.well-known/ucp
    U-->>P: Services, capabilities, handlers, signing keys
    P->>U: UCP request + credential (Bearer JWT / API key) + UCP-Agent
    U->>U: UcpHeaderFilter: request ID, HTTPS, JSON content type
    U->>U: UcpBuyerAuthenticationFilter / UcpAgentAuthenticationFilter
    U->>U: Check capability scope and reject insufficient scopes
    U->>U: UcpCallerResolver maps credential/identity link to customer
    U->>U: Enforce @IdempotentRequest on state-changing operations
    U->>C: Invoke shared integration ports (/internal/ucp/**)
    C-->>U: Business result
    U->>S: Validate response against pinned UCP 2026-08-25 schema
    S-->>U: Schema validation result
    U-->>P: UCP response
```

Runtime response validation never fetches remote schemas:
`PinnedUcpSchemaValidator` resolves only the pinned classpath bundle with
`https://ucp.dev/schemas/` authority binding and rejects path traversal.
Inbound requests are validated against the canonical operation schemas derived
from the pinned `ucp_request` annotations
(`requests/checkout-create.json`, `checkout-update.json`,
`checkout-complete.json`, `cart-create.json`, `cart-update.json`,
`catalog-search.json`, `catalog-lookup.json`, `catalog-product.json`) before
any business logic runs; failures map to `400 invalid_request`. DTO binding and
Bean Validation still apply, and the selected Stripe instrument additionally
requires a `saved_payment_method` credential with the buyer's saved payment
method id. The Stripe credential schema is published at the handler schema URL
and checked for credential shape, buyer ownership, and handler identity before
forwarding. Identity-linking calls continue to
use DTO binding and Bean Validation because the pinned spec does not define a
canonical identity-link response payload schema. Outbound webhooks use the
configured Ed25519/HMAC signing material, and webhook URLs are checked against
SSRF rules (no loopback, IPv4/IPv6 private or unique-local, link-local, or
metadata destinations).

The UCP HTTP interface is server-to-server. Browser CORS is not part of this
transport contract. Discovery is implemented by `DiscoveryController` at
`GET /.well-known/ucp`, explicitly permitted by `UcpSecurityConfig`, and the
generated business profile is validated at startup through
`BusinessProfileValidationPort`. Protected `/ucp/**` calls are authenticated by
the buyer/agent filters and authorized by capability scopes; `UcpHeaderFilter`
adds request correlation, HTTPS/content-type enforcement, and metrics
instrumentation.

## 5. Checkout-to-order flow

```mermaid
sequenceDiagram
    participant P as Agent / platform
    participant U as UCP adapter
    participant C as Catalog
    participant R as Promotion
    participant S as Shipping
    participant O as Ordering
    participant Pay as Payment
    participant CP as Credential provider
    participant PSP as Backend PSP
    participant E as Outbox

    P->>U: Create checkout + Idempotency-Key
    U->>C: Resolve products, variants and current prices
    U->>R: Evaluate discounts and vouchers
    U->>S: Quote fulfillment options
    U-->>P: Checkout with totals, options and messages

    P->>U: Update checkout selections
    U->>U: Recalculate authoritative checkout snapshot
    U-->>P: Updated checkout

    P->>U: Complete checkout (saved Stripe card, VNPay or COD + Idempotency-Key)
    U->>U: Resolve selected advertised handler and verify saved card ownership (if Stripe)
    U->>U: Resolve shipping destination
    U->>O: Place headless order with paymentMethodId and checkoutId idempotency key
    O->>O: Coordinate pricing, stock, voucher slots and pending order state
    O-->>U: Order reference
    U->>C: POST /internal/ucp/payments/initiate-saved { orderId, userId, paymentMethodId, gateway=STRIPE }
    C->>Pay: Stripe PaymentIntent confirm with saved card
    Pay-->>C: PAID (payment captured)
    C->>O: PaymentCaptured event approves order
    O-->>C: Order approved
    U->>U: Persist completed checkout session with safe payment metadata only
    U-->>P: Completed checkout and order confirmation
    O->>E: Durable order/payment/shipment lifecycle events
    E-->>U: Order lifecycle events
    U-->>P: Signed, retryable and idempotent order webhook
```

The diagram shows responsibility, not a single database transaction. The
existing `OrderPlacementPort` delegates to ordering's headless placement flow,
which already coordinates catalog pricing, stock, promotion, payment, and order
state. UCP must not independently reserve stock or authorize payment and then
also invoke that orchestration, because doing so would duplicate side effects.
Discount codes from the Discount extension (`discounts.codes`) travel with the
checkout session and are forwarded as `voucherCodes`; ordering classifies them
from promotion voucher metadata into the platform, shop, and free-shipping
voucher slots (one each per order) before applying them. Checkout quotes
preview those voucher discounts through promotion without consuming them
(platform then shop against the remaining goods subtotal, shipping against the
shipping fee) and return per-code `appliedDiscounts`, so UCP checkout totals and
`discounts.applied` reflect the expected discounts before completion; the
placed order remains the authoritative total.

In addition to the REST controllers, the adapter exposes the UCP shopping
capabilities through a Streamable HTTP MCP binding at `POST /ucp/mcp`
(advertised in discovery as a `"transport": "mcp"` service entry). The MCP
server is stateless JSON-RPC 2.0, reuses the same authentication filters and
application services as REST, and enforces per-tool scopes; it is implemented
inside the existing UCP service (no separate infrastructure), so ALB routing
for `/ucp/*` reaches it directly.

During `complete`, UCP inspects the `payment.instruments` list (preferring
`selected=true`, otherwise the first entry) and accepts only handler IDs
advertised in discovery:

- **Stripe saved card** (`stripe_tokenizer` / `vn.id.tuantranpro.api.stripe_tokenizer`)
  validates `credential.id` as a verified card owned by the authenticated buyer
  (listed via `list_payment_methods`), places the headless order with the
  handler ID as `paymentMethodId`, then calls the backend internal saved-payment
  endpoint with the method id, return URL, and checkout ID. The backend
  confirms a Stripe PaymentIntent; a captured payment publishes
  `PaymentCaptured`, which approves the order through the existing ordering
  flow. The handler uses the UCP Payment Authentication extension
  (`dev.ucp.common.payment.authentication`). When Stripe returns
  `requires_action` with a hosted challenge URL, UCP persists the checkout as
  `complete_in_progress` with a `dev.ucp.common.payment.three_ds_challenge`
  Action (`config.payment_instrument_id`, `config.url`) and `continue_url`. The
  platform presents the challenge surface, then reads Get Checkout; UCP syncs
  the pending payment with the backend internal sync endpoint and advances to
  `completed` when the PaymentIntent is captured or `canceled` when
  authentication fails. A declined or failed payment marks the checkout
  `canceled` and returns UCP `payment_failed`; backend `PaymentFailed` cancels
  the order and releases stock and vouchers. An uncaptured payment without a
  challenge URL triggers internal pending-payment cancellation before the same
  `payment_failed` response. If placing the order fails (for example an invalid
  voucher or unavailable item), UCP reverts the session to `incomplete` for
  correction/retry and maps backend 4xx failures to UCP client errors while
  reporting backend outages as recoverable `503 service_unavailable`. Device
  data collection is not emitted because the Stripe test/live PaymentIntent
  confirmation used here does not require a separate browser collection
  surface.
- **VNPay** (`vnpay` / `vn.id.tuantranpro.api.vnpay`) requires no credential.
  UCP places the headless order with `paymentMethodId=vnpay` and calls
  `POST /internal/ucp/payments/initiate-redirect`; the backend creates the
  VNPay payment and returns the signed hosted payment URL. UCP persists the
  checkout as `complete_in_progress` with that URL as `continue_url` and
  without a 3DS Action; the platform or agent presents the URL to the buyer,
  who completes payment on VNPay. Get Checkout syncs the pending payment via
  `POST /internal/ucp/payments/{paymentId}/sync`, moving the checkout to
  `completed` once the VNPay return/IPN confirms the payment or `canceled`
  when it fails. A failed initiation result returns `402 payment_failed`;
  a pending payment without a redirect URL triggers internal pending-payment
  cancellation before the same response.
- **Cash on Delivery** (`cod` / `vn.id.tuantranpro.api.cod`) requires no
  credential and places the order with `paymentMethodId=cod`.

Any other handler ID is rejected with `400 invalid_request` before an order is
placed. Checkout responses that carry Payment Authentication actions are
validated against the pinned composed `common/payment_authentication.json`
schema in addition to the Discount-composed checkout schema. The commerce
payment/order modules remain the authority for capture, cancellation, refund,
pricing, and stock semantics.

## 6. Ownership boundaries

| Concern | Owning module | UCP responsibility |
| --- | --- | --- |
| Product and variant truth | `catalog` | Map search, lookup and product views |
| Cart and order truth | `ordering` | Translate checkout completion and order reads |
| Available and reserved stock | `inventory` | Request reservation/commit/release |
| Voucher and discount rules | `promotion` | Expose negotiated discount extension |
| Shipment and rate truth | `shipping` | Expose fulfillment choices and lifecycle |
| Payment and refund truth | `payment` | Validate saved-card / VNPay instruments, forward to backend internal payment API; backend owns Stripe PaymentIntent confirmation, VNPay return/IPN, and refund |
| User, address and OAuth consent | `identity` | Implement identity-linking protocol boundary |
| Customer communications | `notification` | Trigger through internal events |
| Negotiated capabilities | `ucp` | Own negotiation result and protocol context |
| UCP checkout representation | `ucp` | Own protocol session and immutable snapshots |
| UCP idempotency and webhook delivery | `ucp` | Own protocol-specific delivery guarantees |

UCP checkout state is not the authoritative Aionn order. Before completion it
is a protocol session; after completion it references the authoritative order
owned by `ordering`.

## 7. Persistence and reliability

The UCP adapter may add tables such as:

```text
ucp_checkout_sessions
ucp_checkout_snapshots
ucp_idempotency_records
ucp_webhook_deliveries
```

Persist only state required for correctness, auditing, retries, or protocol
reconstruction. Product, stock, payment, and order state remains in its owning
module.

The session stores only display-safe payment metadata (`id`, `handler_id`, `type`, `selected`, `billing_address`, `display`); `credential` and nested token/secret fields are stripped before persistence and never echoed in responses or logs. Integrators still must not submit raw card data or PAN in the UCP payload; only buyer-owned `saved_payment_method` credentials are accepted by the advertised card handler, and Stripe `pm_...` tokens are rejected.

Fetched platform profiles and schemas are pinned resources rather than
unbounded source-of-truth tables. Runtime validation is performed offline
against the pinned `2026-08-25` bundle; no external schema fetch is required on
the request path.

State-changing UCP operations use the shared `@IdempotentRequest` support
(`required = true`, TTL `3600` seconds) backed by Redis when
`security.idempotency.enabled` is set. The controllers cover cart mutations,
checkout create/update/complete/cancel, and identity-link create/revoke; replay
and mismatch handling are enforced by the shared idempotency infrastructure.
The checkout ID itself is also passed to `OrderPlacementPort.placeHeadless` as
the stable order-placement idempotency key.

HTTP signatures authenticate the caller and protect message integrity;
idempotency provides safe retry and replay protection. The idempotency key must
be among the signed components when signatures are used. Webhooks must be
signed. Other request authentication mechanisms such as OAuth, API keys, or
mTLS may be used where the negotiated integration requires them.

Order webhooks use durable outbox delivery, stable event identifiers, bounded
retries, dead-letter handling, signatures, and idempotent consumption.

## 8. Delivery stages

```mermaid
flowchart LR
    A[Profile and REST foundation]
    B[Catalog conformance]
    C[Checkout without payment completion]
    D[Identity and secure completion]
    E[Payment and fulfillment]
    F[Order webhooks]
    G[Official conformance and Aionn E2E]
    H[Optional MCP transport]

    A --> B --> C --> D --> E --> F --> G --> H
```

Each stage should be testable with generated or official UCP payloads before
the next capability is advertised in the production profile. A capability must
not be advertised merely because its controller exists.

## 9. Version and schema policy

UCP uses date-based protocol releases. Aionn must pin an explicitly supported
release in its profile, generated DTOs or schemas, conformance configuration,
and compatibility tests. Production must not advertise `draft`, fetch mutable
schemas from a branch, or silently follow the `latest` alias.

Aionn currently pins UCP release `2026-08-25`. Runtime schemas, service
descriptions, and profile assets live under `src/main/resources/ucp/2026-08-25/`;
the verification bundle lives under
`src/test/resources/ucp-contract/2026-08-25/`. Production discovery advertises
only this version, and a release upgrade is treated as an explicit
compatibility project rather than silently following `latest` or a branch.

Runtime validation uses the Java JSON Schema validator with an offline resolver
over the pinned classpath assets (authority-bound to `https://ucp.dev/schemas/`).
It validates outgoing catalog, cart, checkout (through the composed Discount
extension schema), and order responses, inbound canonical operation request
payloads, and the startup discovery profile. The profile validator also enforces
UCP authority binding: every declared capability and payment-handler `schema`
URL must be `https` without userinfo and its host's reversed labels must be a
label-aligned prefix of the entity's reverse-domain name. The pinned spec does
not define a standalone identity-link response payload schema, so identity
linking keeps DTO/Bean Validation only.
`PinnedUcpContractBundleTest` verifies bundle provenance and checksums, while
`PinnedUcpSchemaValidatorTest` and `PinnedBusinessProfileValidatorTest` cover
schema, request, and discovery/authority validation.

## 10. Verification strategy

```mermaid
flowchart LR
    Schema[ucp-schema lint / resolve / validate]
    Contract[Controller and protocol contract tests]
    E2E[Aionn seeded E2E checkout]
    Conformance[Official UCP conformance suite]
    Sample[Official reference client happy path]

    Schema --> Contract --> E2E --> Conformance --> Sample
```

The official conformance suite can target any merchant server. Aionn should
provide deterministic fixture data for products, stock, discounts, shipping,
and buyers, plus a test-only simulation control protected by a secret if the
suite needs to advance payment or order states. Production business endpoints
must not expose simulation controls.

The acceptance gate for an advertised capability is:

- the pinned profile and all payload examples validate against resolved schemas;
- negative protocol, signature, idempotency, and authorization cases pass;
- the Aionn E2E test proves real module integration and compensation behavior;
- the applicable official conformance tests pass against the running app;
- at least one official reference client completes the supported happy path.

Official implementation references:

- [UCP specification](https://ucp.dev/2026-04-08/specification/overview/)
- [UCP source repository](https://github.com/Universal-Commerce-Protocol/ucp)
- [Schema composition and validation tool](https://github.com/Universal-Commerce-Protocol/ucp-schema)
- [Official conformance suite](https://github.com/Universal-Commerce-Protocol/conformance)
- [Official REST and A2A samples](https://github.com/Universal-Commerce-Protocol/samples)
- [Official Python SDK](https://github.com/Universal-Commerce-Protocol/python-sdk)
- [Official JavaScript SDK](https://github.com/Universal-Commerce-Protocol/js-sdk)
- [Google's UCP architecture walkthrough](https://developers.googleblog.com/under-the-hood-universal-commerce-protocol-ucp/)

## 11. Deployment boundary

The adapter is deployed as a standalone service behind the shared ALB, with its
own EC2 instance, PostgreSQL schema/database, Redis index, logs and runtime
secret:

```mermaid
flowchart LR
    subgraph Runtime[Runtime]
        ALB[Shared ALB] --> U1[UCP adapter]
        U1 -->|Internal HTTP API| M1[Commerce backend modules]
        M1 -->|Durable order events| U1
        Prom[Prometheus] -->|GET /actuator/prometheus<br/>X-Metrics-Token| U1
    end
```

The coupling that remains is the versioned internal HTTP contract. Keep the
request/response DTOs aligned with the backend ports, keep outbound payloads and
inbound requests validated through `UcpSchemaValidationPort` against the pinned
UCP schemas, retain handler checks for saved-card credentials and VNPay redirects, and keep
transport concerns out of the domain model so future contract changes stay
localized. Operational health is exposed at `/actuator/health` and
`/actuator/health/readiness`; Prometheus metrics are protected by
`UCP_METRICS_TOKEN`.
