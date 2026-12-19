# Aionn UCP Adapter

Standalone Universal Commerce Protocol adapter for the Aionn commerce platform.

The adapter owns UCP protocol models, discovery, schema validation, checkout sessions,
identity links and webhook delivery. It advertises the Stripe tokenized-card
(`vn.id.tuantranpro.api.stripe_tokenizer`), VNPay hosted-page (`vn.id.tuantranpro.api.vnpay`)
and Cash on Delivery (`vn.id.tuantranpro.api.cod`) payment handlers plus the Discount
and Payment Authentication extensions, and talks to the commerce backend only through the
internal `/internal/ucp/**` API (including token and redirect payment initiation) without
accessing the commerce database.

In addition to the REST binding (`/ucp/v1/**`), the adapter exposes a Streamable HTTP
MCP binding at `POST /ucp/mcp` (advertised in `/.well-known/ucp` with
`"transport": "mcp"`). MCP clients authenticate with the same `X-UCP-Api-Key` header
and get UCP shopping tools (`search_catalog`, `lookup_catalog`, `get_product`,
`create_cart`/`get_cart`/`update_cart`/`cancel_cart`, `create_checkout`/`get_checkout`/
`update_checkout`/`complete_checkout`/`cancel_checkout`, `get_order`); per-tool scope
checks mirror the REST endpoints.

## Architecture

```text
Internet / AI agent
        |
  ucp.example.com
        |
  aionn-ucp  (this service)
        |
  COMMERCE_BASE_URL (/internal/ucp/**)
        |
  aionn-modulith-backend
```

Order lifecycle events are forwarded by the backend to:

```text
POST /internal/ucp/events
```

## Documentation

- [UCP architecture](docs/architecture/ucp-architecture.md): protocol position,
  service layout, and deployment boundary.
- [UCP protocol flow](docs/architecture/ucp-protocol-flow.md): discovery,
  cart, checkout, order and webhook flows.
- [UCP capability matrix](docs/architecture/ucp-capability-matrix.md): advertised
  core capabilities and optional extensions.

Paths under `aionn-modulith-backend/...` in these documents refer to the separate
commerce backend repository.

## Local development

The build resolves the typed commerce contract
`com.aionn.ucp:ucp-commerce-contracts:0.1.0` from GitHub Packages
(`aionn-platform-contracts`). Provide credentials with package read access, for
example `GITHUB_ACTOR` and `GITHUB_TOKEN` in the environment, or publish the
artifact locally with `./gradlew :ucp-commerce-contracts:publishToMavenLocal` in a
checkout of `aionn-platform-contracts`.

```bash
export GITHUB_ACTOR=<github-user>
export GITHUB_TOKEN=<token-with-read-packages>
./gradlew bootRun
```

Required local environment (defaults to HTTP transport; set
`COMMERCE_TRANSPORT=grpc` and `COMMERCE_GRPC_TARGET=localhost:9091` to call the
backend gRPC boundary):

```bash
UCP_POSTGRES_HOST=localhost
UCP_POSTGRES_PORT=5434
UCP_POSTGRES_DB=aionn_ucp
UCP_POSTGRES_USER=postgres
UCP_POSTGRES_PASSWORD=postgres
REDIS_HOST=localhost
REDIS_PORT=6381
REDIS_PASSWORD=...
COMMERCE_BASE_URL=http://localhost:8080
COMMERCE_INTERNAL_TOKEN=dev-internal-token
UCP_INTERNAL_TOKEN=dev-internal-token
UCP_REQUIRE_HTTPS=false
UCP_REST_ENDPOINT=http://localhost:8081/ucp/v1
```

## Production settings

See `.env.example`. At minimum:

- `UCP_REST_ENDPOINT=https://ucp.<domain>/ucp/v1`
- `UCP_REQUIRE_HTTPS=true`
- `SERVER_FORWARD_HEADERS_STRATEGY=framework`
- `COMMERCE_INTERNAL_TOKEN` must match the backend `INTERNAL_UCP_TOKEN`
- `UCP_INTERNAL_TOKEN` protects the event endpoint and must also match the backend
  `INTERNAL_UCP_TOKEN`
- `UCP_METRICS_TOKEN` protects `GET /actuator/prometheus` through the
  `X-Metrics-Token` request header
- `UCP_WEBHOOK_SECRET` and Ed25519 signing keys for platform consumers
- `UCP_PLATFORM_API_KEYS` for platform/agent access

## Monitoring

- `GET /actuator/health` and `/actuator/health/readiness` are public probes.
- `GET /actuator/prometheus` exposes Micrometer/Prometheus metrics and requires
  the `X-Metrics-Token` header matching `UCP_METRICS_TOKEN`.
- Exported protocol metrics include `ucp_requests_total`,
  `ucp_requests_duration_seconds` (exported as `_count`, `_sum` and `_max`
  series) and `ucp_webhooks_total`, alongside standard JVM/HTTP metrics.

## Database

- Own database or schema (`aionn_ucp`).
- Flyway migration: `src/main/resources/db/V1.0__init_ucp_schema.sql`.
- Tables: `ucp_checkout_sessions`, `ucp_identity_links`,
  `ucp_webhook_deliveries`, `shedlock`.
- Do not point this service at the commerce database.

## Docker

```bash
docker build \
  --build-arg GITHUB_ACTOR=<actor> \
  --secret id=github_token,src=<token-file> \
  -t aionn-ucp .
```

The token needs `read:packages` for the shared modules published on GitHub Packages.
