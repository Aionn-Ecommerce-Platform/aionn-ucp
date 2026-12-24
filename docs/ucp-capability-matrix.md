# UCP Capability Matrix

**Protocol baseline:** `2026-08-25` (`v2026-08-25`, commit `cd78fb38e819de77d9b527d110476eccb876f1bd`).
Pinned schemas, REST service descriptions, and contract verification bundles are located in:

- Runtime schemas: [`src/main/resources/ucp/2026-08-25/`](../src/main/resources/ucp/2026-08-25/)
- Contract test bundle: [`src/test/resources/ucp-contract/2026-08-25/`](../src/test/resources/ucp-contract/2026-08-25/)

---

## 1. Architectural Role

The Universal Commerce Protocol (UCP) adapter (`aionn-ucp`) is a standalone **interoperability protocol adapter** for the Aionn commerce platform:

- **Discovery Endpoint:** `GET /.well-known/ucp`
- **REST Base Path:** `/ucp/v1`
- **OAuth 2.0 Discovery:** `GET /.well-known/oauth-authorization-server` (OIDC alias `GET /.well-known/openid-configuration`) and `GET /.well-known/oauth-protected-resource` (`/**` path-specific forms supported)
- **Integration Boundary:** Calls `aionn-ordering-service` through the internal `/internal/ucp/**` HTTP API or the typed gRPC commerce contract (`ucp-commerce-contracts:0.1.0`, `COMMERCE_TRANSPORT=grpc`). Ordering-service is the single commerce boundary and delegates to the other microservices through the shared contract ports (`com.aionn.contracts.port.*` from `aionn-platform-shared`, including `CartOperationsPort`, `OrderPlacementPort`, `CatalogQueryPort`, `OrderSnapshotQueryPort`).
- **Data Ownership:** Does not create duplicate commerce database tables. Checkout session state and external identity bindings are managed in the adapter's own database (`aionn_ucp`).

---

## 2. Capability Matrix

UCP discovery (`/.well-known/ucp`) advertises only capabilities that are fully implemented and enabled via configuration (`aionn.ucp.capabilities.*`). Every capability row and the payment handlers require a nonblank `UCP_REST_ENDPOINT`; when the endpoint is blank, discovery returns no services, capabilities, or payment handlers regardless of the flags. Discovery publishes the Stripe saved-card (`vn.id.tuantranpro.api.stripe_tokenizer`), VNPay hosted-page (`vn.id.tuantranpro.api.vnpay`) and Cash on Delivery (`vn.id.tuantranpro.api.cod`) payment handlers with spec/schema/config, and advertises the Discount extension (`dev.ucp.shopping.discount`) plus the Payment Authentication extension (`dev.ucp.common.payment.authentication`) when checkout is enabled. All advertised capability and payment-handler schema URLs are authority-bound and checked by `PinnedBusinessProfileValidator` at startup.

### Core Capabilities

