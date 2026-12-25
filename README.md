# Aionn UCP Adapter

Standalone Universal Commerce Protocol adapter for the Aionn commerce platform.

The adapter owns UCP protocol models, discovery, schema validation, checkout sessions,
identity links and webhook delivery. It advertises the Stripe tokenized-card
(`vn.id.tuantranpro.stripe_tokenizer`), VNPay hosted-page (`vn.id.tuantranpro.vnpay`)
and Cash on Delivery (`vn.id.tuantranpro.cod`) payment handlers plus the Discount
and Payment Authentication extensions. It talks to the Aionn commerce backend only through
`aionn-ordering-service`: HTTP `/internal/ucp/**` or the typed gRPC contract
`ucp-commerce-contracts` (`COMMERCE_TRANSPORT=grpc`), without accessing any commerce
database. Ordering-service is the single integration boundary and delegates to catalog,
inventory, promotion, payment, shipping, identity and notification services through shared
contract ports.

The adapter also hosts the OAuth 2.0 authorization server for UCP identity linking:
Authorization Code with mandatory PKCE (S256), RFC 8414 metadata (plus an OIDC discovery
alias), RFC 9728 protected-resource metadata, RFC 7591 Dynamic Client Registration, RFC
9207 `iss`, opaque bearer tokens and RFC 7009 revocation. Customers sign in on the
storefront consent page (`<storefront>/oauth/consent`) and manage or revoke linked AI apps
at `/account/agent-identities`.

In addition to the REST binding (`/ucp/v1/**`), the adapter exposes a Streamable HTTP
MCP binding at `POST /ucp/mcp` (advertised in `/.well-known/ucp` with
`"transport": "mcp"`). MCP clients authenticate with an agent/platform API key
(`X-UCP-Api-Key`) or with a linked-customer OAuth access token
(`Authorization: Bearer ucpat_...`). Unauthenticated calls receive `401` with a
`WWW-Authenticate: Bearer realm="...", resource_metadata="..."`
challenge so OAuth-capable MCP clients can discover the authorization server. MCP
clients get UCP shopping tools (`search_catalog`, `lookup_catalog`, `get_product`,
`create_cart`/`get_cart`/`update_cart`/`cancel_cart`, `create_checkout`/`get_checkout`/
`update_checkout`/`complete_checkout`/`cancel_checkout`, `get_order`) plus account
helpers (`list_payment_methods`, `list_my_vouchers`); per-tool scope checks mirror
the REST endpoints. OAuth tokens outside their granted scopes get `403` with
`WWW-Authenticate: Bearer error="insufficient_scope", scope="...", resource_metadata="..."`.

## Architecture

```text
Internet / AI agent
        |
  ALB + ACM (tuantranpro.id.vn)
        |
  Traefik Ingress (k3s)
        |
  aionn-gateway :8080  --(UCP_URI)-->  aionn-ucp :8081  (this service)
                                              |
                     HTTP /internal/ucp/**   |   gRPC :9092 (ucp-commerce-contracts)
                                              v
                                  aionn-ordering-service :8084
                                              |
              catalog · inventory · promotion · payment · shipping · identity · notification
```

In local Docker Compose the gateway is on `8080` and UCP is also published directly on
host port `8091` (`8091:8081`). In Kubernetes the public path is ALB → Traefik Ingress →
gateway → `aionn-ucp` Service (`UCP_URI=http://aionn-ucp:8081`). The gateway routes
`/.well-known/ucp`, `/ucp/v1/**`, `/ucp/mcp`, `/ucp/schemas/**`, `/ucp/catalog/**`,
`/ucp/oauth2/**` and the OAuth discovery documents
`/.well-known/oauth-authorization-server`, `/.well-known/openid-configuration` and
`/.well-known/oauth-protected-resource` (including `/.well-known/oauth-protected-resource/**`)
to UCP.

The local Compose and Kubernetes defaults are `COMMERCE_TRANSPORT=grpc` with
`COMMERCE_GRPC_TARGET=aionn-ordering-service:9092`; ordering-service runs with
`UCP_GRPC_ENABLED=true` and `UCP_GRPC_PORT=9092`. HTTP transport remains supported
(`COMMERCE_TRANSPORT=http`, `COMMERCE_BASE_URL=http://aionn-ordering-service:8084`).

Order lifecycle events are forwarded by `aionn-ordering-service` (`UcpOrderEventForwarder`,
configured by `UCP_EVENT_URL`) to:

