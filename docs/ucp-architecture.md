# UCP Architecture

## 1. Architectural position

Universal Commerce Protocol (UCP) is an external commerce protocol, not an
Aionn business domain. The UCP adapter runs as a standalone service in front of
Aionn's commerce backend and is the only component that speaks UCP.

```mermaid
flowchart TB
    Platform[UCP platform<br/>AI agent / app]
    Credential[Credential provider / tokenizer]
    PSP[PSP / payment processor]

    UCP[UCP adapter service<br/>aionn-ucp]

    subgraph Backend[Aionn commerce backend · microservices]
        Ordering[aionn-ordering-service<br/>/internal/ucp/** · gRPC :9092]
        Core[Catalog · Inventory · Promotion · Payment · Shipping · Identity · Notification]
        Ordering --> Core
    end

    Platform -->|UCP REST / MCP via ALB and gateway| UCP
    Platform <-->|Acquire opaque instrument<br/>using negotiated handler| Credential
    UCP -->|HTTP /internal/ucp/** or gRPC| Ordering
    Ordering -->|Order events POST /internal/ucp/events| UCP
    Core -->|Process submitted instrument| PSP
```

The UCP adapter translates and orchestrates protocol operations. It must not
duplicate ownership of products, inventory, orders, payments, shipments,
promotions, or identities. `aionn-ordering-service` is its single commerce
integration boundary: UCP calls ordering-service over HTTP `/internal/ucp/**`
or the typed gRPC commerce contract (`COMMERCE_TRANSPORT=grpc`,
`COMMERCE_GRPC_TARGET=aionn-ordering-service:9092`), and ordering-service
delegates to the other microservices through the shared contract ports.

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
  the saved method id once to ordering-service's internal UCP API
  (`POST /internal/ucp/payments/initiate-saved`), and never stores or echoes the
  credential. Raw card numbers and Stripe `pm_...` tokens are rejected.
- **VNPay hosted page** (`vn.id.tuantranpro.api.vnpay`, schema at
  `https://api.tuantranpro.id.vn/ucp/schemas/vnpay.json`). The platform submits a
  selected instrument with `handler_id: "vnpay"` and `type: "bank"`; no
  credential is required. The adapter places the order through ordering-service
  with `paymentMethodId=vnpay` and starts a VNPay payment through
  `POST /internal/ucp/payments/initiate-redirect`, returning
  `complete_in_progress` with the signed VNPay URL in `continue_url`.
- **Cash on Delivery** (`vn.id.tuantranpro.api.cod`, schema at
  `https://api.tuantranpro.id.vn/ucp/schemas/cod.json`). The platform submits a
  selected instrument with `handler_id: "cod"` and `type: "cash"`; no
  credential is required and the adapter places the order through
  ordering-service with `paymentMethodId=cod`.

`aionn-payment-service` (called by ordering-service) confirms Stripe
PaymentIntents and VNPay return/IPN callbacks and owns all authorization,
capture, refund, and payment state. Any handler other than the three advertised
handlers is rejected with `400 invalid_request`; unsupported payment handlers
remain unadvertised.

## 2. Repository structure

This adapter is a standalone Spring Boot service. It reaches the commerce
backend only through `aionn-ordering-service`'s internal `/internal/ucp/**` API
or the typed gRPC commerce contract; it never accesses any commerce database
directly.

```text
aionn-ucp/
  src/main/java/com/aionn/ucp/
    adapter/rest/
      advice/, config/           Error handling and Spring Security filter chain
      controller/                Discovery, cart, catalog, checkout, order,
                                 identity, OAuth, MCP and internal event endpoints
      dto/                       UCP request/response models
      filter/                    Header, OAuth bearer, buyer/agent auth,
                                 internal-token and metrics-token filters
      support/                   Caller/identity resolution
    application/
      account/, cart/, catalog/, checkout/, identity/, oauth/, order/
      policy/                    Protocol and scope policies
      port/out/                  Commerce, persistence, OAuth client/store,
                                 schema, signing, webhook and metrics abstractions
      dto/event/                 Internal UCP order event payload
    domain/
      model/                     Checkout session
      exception/                 UCP protocol exceptions
      util/                      Currency conversion
    infrastructure/
      config/                    UCP, commerce transport, OAuth, buyer-token,
                                 internal-token and metrics properties
      integration/aionn/         Commerce transport (REST + typed gRPC clients
                                 and adapters, trace-context interceptor)
      observability/             Micrometer metrics adapter
      oauth/                     OAuth client registry (configured + dynamic)
      persistence/               JPA sessions, identity links, OAuth clients,
                                 authorization codes and tokens
      policy/                    Spring-backed protocol policy
      scheduling/                Expired checkout-session cleanup
      schema/                    Pinned profile and JSON Schema validators
      security/                  Ed25519 HTTP Message Signatures
      web/                       Shared idempotency support
      webhook/                   Durable webhook delivery and scheduler
  src/main/resources/
    ucp/2026-08-25/              Pinned runtime schemas and profile assets
    db/                          Flyway schema migrations (V1.0, V901, V902, V903)
```