| Capability | Canonical Schema | REST Endpoints | Implemented By | Implementation | Discovery Advertisement |
|---|---|---|---|---|---|
| **Cart**<br>`dev.ucp.shopping.cart` | `schemas/shopping/cart.json` | `POST /ucp/v1/carts`<br>`GET /ucp/v1/carts/{id}`<br>`PUT /ucp/v1/carts/{id}`<br>`POST /ucp/v1/carts/{id}/cancel` | `UcpCartController`<br>`UcpCartApplicationService`<br>`CartOperationsPort` | `Supported` | `true` (when `aionn.ucp.capabilities.cart=true`) |
| **Checkout**<br>`dev.ucp.shopping.checkout` | `schemas/shopping/checkout.json` | `POST /ucp/v1/checkout-sessions`<br>`GET /ucp/v1/checkout-sessions/{id}`<br>`PUT /ucp/v1/checkout-sessions/{id}`<br>`POST /ucp/v1/checkout-sessions/{id}/complete`<br>`POST /ucp/v1/checkout-sessions/{id}/cancel` | `UcpCheckoutController`<br>`UcpCheckoutApplicationService`<br>`OrderPlacementPort.placeHeadless` | `Supported` | `true` (when `aionn.ucp.capabilities.checkout=true`) |
| **Catalog Lookup**<br>`dev.ucp.shopping.catalog.lookup` | `schemas/shopping/catalog_lookup.json` | `POST /ucp/v1/catalog/lookup`<br>`POST /ucp/v1/catalog/product` | `UcpCatalogController`<br>`UcpCatalogApplicationService`<br>`CatalogQueryPort` | `Supported` | `true` (when `aionn.ucp.capabilities.catalog=true`) |
| **Catalog Search**<br>`dev.ucp.shopping.catalog.search` | `schemas/shopping/catalog_search.json` | `POST /ucp/v1/catalog/search` | `UcpCatalogController`<br>`UcpCatalogApplicationService`<br>`CatalogQueryPort` | `Supported` | `true` (when `aionn.ucp.capabilities.catalog=true`) |
| **Identity Linking**<br>`dev.ucp.common.identity_linking` | `schemas/common/identity_linking.json` | `POST /ucp/v1/identity/links`<br>`GET /ucp/v1/identity/links`<br>`GET /ucp/v1/identity/links/{platformId}/{platformSubject}`<br>`DELETE /ucp/v1/identity/links/{platformId}/{platformSubject}`<br>OAuth 2.0: `GET /ucp/oauth2/authorize`<br>`GET/POST /ucp/oauth2/consent`<br>`POST /ucp/oauth2/token`<br>`POST /ucp/oauth2/revoke`<br>`POST /ucp/oauth2/register` | `UcpIdentityController`<br>`UcpIdentityApplicationService`<br>`UcpIdentityLinkPort`<br>`UcpOAuthController`<br>`UcpOAuthApplicationService`<br>`UcpOAuthClientRegistrationService` | `Supported` | `true` (when `aionn.ucp.capabilities.identity-linking=true`) |
| **Order**<br>`dev.ucp.shopping.order` | `schemas/shopping/order.json` | `GET /ucp/v1/orders/{id}`<br>Outbound order lifecycle webhooks | `UcpOrderController`<br>`UcpOrderApplicationService`<br>`UcpOrderEventListener`<br>`RestClientUcpWebhookDispatcher` | `Supported` | `true` (when `aionn.ucp.capabilities.order=true`) |
| **Discount**<br>`dev.ucp.shopping.discount` | `schemas/shopping/discount.json` | Cart and Checkout `discounts.codes` / `discounts.applied` (composed with cart/checkout) | `UcpCartApplicationService`<br>`UcpCheckoutApplicationService` + ordering-service cart voucher/`CheckoutQuotePort` | `Supported` | `true` (when `aionn.ucp.capabilities.checkout=true`) |

The Discount extension accepts `discounts.codes` on cart create/update and checkout create/update (up to three unique codes per cart/checkout: one platform, one shop, and one free-shipping voucher). Ordering-service classifies each code from promotion voucher metadata into the corresponding platform/shop/shipping slot before applying it, rejecting unknown codes, duplicate codes, or a second code in the same slot. `codes: []` clears the discount and omitting `codes` leaves it unchanged. Cart responses include `discounts.codes`; checkout responses include `discounts.applied` with per-code applied amounts, a negative `discount` total and a `total` reflecting the previewed discounts per the pinned total schema. Ordering-service's `OrderingCheckoutQuoteAdapter` previews vouchers through promotion without consuming them (platform then shop against the remaining goods subtotal, shipping against the shipping fee) and completed checkouts pass the order ID so applied vouchers replay; the placed order remains the authoritative total. Incoming requests are validated against the pinned request schemas that compose cart/checkout with the Discount extension.

### Payment Handler

| Handler | Handler ID / Registry Key | Credential Flow | Discovery Advertisement |
|---|---|---|---|
| **Stripe Saved Card** | `stripe_tokenizer` / `vn.id.tuantranpro.api.stripe_tokenizer` | Buyer selects a card saved on their Aionn account (listed via `list_payment_methods`) and submits its id in `payment.instruments[].credential` as `{type:'saved_payment_method', id:...}`; UCP verifies ownership and forwards it once to ordering-service `POST /internal/ucp/payments/initiate-saved`, which delegates to payment-service to confirm the PaymentIntent; 3DS `requires_action` returns `complete_in_progress` + `dev.ucp.common.payment.three_ds_challenge` Action, and Get Checkout syncs via ordering-service to completed/canceled; credentials are redacted from persisted session state and responses. Raw card numbers and `pm_...` tokens are rejected. | `true` when `UCP_REST_ENDPOINT` is nonblank; spec/schema served under `/ucp/schemas/stripe-tokenizer.*`; Payment Authentication extension advertised |
| **VNPay Hosted Page** | `vnpay` / `vn.id.tuantranpro.api.vnpay` | Platform submits a selected instrument with `handler_id: "vnpay"` and `type: "bank"`; no credential is required; UCP places the order through ordering-service with `paymentMethodId=vnpay`, calls `POST /internal/ucp/payments/initiate-redirect`, and returns `complete_in_progress` with `continue_url` set to the signed VNPay payment URL; Get Checkout syncs via ordering-service to completed/canceled. | `true` when `UCP_REST_ENDPOINT` is nonblank; spec/schema served under `/ucp/schemas/vnpay.*` |
| **Cash on Delivery** | `cod` / `vn.id.tuantranpro.api.cod` | Platform submits a selected instrument with `handler_id: "cod"` and `type: "cash"`; no credential is required; UCP places the order through ordering-service with `paymentMethodId=cod`. | `true` when `UCP_REST_ENDPOINT` is nonblank; spec/schema served under `/ucp/schemas/cod.*` |