```text
POST http://aionn-ucp:8081/internal/ucp/events
X-Internal-Token: <INTERNAL_UCP_TOKEN>
```

## Documentation

- [UCP architecture](docs/ucp-architecture.md): protocol position,
  service layout, and deployment boundary.
- [UCP protocol flow](docs/ucp-protocol-flow.md): discovery,
  cart, checkout, order and webhook flows.
- [UCP capability matrix](docs/ucp-capability-matrix.md): advertised
  core capabilities and optional extensions.

The contract-bundle and reference-fixture verification scripts referenced by the
capability matrix currently live in the legacy `aionn-modulith-backend` repository under
`scripts/ucp/`.

## Local development

The build resolves the typed commerce contract
`com.aionn.ucp:ucp-commerce-contracts:0.1.0` from GitHub Packages
(`aionn-platform-contracts`). Provide credentials with package read access, for
example `GITHUB_ACTOR` and `GITHUB_TOKEN` in the environment (or Gradle properties
`gpr.user`/`gpr.key`), or publish the artifact locally with
`./gradlew :ucp-commerce-contracts:publishToMavenLocal` in a checkout of
`aionn-platform-contracts`.

```bash
export GITHUB_ACTOR=your-github-user
export GITHUB_TOKEN=your-token-with-read-packages
```

The supported local stack is the workspace Docker Compose in `aionn-microservices`
(`infra/scripts/start-local.ps1`). UCP runs as container `aionn-ucp` with these effective
settings (also configured in `infra/docker/docker-compose.apps.yml`):

```bash
UCP_POSTGRES_HOST=postgres-ucp
UCP_POSTGRES_PORT=5432
UCP_POSTGRES_DB=aionn_ucp
UCP_POSTGRES_USER=aionn_ucp_app
UCP_POSTGRES_PASSWORD=change-me
REDIS_HOST=redis
REDIS_PORT=6379
REDIS_PASSWORD=change-me
UCP_REDIS_DATABASE=1
COMMERCE_BASE_URL=http://aionn-ordering-service:8084
COMMERCE_TRANSPORT=grpc
COMMERCE_GRPC_TARGET=aionn-ordering-service:9092
COMMERCE_GRPC_DEADLINE_MS=10000
COMMERCE_INTERNAL_TOKEN=dev-internal-token
UCP_INTERNAL_TOKEN=dev-internal-token
UCP_REQUIRE_HTTPS=false
UCP_REST_ENDPOINT=http://localhost:8080/ucp/v1
UCP_SERVING_STOREFRONT_BASE_URL=http://localhost:3000
UCP_BUYER_JWT_SECRET=local-jwt-secret-change-me-32bytes!
UCP_BUYER_JWT_ISSUER=aionn-identity
UCP_OAUTH_CLIENTS=[{"client_id":"demo-ai-assistant","client_name":"Demo AI Assistant","platform_id":"devplat","redirect_uris":["http://127.0.0.1/callback"]}]
```

`UCP_BUYER_JWT_SECRET` / `UCP_BUYER_JWT_ISSUER` must match the identity service / gateway
signing values so storefront buyer JWTs are verified locally (when the secret is empty the
adapter falls back to ordering-service `/internal/ucp/auth/me`). Optional OAuth tuning:
`UCP_OAUTH_ISSUER` (defaults to the origin of `UCP_REST_ENDPOINT`),
`UCP_OAUTH_CONSENT_URL` (defaults to `<UCP_SERVING_STOREFRONT_BASE_URL>/oauth/consent`),
`UCP_OAUTH_ACCESS_TOKEN_TTL=PT1H`, `UCP_OAUTH_REFRESH_TOKEN_TTL=P30D`,
`UCP_OAUTH_CODE_TTL=PT5M`. `UCP_OAUTH_CLIENTS` is a JSON array of pre-registered clients;
Dynamic Client Registration (`POST /ucp/oauth2/register`) creates additional clients in
`ucp_oauth_clients`.

Local public URLs: `http://localhost:8080/ucp/v1` through the gateway, or
`http://localhost:8091/ucp/v1` directly through the host port mapping (`UCP_PORT`,
default `8091`). Optional local overrides live in `aionn-microservices/envs/ucp.env`.

### OAuth / identity-linking checks

`tools/oauth-demo/` contains stdlib-only scripts for the local stack (gateway on `:8080`):