The Aionn microservices (`aionn-ordering-service`, `aionn-catalog-service`,
`aionn-inventory-service`, `aionn-payment-service`, `aionn-shipping-service`,
`aionn-promotion-service`, `aionn-identity-service`, `aionn-notification-service`)
keep ownership of their domains; ordering-service exposes the `/internal/ucp/**`
HTTP endpoints and the `:9092` gRPC server used by UCP.

## 3. Runtime component view

```mermaid
flowchart TB
    Platform[UCP platform / AI agent]
    Credential[Credential provider / tokenizer]
    PSP[PSP / payment processor]

    subgraph Adapter[UCP adapter · aionn-ucp pod]
        direction TB
        Discovery[Discovery profile<br/>/.well-known/ucp]
        Security[Credential auth, identity links,<br/>capability scopes and idempotency]
        Negotiation[Capability negotiation]
        Validation[Schema compose, resolve<br/>and payload validation]
        Operations["Catalog operations<br/>Checkout session orchestrator<br/>Order query and MCP binding"]
        Idempotency[(Idempotency store)]
        Webhook[Signed webhook dispatcher]

        Security --> Negotiation --> Validation --> Operations
        Operations --> Idempotency
        Operations --> Webhook
    end

    Ordering["aionn-ordering-service<br/>/internal/ucp/** HTTP · gRPC :9092"]
    Core["Other commerce microservices<br/>catalog · inventory · promotion<br/>payment · shipping · identity · notification"]

    subgraph Infra[Runtime infrastructure]
        Stores[("Shared data stores<br/>PostgreSQL · Redis · OpenSearch")]
        Obs[Prometheus · Grafana · Loki · Jaeger]
    end

    Platform -->|ALB → Traefik → gateway| Discovery
    Platform -->|OAuth 2.0 authorize / token / DCR| Security
    Platform --> Security
    Platform <-->|Handler-specific instrument acquisition| Credential

    Security -->|identity links and callers| Ordering
    Operations --> Ordering
    Ordering --> Core
    Operations -->|checkout sessions| Stores
    Idempotency -->|Redis| Stores
    Ordering -->|order events POST /internal/ucp/events| Webhook
    Core -->|Authorization / capture / refund| PSP
    Webhook -->|Signed webhooks| Platform
    Obs -.->|scrape · logs · OTLP traces| Adapter
```

UCP calls only ordering-service over HTTP `/internal/ucp/**` or the typed gRPC
commerce contract (`COMMERCE_TRANSPORT=grpc`); ordering-service delegates to
the other microservices through `aionn-platform-shared` contract ports. Order
events originate in ordering-service's transactional outbox and are posted by
`UcpOrderEventForwarder` to `UCP_EVENT_URL`
(`http://aionn-ucp:8081/internal/ucp/events`), where UCP persists them for
durable webhook delivery.

## 4. Discovery and request processing