Any other payment handler ID is rejected with `400 invalid_request`; only handlers advertised in discovery are accepted.

### Optional Extensions (Unadvertised)

The following extensions exist in UCP specifications but are not advertised by Aionn (`advertised=false`):

| Extension | Canonical Schema | Implementation | Discovery Advertisement | Note |
|---|---|---|---|---|
| **Buyer Consent** | `schemas/shopping/buyer_consent.json` | `Internal only` | `false` | Handled internally by Identity module; not exposed via UCP extension. |
| **Fulfillment** | `schemas/shopping/fulfillment.json` | `Internal only` | `false` | Shipping module manages logistics internally; not exposed as UCP selection. |
| **Payment Terms** | `schemas/common/payment_terms.json` | `Internal only` | `false` | Internal payment flows only; not exposed as UCP payment terms. |
| **Location Lookup & Search** | `schemas/common/location_lookup.json`<br>`schemas/common/location_search.json` | `Internal only` | `false` | Standard address management used instead. |
| **Loyalty** | `schemas/common/loyalty.json` | `Unimplemented` | `false` | No loyalty system in platform. |

---

## 3. Implementation Highlights

- **Cart:** Full CRUD lifecycle, strict IDOR ownership checks, repricing via catalog/pricing ports, minor-unit conversions, Discount extension `discounts.codes` mapping (platform/shop/free-shipping voucher slots), offline request/response schema validation.
- **Checkout:** Ephemeral session coordination (`UcpCheckoutSession`), Discount extension mapping (up to three codes persisted in `voucher_codes` and forwarded as `voucherCodes`), incomplete session reuse, strict payment handler selection (only advertised Stripe, VNPay and COD handlers), delegation to ordering-service's headless placement (`OrderPlacementPort.placeHeadless(...)` via `/internal/ucp/orders/headless` or gRPC) plus internal Stripe saved-card payment confirmation or VNPay redirect initiation before completion, Payment Authentication response validation, and payment credential redaction before persistence.
- **Payment:** Stripe saved-card handler using cards stored on the buyer's Aionn account and Stripe test/live credentials from `aionn-payment-service`, VNPay hosted-page handler using `aionn-payment-service`'s VNPay sandbox/production credentials, plus Cash on Delivery; payment calls go through ordering-service's `/internal/ucp/payments/**` API; only buyer-owned `saved_payment_method` credentials are accepted for Stripe; `PaymentCaptured` from payment-service approves the order through ordering-service; 3DS challenge uses the `dev.ucp.common.payment.three_ds_challenge` Action and Get Checkout sync; VNPay returns `complete_in_progress` with `continue_url` and relies on payment-service's VNPay return/IPN plus Get Checkout sync; failed/uncaptured payments return `payment_failed` or cancel the checkout when sync reports failure.
- **MCP transport:** Streamable HTTP JSON-RPC endpoint `POST /ucp/mcp` (advertised as `"transport": "mcp"` in `/.well-known/ucp`) exposes the same shopping capabilities as MCP tools plus account helpers (`list_payment_methods`, `list_my_vouchers`) with per-tool scope enforcement. It accepts `X-UCP-Api-Key`, buyer/platform credentials and OAuth access tokens (`Authorization: Bearer ucpat_...`); unauthenticated requests get `401` with a `WWW-Authenticate` `resource_metadata` challenge, and OAuth tool-scope denials return HTTP `403` with `error="insufficient_scope"` and the required `scope`. `complete_checkout` returns `complete_in_progress` + `continue_url` for VNPay/3DS hosted handoffs and `completed` for COD/saved-card payments without 3DS.
- **Inbound validation:** Canonical request schemas under `src/main/resources/ucp/2026-08-25/requests/` validate checkout create/update/complete, cart create/update, and catalog search/lookup/product payloads; violations map to `400 invalid_request`.
- **Catalog:** Filtered pagination, minor-unit price range queries, batch SKU lookup, variant availability mapping.
- **Authentication:** OAuth 2.0 access tokens (`Authorization: Bearer ucpat_...`, validated by `UcpOAuthBearerFilter` against hashed tokens, parent refresh token, identity link and client), Buyer JWT (`UcpBuyerAuthenticationFilter`, verified locally by HMAC with `UCP_BUYER_JWT_SECRET` / `UCP_BUYER_JWT_ISSUER`, falling back to ordering-service `/internal/ucp/auth/me`), agent API key (via ordering-service `/internal/ucp/agents/authenticate` → identity-service `agent_identities`, hashed key/status/expiry) and provisioned platform keys. Agent keys act as their owner; platform keys must resolve a subject through a durable identity link (`X-UCP-Subject`) or remain an isolated platform guest.
- **Authorization:** `UcpScopePolicy` (with `403 insufficient_scope`; legacy permission names accepted and `scope:basic` expanding to read-only access) is enforced for **agent API keys and OAuth access tokens**. OAuth scopes map to internal permissions (`dev.ucp.shopping.cart:manage` → cart read/write; `dev.ucp.shopping.checkout:manage` → checkout read/write/complete + account read; `dev.ucp.shopping.order:read` → order read). Provisioned platform keys bypass this policy and are bounded by their configured platform/identity link; buyer JWTs use resource ownership checks and admin/staff role rejection for checkout completion.
- **Identity Linking:** External `platformId` + `platformSubject` composite key binding with active/revoked lifecycle, resolved to the owning customer on cart/checkout/order calls. OAuth links use `platformSubject=oauth_<clientId>_<customerId>` with metadata `link_type=oauth`, `client_id`, `client_name`; RFC 7591 dynamic clients are stored hashed in `ucp_oauth_clients` and admitted under per-caller rate limits; consent is rendered by the storefront `/oauth/consent` page; re-authorization, REST re-link, revocation and refresh-token revocation retire the corresponding tokens.
- **Order & Webhooks:** Canonical order snapshot lookup through ordering-service; ordering-service's `UcpOrderEventForwarder` posts outbox order lifecycle events (`OrderPlaced`, `OrderApproved`, `OrderShipped`, `OrderCompleted`, `OrderCancelled`) to UCP `POST /internal/ucp/events`, and UCP provides durable webhook delivery with SSRF protection and exponential retry.
- **Observability:** Micrometer metrics (`ucp_requests_total`, `ucp_requests_duration_seconds`, `ucp_webhooks_total`) exported at `/actuator/prometheus`, protected by `X-Metrics-Token` (`UCP_METRICS_TOKEN`), plus public health/readiness probes and OpenTelemetry tracing over OTLP (`OTEL_EXPORTER_OTLP_TRACES_ENDPOINT`, propagated across gRPC calls by `GrpcTracingClientInterceptor`).

---

## 4. Verification

```powershell
# Run UCP adapter tests and build the bootable jar (from aionn-ucp)
.\gradlew.bat test bootJar

# OAuth identity-linking checks against the local stack (gateway on :8080)
python -I tools\oauth-demo\smoke_check.py http://localhost:8080
python -I tools\oauth-demo\dcr_check.py --base-url http://localhost:8080
python -I tools\oauth-demo\e2e_check.py --base-url http://localhost:8080

# Contract bundle provenance and fixture checks currently live in the legacy
# aionn-modulith-backend repository (scripts/ucp/)
python ..\aionn-modulith-backend\scripts\ucp\check-ucp-contract-bundle.py --upstream <path-to-ucp-repo>

# Build reference schema validator (clean ucp-schema checkout)
docker run --rm -v "<path-to-ucp-schema-repo>:/work" -w /work rust:1.89 cargo test --locked

# Validate released scaffolds against canonical schemas (offline)
python ..\aionn-modulith-backend\scripts\ucp\check-ucp-reference-fixtures.py --validator <path-to-ucp-schema-repo>
```
