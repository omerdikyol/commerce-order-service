<h1 align="center">Commerce Order Service</h1>

<p align="center">
  <img alt="Java: 21" src="https://img.shields.io/badge/Java-21-orange">
  <img alt="Spring Boot: 3.4" src="https://img.shields.io/badge/Spring%20Boot-3.4-6DB33F">
  <img alt="PostgreSQL: 16" src="https://img.shields.io/badge/PostgreSQL-16-336791">
  <img alt="Kafka / Redpanda" src="https://img.shields.io/badge/Kafka-Redpanda-E44332">
  <img alt="OpenTelemetry" src="https://img.shields.io/badge/OpenTelemetry-OTLP-425CC7">
  <img alt="Terraform" src="https://img.shields.io/badge/IaC-Terraform-7B42BC">
  <img alt="license: MIT" src="https://img.shields.io/badge/license-MIT-green">
</p>

A Java 21 / Spring Boot 3.4 order and payments backbone built around a **double-entry, append-only PostgreSQL ledger**, a **transactional outbox** relayed to **Kafka (Redpanda)**, an **idempotent Order -> Payment -> Stock saga with compensating refunds**, **OpenTelemetry distributed tracing**, **Testcontainers failure-injection tests**, and **AWS Terraform** infrastructure.

---

## Architecture

```
POST /api/orders (Idempotency-Key)
  │
  ▼  [Single PostgreSQL TX]
  ├─ Insert Order (PENDING) + OrderItems (batched product lookup)
  └─ Insert OutboxEvent (OrderCreatedEvent + W3C traceparent)
        │
        ▼  OutboxRelay (SELECT ... FOR UPDATE SKIP LOCKED)
  [Kafka: commerce.order.events]
        │
        ▼  PaymentSagaHandler (processed_events dedup)
  ├─ Double-Entry Ledger: DEBIT USER_WALLET:<id> / CREDIT MERCHANT_ESCROW
  ├─ Success -> Order PAID + Outbox(PaymentSucceededEvent)
  └─ InsufficientFunds -> Order CANCELLED + Outbox(PaymentFailedEvent)
        │
        ▼  [Kafka: commerce.payment.events]
  InventorySagaHandler (processed_events dedup + FOR UPDATE ordered by product_id)
  ├─ Stock OK -> Deduct stock, Ledger settle (ESCROW -> REVENUE), Order CONFIRMED
  └─ Stock Low -> Order COMPENSATING + Outbox(StockReservationFailedEvent)
        │
        ▼  [Kafka: commerce.inventory.events]
  PaymentCompensationHandler (processed_events dedup)
  └─ Double-Entry Refund: DEBIT MERCHANT_ESCROW / CREDIT USER_WALLET:<id>, Order CANCELLED
```

### Key Guarantees

- **Double-entry, append-only ledger (`V3__add_double_entry_ledger.sql`, `V5__add_versioning_and_payments_aggregate.sql`)**
  - Every monetary movement posts balanced `DEBIT`/`CREDIT` entries (`SUM(DEBIT) == SUM(CREDIT)`), keyed by `idempotency_key`.
  - Non-negative balance enforcement via deterministic-order pessimistic locking (`SELECT ... FOR UPDATE ORDER BY id ASC`), `@Version` optimistic locking, and a PostgreSQL `CHECK (allow_negative OR balance >= 0)` constraint.
  - PostgreSQL `BEFORE UPDATE OR DELETE` triggers (`prevent_ledger_mutation()`) make `ledger_transactions` and `ledger_entries` strictly append-only at the database layer.
  - Explicit `Payment` aggregate (`AUTHORIZED -> CAPTURED -> PARTIALLY_REFUNDED -> REFUNDED` / `VOIDED` / `FAILED`) supporting idempotent partial and full refunds (`POST /api/orders/{id}/refund`).
  - Scheduled and on-demand reconciliation (`GET /api/admin/ledger/reconcile`) and full trial balance (`GET /api/admin/ledger/trial-balance`), exporting `ledger.reconciliation.discrepancies` to Prometheus.