```mermaid
sequenceDiagram
    participant P as Agent / platform
    participant U as UCP adapter
    participant S as Schema engine
    participant C as aionn-ordering-service<br/>internal UCP API

    P->>U: GET /.well-known/ucp
    U-->>P: Services, capabilities, handlers, signing keys
    P->>U: UCP request + credential (OAuth bearer / Bearer JWT / API key) + UCP-Agent
    U->>U: UcpHeaderFilter: request ID, HTTPS, JSON content type
    U->>U: UcpOAuthBearerFilter / UcpBuyerAuthenticationFilter / UcpAgentAuthenticationFilter
    U->>U: Check capability scope and reject insufficient scopes
    U->>U: UcpCallerResolver maps credential/identity link to customer
    U->>U: Enforce @IdempotentRequest on state-changing operations
    U->>C: Invoke /internal/ucp/** (HTTP) or gRPC commerce contract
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
`BusinessProfileValidationPort`. The OAuth 2.0 authorization server endpoints
(`/ucp/oauth2/**`) and the RFC 8414 / RFC 9728 discovery documents are public and
validated by the OAuth controller/service themselves. Protected `/ucp/**` calls are
authenticated by the OAuth bearer, buyer and agent filters and authorized by capability
scopes; `UcpHeaderFilter` adds request correlation, HTTPS/content-type enforcement, and
metrics instrumentation.

## 5. Checkout-to-order flow

```mermaid
sequenceDiagram
    participant P as Agent / platform
    participant U as UCP adapter
    participant O as aionn-ordering-service<br/>internal UCP API
    participant Core as Catalog · Inventory ·<br/>Promotion · Shipping
    participant Pay as aionn-payment-service
    participant CP as Credential provider
    participant PSP as PSP
    participant E as Ordering outbox

    P->>U: Create checkout + Idempotency-Key
    U->>O: Resolve products, prices, stock and voucher preview (/internal/ucp/** or gRPC)
    O->>Core: Catalog lookup, pricing and voucher preview
    U-->>P: Checkout with totals, options and messages

    P->>U: Update checkout selections
    U->>O: Recompute checkout quote
    U-->>P: Updated checkout

    P->>U: Complete checkout (saved Stripe card, VNPay or COD + Idempotency-Key)
    U->>U: Resolve selected advertised handler and verify saved card ownership (if Stripe)
    U->>U: Resolve shipping destination
    U->>O: Place headless order with paymentMethodId and checkoutId idempotency key
    O->>Core: Coordinate pricing, stock reservation, voucher slots and pending order state
    O-->>U: Order reference
    U->>O: POST /internal/ucp/payments/initiate-saved { orderId, userId, paymentMethodId, gateway=STRIPE }
    O->>Pay: Initiate / confirm Stripe PaymentIntent with saved card
    Pay->>PSP: Confirm PaymentIntent
    PSP-->>Pay: PAID (payment captured)
    Pay-->>O: PaymentCaptured event
    O->>O: Approve order
    O-->>U: Order approved / snapshot
    U->>U: Persist completed checkout session with safe payment metadata only
    U-->>P: Completed checkout and order confirmation
    O->>E: Order lifecycle events (OrderPlaced / Approved / Shipped / Completed / Cancelled)
    E-->>O: UcpOrderEventForwarder forwards the event
    O->>U: POST http://aionn-ucp:8081/internal/ucp/events (X-Internal-Token)
    U-->>P: Signed, retryable and idempotent order webhook
```

The diagram shows responsibility, not a single database transaction. UCP's
`OrderPlacementPort` adapter calls ordering-service's headless placement flow
(`/internal/ucp/orders/headless`, or the gRPC equivalent), which already
coordinates catalog pricing, stock, promotion, payment, and order state
internally through the other microservices. UCP must not independently reserve
stock or authorize payment and then also invoke that orchestration, because
doing so would duplicate side effects.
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
inside the existing UCP service (no separate infrastructure). In Kubernetes the
gateway routes the UCP paths to `aionn-ucp` via `UCP_URI`
(`http://aionn-ucp:8081`), after ALB → Traefik Ingress → gateway.

During `complete`, UCP inspects the `payment.instruments` list (preferring
`selected=true`, otherwise the first entry) and accepts only handler IDs
advertised in discovery:

- **Stripe saved card** (`stripe_tokenizer` / `vn.id.tuantranpro.api.stripe_tokenizer`)
  validates `credential.id` as a verified card owned by the authenticated buyer
  (listed via `list_payment_methods`), places the headless order with the
  handler ID as `paymentMethodId`, then calls ordering-service's internal
  saved-payment endpoint with the method id, return URL, and checkout ID.
  Ordering-service delegates the confirmation to `aionn-payment-service`;
  a captured payment publishes `PaymentCaptured`, which approves the order
  through the ordering flow. The handler uses the UCP Payment Authentication extension
  (`dev.ucp.common.payment.authentication`). When Stripe returns
  `requires_action` with a hosted challenge URL, UCP persists the checkout as
  `complete_in_progress` with a `dev.ucp.common.payment.three_ds_challenge`
  Action (`config.payment_instrument_id`, `config.url`) and `continue_url`. The
  platform presents the challenge surface, then reads Get Checkout; UCP syncs
  the pending payment with the internal sync endpoint and advances to
  `completed` when the PaymentIntent is captured or `canceled` when
  authentication fails. A declined or failed payment marks the checkout
  `canceled` and returns UCP `payment_failed`; `PaymentFailed` from
  payment-service cancels the order and releases stock and vouchers. An
  uncaptured payment without a challenge URL triggers internal pending-payment
  cancellation before the same `payment_failed` response. If placing the order
  fails (for example an invalid voucher or unavailable item), UCP reverts the
  session to `incomplete` for correction/retry and maps ordering-service 4xx
  failures to UCP client errors while reporting outages as recoverable
  `503 service_unavailable`. Device data collection is not emitted because the
  Stripe test/live PaymentIntent confirmation used here does not require a
  separate browser collection surface.
- **VNPay** (`vnpay` / `vn.id.tuantranpro.api.vnpay`) requires no credential.
  UCP places the headless order with `paymentMethodId=vnpay` and calls
  `POST /internal/ucp/payments/initiate-redirect`; ordering-service and
  payment-service create the VNPay payment and return the signed hosted payment
  URL. UCP persists the checkout as `complete_in_progress` with that URL as
  `continue_url` and without a 3DS Action; the platform or agent presents the
  URL to the buyer, who completes payment on VNPay. Get Checkout syncs the
  pending payment via `POST /internal/ucp/payments/{paymentId}/sync`, moving the
  checkout to `completed` once the VNPay return/IPN confirms the payment or
  `canceled` when it fails. A failed initiation result returns `402 payment_failed`;
  a pending payment without a redirect URL triggers internal pending-payment
  cancellation before the same response.
- **Cash on Delivery** (`cod` / `vn.id.tuantranpro.api.cod`) requires no
  credential and places the order with `paymentMethodId=cod`.

Any other handler ID is rejected with `400 invalid_request` before an order is
placed. Checkout responses that carry Payment Authentication actions are
validated against the pinned composed `common/payment_authentication.json`
schema in addition to the Discount-composed checkout schema. Ordering-service
and payment-service remain the authority for capture, cancellation, refund,
pricing, and stock semantics.

## 6. Ownership boundaries

| Concern | Owning microservice | UCP responsibility |
| --- | --- | --- |
| Product and variant truth | `aionn-catalog-service` | Map search, lookup and product views |
| Cart and order truth | `aionn-ordering-service` | Translate checkout completion and order reads through the internal UCP API |
| Available and reserved stock | `aionn-inventory-service` | Request reservation/commit/release (via ordering-service) |
| Voucher and discount rules | `aionn-promotion-service` | Expose negotiated discount extension (via ordering-service) |
| Shipment and rate truth | `aionn-shipping-service` | Expose fulfillment choices and lifecycle (via ordering-service) |
| Payment and refund truth | `aionn-payment-service` | Validate saved-card / VNPay instruments and forward them via ordering-service's internal UCP API (`/internal/ucp/payments/**`); payment-service owns Stripe PaymentIntent confirmation, VNPay return/IPN, and refunds |
| User and address | `aionn-identity-service` | Verify storefront buyer JWTs locally (HMAC secret/issuer) or fall back to `/internal/ucp/auth/me` |
| OAuth authorization server, consent data and identity links | `aionn-ucp` (storefront renders `/oauth/consent`) | Own OAuth endpoints, DCR, scopes/tokens, identity-link lifecycle and linked-app management |
| Customer communications | `aionn-notification-service` | Trigger through internal events |
| Negotiated capabilities | `aionn-ucp` | Own negotiation result and protocol context |
| UCP checkout representation | `aionn-ucp` | Own protocol session and immutable snapshots |
| UCP idempotency and webhook delivery | `aionn-ucp` | Own protocol-specific delivery guarantees |

UCP checkout state is not the authoritative Aionn order. Before completion it
is a protocol session; after completion it references the authoritative order
owned by `aionn-ordering-service`.

## 7. Persistence and reliability

The UCP adapter owns its own logical PostgreSQL database `aionn_ucp` (role
`aionn_ucp_app`; in staging it is one database on the shared RDS instance,
locally it is the separate `postgres-ucp` container). Flyway migrations
`V1.0__init_ucp_schema.sql`, `V901.0__checkout_voucher_codes.sql`,
`V902.0__ucp_oauth.sql` and `V903.0__ucp_oauth_clients.sql` create:

```text
ucp_checkout_sessions
ucp_identity_links
ucp_webhook_deliveries
ucp_oauth_authorization_codes
ucp_oauth_tokens
ucp_oauth_clients
shedlock
```

OAuth authorization codes, access/refresh tokens and client secrets are stored only as
SHA-256 hashes; access tokens are bound to their parent refresh token and identity link.

Persist only state required for correctness, auditing, retries, or protocol
reconstruction. Product, stock, payment, and order state remains in its owning
microservice; idempotency records live in Redis (`@IdempotentRequest`), not in a
UCP table.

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

Callers authenticate with OAuth 2.0 access tokens (`Authorization: Bearer ucpat_...`,
linked-customer scopes), storefront buyer JWTs, agent API keys (`X-UCP-Api-Key`) or
provisioned platform keys; HTTP signatures can additionally protect message integrity,
and idempotency provides safe retry and replay protection. The idempotency key must be
among the signed components when signatures are used. Webhooks must be signed.
Revoking an OAuth link or a live refresh token invalidates every token issued under it.

Order lifecycle events originate in ordering-service's transactional outbox;
`UcpOrderEventForwarder` posts them to UCP `POST /internal/ucp/events` with
`X-Internal-Token`. UCP persists a `ucp_webhook_deliveries` row per target
webhook and uses stable event identifiers, bounded retries, backoff,
dead-letter handling, signatures, and idempotent consumption.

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

In AWS staging (`aionn-infra`), UCP runs as the `aionn-ucp` Deployment/Service
(one replica) in namespace `aionn` on the single k3s EC2 node, together with the
other microservices. It does not have its own EC2 instance; it uses its own
logical database `aionn_ucp` on the shared RDS PostgreSQL instance, Redis
index 1 on the shared ElastiCache Redis, and configuration from the
`aionn-runtime` and `aionn-db-ucp` Kubernetes secrets.

```mermaid
flowchart LR
    subgraph Runtime[AWS staging · single k3s EC2 node]
        ALB[ALB + ACM] --> Traefik[Traefik Ingress]
        Traefik --> GW[aionn-gateway :8080]
        GW -->|UCP_URI| U1[aionn-ucp pod :8081]
        U1 -->|HTTP /internal/ucp/** or gRPC :9092| O1[aionn-ordering-service]
        O1 -->|POST /internal/ucp/events<br/>X-Internal-Token| U1
        O1 --> Core[other commerce microservices]
        Prom[Prometheus] -->|GET /actuator/prometheus<br/>X-Metrics-Token| U1
        Jaeger[Jaeger] -.->|OTLP traces| U1
        Loki[Promtail → Loki] -.->|logs| U1
    end
```

The gateway routes `/.well-known/ucp`, `/ucp/v1/**`, `/ucp/mcp`,
`/ucp/schemas/**`, and `/ucp/catalog/**` to UCP via `UCP_URI`
(`http://aionn-ucp:8081`); the ALB health check targets the gateway's hostless
readiness Ingress path, while Kubernetes probes UCP at `/actuator/health*`. In
local Docker Compose, UCP is published on host port `8091` (`8091:8081`) and
reaches ordering-service by Compose service name with `COMMERCE_TRANSPORT=grpc`
and `COMMERCE_GRPC_TARGET=aionn-ordering-service:9092`.

The coupling that remains is the versioned internal HTTP `/internal/ucp/**`
contract plus the typed gRPC commerce contract `ucp-commerce-contracts:0.1.0`.
Keep the request/response DTOs aligned with ordering-service, keep outbound
payloads and inbound requests validated through `UcpSchemaValidationPort`
against the pinned UCP schemas, retain handler checks for saved-card credentials
and VNPay redirects, and keep transport concerns out of the domain model so
future contract changes stay localized. Operational health is exposed at
`/actuator/health` and `/actuator/health/readiness`; Prometheus metrics are
protected by `UCP_METRICS_TOKEN`, and OpenTelemetry traces are exported over OTLP
to Jaeger (`OTEL_EXPORTER_OTLP_TRACES_ENDPOINT`).
