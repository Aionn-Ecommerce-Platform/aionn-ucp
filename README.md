# Aionn UCP Adapter

Standalone Universal Commerce Protocol adapter for the Aionn commerce platform.

The adapter owns UCP protocol models, discovery, schema validation, checkout sessions,
identity links and webhook delivery. It advertises the Stripe tokenized-card
(`vn.id.tuantranpro.api.stripe_tokenizer`), VNPay hosted-page (`vn.id.tuantranpro.api.vnpay`)
and Cash on Delivery (`vn.id.tuantranpro.api.cod`) payment handlers plus the Discount
and Payment Authentication extensions. It talks to the Aionn commerce backend only through
`aionn-ordering-service`: HTTP `/internal/ucp/**` or the typed gRPC contract
`ucp-commerce-contracts` (`COMMERCE_TRANSPORT=grpc`), without accessing any commerce
database. Ordering-service is the single integration boundary and delegates to catalog,
inventory, promotion, payment, shipping, identity and notification services through shared
contract ports.

In addition to the REST binding (`/ucp/v1/**`), the adapter exposes a Streamable HTTP
MCP binding at `POST /ucp/mcp` (advertised in `/.well-known/ucp` with
`"transport": "mcp"`). MCP clients authenticate with the same `X-UCP-Api-Key` header
and get UCP shopping tools (`search_catalog`, `lookup_catalog`, `get_product`,
`create_cart`/`get_cart`/`update_cart`/`cancel_cart`, `create_checkout`/`get_checkout`/
`update_checkout`/`complete_checkout`/`cancel_checkout`, `get_order`) plus account
helpers (`list_payment_methods`, `list_my_vouchers`); per-tool scope checks mirror
the REST endpoints.

## Architecture

```text
Internet / AI agent
        |
  ALB + ACM (api.tuantranpro.id.vn)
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
`/.well-known/ucp`, `/ucp/v1/**`, `/ucp/mcp`, `/ucp/schemas/**`, and `/ucp/catalog/**`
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
```

Local public URLs: `http://localhost:8080/ucp/v1` through the gateway, or
`http://localhost:8091/ucp/v1` directly through the host port mapping (`UCP_PORT`,
default `8091`). Optional local overrides live in `aionn-microservices/envs/ucp.env`.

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
- `UCP_WEBHOOK_SECRET` and Ed25519 signing keys for platform consumers
- `UCP_PLATFORM_API_KEYS` for platform/agent access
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
- Flyway migration: `src/main/resources/db/V1.0__init_ucp_schema.sql`.
- Tables: `ucp_checkout_sessions`, `ucp_identity_links`,
  `ucp_webhook_deliveries`, `shedlock`.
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