- `python -I tools/oauth-demo/smoke_check.py [base-url]`: discovery metadata, authorization
  redirect, consent info, token errors and 401/403 challenge checks.
- `python -I tools/oauth-demo/dcr_check.py [--base-url ...] [--email ...] [--password ...]`:
  Dynamic Client Registration plus the full link flow with the demo buyer
  (`buyer_001@example.test` / `P@sswd123.`).
- `python -I tools/oauth-demo/e2e_check.py`: the same flow for the pre-registered
  `demo-ai-assistant` client.
- `python -I tools/oauth-demo/demo_platform.py --register`: interactive demo platform that
  registers a public client itself, opens the browser consent page and calls MCP tools.

### UCP conformance suite

`conformance/` holds the target and fixture files for the official UCP conformance suite
(cloned next to this repository as `../ucp-conformance`, with its own virtualenv). With the
local stack running and the adapter in Docker (`http://localhost:8080`):

```powershell
.\conformance\run.ps1 -Out $env:TEMP\opencode\conf_run.txt   # add -Filter <name> to narrow
python -I .\conformance\summarize.py $env:TEMP\opencode\conf_run.txt
```

The suite serves the platform profile and the webhook receiver on this machine, so `run.ps1`
passes `--agent_profile_url` and `--webhook_base_url` pointing at `host.docker.internal`.
The adapter therefore needs these local-only settings in `aionn-microservices/envs/ucp.env`
(all default off in production):

| Setting | Why the suite needs it |
| --- | --- |
| `UCP_GUEST_ACCESS_ENABLED=true` | The suite sends no credentials; guests own their carts, checkouts and orders. Discovery stops listing gating scopes in `config.scopes`. |
| `UCP_MOCK_PAYMENT_HANDLER_ENABLED=true` | Advertises `dev.mock.payment_handler` (`success_token` places the order as COD, any other token is declined with `payment_declined`). |
| `UCP_ALLOW_PRIVATE_CALLBACK_HOSTS=true` | Lets the adapter fetch the platform profile and deliver webhooks to `host.docker.internal`; the outbound URL guard still allows only `http(s)`. |
| `UCP_WEBHOOK_POLL_DELAY_MS=500`, `UCP_WEBHOOK_LOCK_AT_LEAST_FOR=PT0.4S` | Retries of a refused webhook arrive within the suite's wait window. |

`UCP_SIGNATURE_PRIVATE_KEY` / `UCP_SIGNATURE_PUBLIC_KEY` must be set for the webhook signature
tests: every delivery is signed (RFC 9421) and carries `Webhook-Id`, `Webhook-Timestamp`,
`Content-Digest` and `UCP-Agent`, with the order entity (as Get Order returns it) as the body.
The latest run passed 110 checks, with 60 skipped (optional triggers the store does not
declare) and 0 failures.

Running `./gradlew bootRun` on the host requires reachable dependencies: PostgreSQL
`aionn_ucp` (with role `aionn_ucp_app` in Compose or a local Postgres), Redis, and
ordering-service HTTP or gRPC. The Compose hostnames (`postgres-ucp`, `redis`,
`aionn-ordering-service`) resolve only inside the workspace Compose network. The
application defaults target a locally running ordering-service (`COMMERCE_TRANSPORT=http`,
`COMMERCE_BASE_URL=http://localhost:8084`, `COMMERCE_GRPC_TARGET=localhost:9092`); set
the explicit values above when running against the workspace Compose service names.

## Production settings

See `.env.example`. At minimum:

- `UCP_REST_ENDPOINT=https://api.<domain>/ucp/v1` (public URL through ALB → Traefik → gateway)
- `UCP_REQUIRE_HTTPS=true`
- `SERVER_FORWARD_HEADERS_STRATEGY=framework`
- `COMMERCE_TRANSPORT=grpc`, `COMMERCE_GRPC_TARGET=aionn-ordering-service:9092`,
  `COMMERCE_GRPC_DEADLINE_MS=10000`; ensure ordering-service has
  `UCP_GRPC_ENABLED=true` and `UCP_GRPC_PORT=9092`. For HTTP transport use
  `COMMERCE_TRANSPORT=http` and `COMMERCE_BASE_URL=http://aionn-ordering-service:8084`.
- `COMMERCE_INTERNAL_TOKEN` must match the ordering-service `INTERNAL_UCP_TOKEN` (in
  Kubernetes both are populated from the same generated token).