- **Transactional outbox, idempotent consumers, DLT & stuck-saga recovery (`V4__add_outbox_saga_and_idempotency.sql`)**
  - Domain state changes and outbox rows commit in the same ACID transaction.
  - `OutboxRelay` polls with `FOR UPDATE SKIP LOCKED`, publishes with exponential backoff on broker outages, and moves exhausted events to `DEAD_LETTER` (inspectable and replayable via `/api/admin/outbox/*`).
  - Every Kafka consumer records `(event_id, consumer_group)` in `processed_events` (`ON CONFLICT DO NOTHING`) inside its business transaction, making duplicate Kafka deliveries no-ops.
  - Poisoned Kafka records route automatically to `<topic>.DLT` via `DeadLetterPublishingRecoverer`; `SagaRecoveryJob` sweeps stuck `COMPENSATING` orders past SLA and executes idempotent ledger refunds.
- **OpenTelemetry distributed tracing**
  - W3C `traceparent` is captured into `outbox_events` at write time, propagated into Kafka record headers by `OutboxRelay`, and extracted by each saga consumer.
  - A single `POST /api/orders` produces one connected 10-span trace in Jaeger across HTTP, Security, Outbox publish, Payment authorization, Inventory reservation, and Stock event publish (e.g. trace `992dc70dcc8de824d32d342a68dddeeb`: `http post /api/orders` -> `outbox.publish OrderCreatedEvent` -> `saga.payment.authorize` -> `outbox.publish PaymentSucceededEvent` -> `saga.inventory.reserve` -> `outbox.publish StockReservedEvent`).

---

## Local Setup

### 1) Run the Full Product Stack (Control Plane UI + API + Postgres + Redpanda + Jaeger + Grafana)

```bash
docker compose up --build -d
```

- **Merchant & Payments Control Plane UI**: `http://localhost:3001` (click **Launch Sandbox Demo** for 1-click admin login with seeded catalog & `$2,500` wallet)
- API & Swagger UI: `http://localhost:8080/swagger-ui/index.html`
- PostgreSQL: `localhost:5432` (`commerce_order_db`)
- Redpanda (Kafka): `localhost:19092` (Console UI: `http://localhost:8085`)
- Jaeger UI: `http://localhost:16686` (OTLP HTTP: `http://localhost:4318/v1/traces`)
- Prometheus: `http://localhost:9090` (with alert rules in `observability/alerts.yml`)
- Grafana: `http://localhost:3000` (auto-provisioned **Commerce Payments Backbone** dashboard)

### 2) Run the application

```bash
mvn spring-boot:run
```

- Swagger UI: `http://localhost:8080/swagger-ui/index.html`
- Actuator / Prometheus: `http://localhost:8080/actuator/health`, `http://localhost:8080/actuator/prometheus`

### 3) API Quickstart

- Auth: `POST /api/auth/register`, `POST /api/auth/login`, `POST /api/auth/refresh`, `POST /api/auth/logout`
- Products: `GET /api/products`, `POST /api/products` (admin), `PUT /api/products/{id}` (admin)
- Wallet & Ledger: `GET /api/wallet?currency=USD`, `POST /api/wallet/topup` (`Idempotency-Key`), `GET /api/wallet/fx-rates`, `POST /api/wallet/exchange` (4-leg multi-currency FX), `GET /api/admin/ledger/reconcile` (admin), `GET /api/admin/ledger/trial-balance` (admin)
- Orders & Payments: `POST /api/orders` (`Idempotency-Key` with SHA-256 payload conflict check), `GET /api/orders`, `GET /api/orders/paged?status=CONFIRMED&page=0&size=20`, `GET /api/orders/{id}`, `GET /api/orders/{id}/payment`, `POST /api/orders/{id}/refund` (`Idempotency-Key`)
- Signed Webhooks: `POST /api/webhooks`, `GET /api/webhooks`, `GET /api/webhooks/{id}/deliveries`, `DELETE /api/webhooks/{id}` (HMAC-SHA256 `X-Commerce-Signature` header)
- Outbox & Audit Operations (admin): `GET /api/admin/outbox/stats`, `GET /api/admin/outbox/dead-letter`, `POST /api/admin/outbox/{id}/replay`, `GET /api/admin/audit-logs`

### Architecture Decision Records

- [ADR-001: Double-Entry, Append-Only PostgreSQL Ledger](docs/adr/ADR-001-double-entry-append-only-ledger.md)
- [ADR-002: Transactional Outbox, Kafka Saga, and Dead-Letter Recovery](docs/adr/ADR-002-transactional-outbox-and-kafka-saga.md)
- [ADR-003: Preventing Hibernate L1 Cache Stale Reads on `SELECT ... FOR UPDATE`](docs/adr/ADR-003-hibernate-l1-cache-locking-pitfall.md)
- [ADR-004: Stripe-Style Idempotency Verification and Signed Outbound Webhooks](docs/adr/ADR-004-idempotency-and-signed-webhooks.md)
- [ADR-005: Four-Leg Multi-Currency FX Accounting, Token-Bucket Rate Limiting, and Immutable Audit Logs](docs/adr/ADR-005-multi-currency-fx-and-rate-limiting.md)

---

## Testing & Failure Injection

Run the full suite (unit tests + H2 security tests + real PostgreSQL 16 & Redpanda Testcontainers integration tests):

```bash
mvn -B clean verify
```

Test coverage includes:
- `LedgerIntegrationTest`: idempotent double-entry top-ups, unbalanced transaction rejection, PostgreSQL append-only trigger enforcement (`UPDATE`/`DELETE` blocked), 10-thread concurrent wallet debit contention (zero overdrafts), and reconciliation.
- `OrderSagaIntegrationTest`: happy-path `PENDING -> PAID -> CONFIRMED` with revenue settlement, insufficient-funds cancellation, insufficient-stock compensating refund (`PAID -> COMPENSATING -> CANCELLED`), and 6-way concurrent race for 2 remaining items (zero oversells, losers refunded, ledger balanced).
- `FailureInjectionIntegrationTest`:
  1. **Duplicate Kafka delivery**: replays identical `OrderCreatedEvent` and `PaymentSucceededEvent` records 3x directly to Kafka; verifies `processed_events` deduplicates them with zero double-charge or double-deduction.
  2. **Crash mid-saga**: injects a `RuntimeException` in `InventorySagaHandler` on the first delivery after payment authorization; verifies transactional rollback + Kafka redelivery completes cleanly with a single charge and deduction.
  3. **Live Kafka broker outage**: pauses the Redpanda Docker container via Docker API while placing an order; verifies the HTTP request still succeeds (`201 Created`), the outbox buffers the event (`PENDING`, `retry_count >= 1`), and unpausing Redpanda flushes the outbox to `CONFIRMED` with zero lost events.

---

## Load Test & Bottleneck Optimization

Measured locally against the Docker Compose stack (PostgreSQL 16 + Redpanda + Jaeger + Spring Boot 3.4.3 on Java 21) using `loadtest/load_test.py`:

```bash
python3 loadtest/load_test.py --requests 500 --concurrency 40 --items-per-order 8 --product-ids 1,2,3,4,5,6,7,8
```

### Bottleneck Identified

In the baseline implementation, `OrderService.createOrder` loaded each order item's `Product` via `productRepository.findById(...)` inside a loop (8 sequential `SELECT` round-trips per 8-item order), while HTTP threads, the outbox relay, and 3 Kafka consumer groups all competed for HikariCP's default 10-connection pool.

### Fix Applied

1. Replaced the per-item `findById` loop with a single batched `productRepository.findAllById(uniqueProductIds)` lookup.
2. Right-sized HikariCP (`maximum-pool-size: 30`) and enabled Hibernate JDBC insert batching (`hibernate.jdbc.batch_size: 20`, `hibernate.order_inserts: true`).

### Measured Results (500 requests, 40 concurrent workers, 8 items/order)

| Metric | Before | After | Delta |
|---|---:|---:|---:|
| Throughput | 380.84 req/s | 464.39 req/s | **+21.9%** |
| Mean latency | 100.33 ms | 84.17 ms | **-16.1%** |
| **p50 latency** | **87.97 ms** | **78.09 ms** | **-11.2%** |
| p90 latency | 159.46 ms | 130.79 ms | **-18.0%** |
| p95 latency | 181.74 ms | 148.11 ms | **-18.5%** |
| **p99 latency** | **230.41 ms** | **182.35 ms** | **-20.9%** |
| Error rate | 0 / 500 | 0 / 500 | 0% |
| Post-run global net ledger balance | `0.00` | `0.00` | Balanced |