- `UCP_INTERNAL_TOKEN` protects `POST /internal/ucp/events` and must equal the
  ordering-service `INTERNAL_UCP_TOKEN`; ordering-service sends it as `X-Internal-Token`
  to `UCP_EVENT_URL=http://aionn-ucp:8081/internal/ucp/events`.
- `UCP_POSTGRES_*` points at the UCP logical database `aionn_ucp` (role `aionn_ucp_app`;
  Kubernetes secret `aionn-db-ucp` on the shared RDS instance), with Redis database index
  `UCP_REDIS_DATABASE=1`.
- `UCP_METRICS_TOKEN` protects `GET /actuator/prometheus` through the
  `X-Metrics-Token` request header
- `UCP_WEBHOOK_SECRET` and Ed25519 signing keys for platform consumers (webhooks carry
  `Webhook-Id`, `Webhook-Timestamp`, `Content-Digest`, `UCP-Agent` and an RFC 9421 signature
  over them; the `UCP-Agent` header points at the business profile `/.well-known/ucp`)
- The payment handler documents are hosted on the storefront domain
  (`https://<storefront-domain>/ucp/schemas/{cod,vnpay,stripe-tokenizer}.{md,json}`), and
  handler names follow `vn.id.tuantranpro.<handler>`
- `UCP_PLATFORM_API_KEYS` for platform/agent access
- `UCP_BUYER_JWT_SECRET` / `UCP_BUYER_JWT_ISSUER` to verify storefront buyer JWTs locally
  (same HMAC secret and issuer as the identity service and gateway)
- `UCP_OAUTH_CLIENTS` (JSON array of pre-registered OAuth clients) and optional
  `UCP_OAUTH_ISSUER` / `UCP_OAUTH_CONSENT_URL` / `UCP_OAUTH_*_TTL`; dynamically registered
  clients are stored in `ucp_oauth_clients`
- `OTEL_EXPORTER_OTLP_TRACES_ENDPOINT` and `OTEL_TRACES_SAMPLER_PROBABILITY` for
  OpenTelemetry trace export

## Monitoring

- `GET /actuator/health` and `/actuator/health/readiness` are public probes for Kubernetes
  startup/readiness/liveness checks. The ALB health check targets the gateway's hostless
  readiness Ingress path (`/actuator/health/readiness`) through Traefik.
- `GET /actuator/prometheus` exposes Micrometer/Prometheus metrics and requires
  the `X-Metrics-Token` header matching `UCP_METRICS_TOKEN`.
- Exported protocol metrics include `ucp_requests_total`,
  `ucp_requests_duration_seconds` (exported as `_count`, `_sum` and `_max`
  series) and `ucp_webhooks_total`, alongside standard JVM/HTTP metrics.
- OpenTelemetry traces are exported over OTLP (`OTEL_EXPORTER_OTLP_TRACES_ENDPOINT`);
  gRPC commerce calls propagate trace context through `GrpcTracingClientInterceptor`.
- In Kubernetes, Prometheus/Grafana/Loki/Jaeger run inside the k3s cluster; Promtail ships
  pod logs to Loki and Prometheus scrapes UCP using `X-Metrics-Token`.

## Database

- Own logical database `aionn_ucp` with dedicated role `aionn_ucp_app` (local: separate
  `postgres-ucp` container; cloud staging: one database on the shared RDS PostgreSQL
  instance, isolated from the commerce databases).
- Flyway migrations: `src/main/resources/db/V1.0__init_ucp_schema.sql`,
  `V901.0__checkout_voucher_codes.sql`, `V902.0__ucp_oauth.sql` and
  `V903.0__ucp_oauth_clients.sql`.
- Tables: `ucp_checkout_sessions`, `ucp_identity_links`, `ucp_webhook_deliveries`,
  `ucp_oauth_authorization_codes`, `ucp_oauth_tokens`, `ucp_oauth_clients`, `shedlock`.
- OAuth authorization codes, access/refresh tokens and client secrets are stored only as
  SHA-256 hashes; tokens are bound to an identity link and revoked together with it.
- Do not point this service at the commerce database.

## Docker

```bash
docker build \
  --build-arg GITHUB_ACTOR="${GITHUB_ACTOR}" \
  --secret id=github_token,src="${GITHUB_TOKEN_FILE}" \
  -t aionn-ucp .
```

`GITHUB_TOKEN_FILE` is the path to a file containing a token with `read:packages` for the
shared modules and commerce contracts published on GitHub Packages.