---

## Incident Write-Up: Induced Broker Outage & Concurrent Lock Stale-Read Bug

### Incident 1: Kafka Broker Outage + Duplicate Delivery Drill (Induced Failure)

- **Trigger**: Redpanda container paused via Docker API (`pauseContainerCmd`) while orders were being placed, followed by unpausing and replaying the same `OrderCreatedEvent` and `PaymentSucceededEvent` records 3x directly onto Kafka.
- **Observed behavior**:
  - `POST /api/orders` continued returning `201 Created` because the order and `OrderCreatedEvent` committed atomically to PostgreSQL.
  - `OutboxRelay` logged `TimeoutException` publish failures, incremented `outbox.events.failed`, kept the row `PENDING` with exponential backoff (`retry_count >= 1`), and preserved the original W3C `traceparent`.
  - After unpausing Redpanda, the next relay tick published the buffered event; `PaymentSagaHandler` -> `InventorySagaHandler` drove the order to `CONFIRMED` under a single connected trace ID.
  - The 3x replayed Kafka records hit `processed_events` (`ON CONFLICT DO NOTHING`) and exited immediately; wallet balance, stock quantity, and `LedgerReconciliationService.reconcile()` remained exact (`globalNetBalance = 0.00`).

### Incident 2: Hibernate L1 Cache Bypassing `SELECT ... FOR UPDATE` Under Contention (Caught by Integration Tests)

- **Detection**: During `OrderSagaIntegrationTest.concurrentOrdersForLastItems_neverOversellAndCompensateLosers` (6 concurrent orders racing for 2 items), 3 orders reached `CONFIRMED` instead of 2 and `reconcile().balanced()` reported account balance drift.
- **Root cause**: Both `InventorySagaHandler` (`orderRepository.findWithDetailsById` with `@EntityGraph(attributePaths = {"orderItems", "orderItems.product"})`) and `LedgerService` (`accountRepository.findByCode`) loaded `Product` and `LedgerAccount` entities into Hibernate's persistence context *before* executing `SELECT ... FOR UPDATE`. When Hibernate executes a locking query for an entity already present in the L1 cache, it acquires the PostgreSQL row lock but returns the **stale pre-lock entity instance** from the L1 cache, silently causing lost updates on both `stock_quantity` and `ledger_accounts.balance`.
- **Resolution**:
  1. Added `OrderRepository.findWithItemsById` (`@EntityGraph(attributePaths = {"orderItems"})` without `orderItems.product`) so `productRepository.findAllByIdInForUpdate` is always the first load of each `Product`.
  2. Added `LedgerAccountRepository.findIdByCode` (scalar ID projection) for all monetary paths so `accountRepository.findAllByIdInForUpdate` is always the first load of each `LedgerAccount`.
  3. Split balance validation and mutation in `LedgerService.postTransaction` into two passes and marked `InsufficientFundsException` as `noRollbackFor` on `authorizeOrderPayment` so failed payments commit `OrderStatus.CANCELLED` cleanly without dirtying the persistence context.
- **Verification**: Re-ran the 6-way flash-sale race and 10-way concurrent wallet debit tests; exactly 2 orders confirmed, 4 compensated and refunded, final stock = `0`, and `reconcile().balanced() == true`.

---

## Infrastructure (`infra/`)

AWS Terraform configuration in [`infra/`](infra/README.md) provisions:
- VPC with 2 public and 2 private subnets + least-privilege security groups (`ALB -> ECS 8080 -> RDS 5432`)
- Private, encrypted RDS PostgreSQL 16 (`db.t4g.micro`, AWS Free Tier eligible)
- ECR repository, ECS Fargate cluster + service, Application Load Balancer (`/actuator/health`), Secrets Manager (`DB_PASSWORD`, `JWT_SECRET`), and CloudWatch Logs
- Validated with `terraform fmt -check` and `terraform validate`
