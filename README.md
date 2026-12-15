# commerce-order-service

[![CI](https://github.com/omerdikyol/commerce-order-service/actions/workflows/ci.yml/badge.svg)](https://github.com/omerdikyol/commerce-order-service/actions/workflows/ci.yml)

**When the broker stalls, when events are delivered twice, when six buyers race for two items: every account still reconciles and the ledger still sums to zero.**

A reference implementation of an order flow in Java 21 and Spring Boot 3.4: a double-entry ledger in PostgreSQL, a transactional outbox, and a payment and stock saga over Kafka (Redpanda). It is for reading and running, not a product. It has no users and no payment provider: "payment" moves money between wallet rows in its own ledger.

## Run it

```sh
mvn -B clean verify   # JDK 21 + Docker. 30 tests; 20, including the drills below, run on real Postgres and Redpanda (Testcontainers)
make demo             # Docker + python3. Places an order with Redpanda paused; make demo-down to clean up
```

From a real `make demo` run (trace and trial balance trimmed):

```text
1. pause Redpanda
2. POST /api/orders with the broker down -> order 1, PENDING
3. 8s later: order is PENDING, 1 event(s) waiting in the outbox
4. unpause Redpanda
5. order 1 is CONFIRMED after 1s

trace <new id each run>  (12 spans)
  +   0.0s  http post /api/orders
  +   0.1s  outbox.publish OrderCreatedEvent      <- broker down
  +   3.8s  outbox.publish OrderCreatedEvent      <- retry
  +   7.9s  outbox.publish OrderCreatedEvent      <- retry, goes through
  +   8.7s  saga.payment.authorize
  +   8.9s  outbox.publish PaymentSucceededEvent
  +   8.9s  saga.inventory.reserve
  +   9.1s  outbox.publish StockReservedEvent

trial balance
  MERCHANT_REVENUE             USD      149.00
  SYSTEM_FUNDING               USD    -2500.00
  USER_WALLET:1                USD     2351.00
  net                                     0.00

reconciliation: balanced=true, unbalanced transactions=0, drifted accounts=0
```

## The bug worth reading about

`SELECT ... FOR UPDATE` took the row lock and the code still oversold: six orders raced for two units and three were confirmed. An earlier query in the same transaction had already loaded the row into Hibernate's first-level cache, so the locking query waited for the lock, read the fresh row from Postgres, and then handed back the stale cached entity. The same mistake made account balances drift. The race test caught it. [ADR-003](docs/adr/ADR-003-hibernate-l1-cache-locking-pitfall.md) has the cause and the fix.

## Failure drills

Each is induced on purpose by a test, on a laptop or a CI runner. None is a production incident.

| Drill | What has to hold | Test |
|---|---|---|
| Redpanda paused while an order is placed | Order is accepted, waits in the outbox, confirms after unpause | [`kafkaBrokerOutage_...`](src/test/java/com/commerce/orderservice/integration/FailureInjectionIntegrationTest.java) |
| The same events replayed 3 times | One charge, one stock deduction | [`duplicateKafkaDelivery_...`](src/test/java/com/commerce/orderservice/integration/FailureInjectionIntegrationTest.java) |
| Exception between payment and stock reservation | Redelivery finishes the order with one charge | [`crashMidSaga_...`](src/test/java/com/commerce/orderservice/integration/FailureInjectionIntegrationTest.java) |
| Six buyers, two items, at once | Two confirmed, four refunded, stock 0 | [`concurrentOrdersForLastItems_...`](src/test/java/com/commerce/orderservice/integration/OrderSagaIntegrationTest.java) |

## Scope and limits

- Also here: refunds, FX between wallets, signed webhooks, rate limiting, an audit log, and a React UI in `web/` with a seeded sandbox. Design notes are in [`docs/adr/`](docs/adr/); the API is in Swagger at `localhost:8080/swagger-ui/index.html`.
- The outbox gives up after 10 failed publishes. A long enough broker outage leaves events in `DEAD_LETTER` until an admin replays them.
- Rate-limit buckets are in memory, per instance, and keyed on the peer address. Behind a proxy, set `TRUSTED_PROXIES` to a regex of its addresses, or all its clients share one bucket.
- The Compose file is for a laptop: default passwords, and a passwordless admin login for the sandbox. Do not expose it.
- [`infra/`](infra/) is Terraform for AWS, validated in CI and never applied. Not deployed.

## How this was built

A small order API was here from March 2026. The ledger, outbox, saga, drills and everything listed after them were added on 15 December 2026 by AI coding agents working for the repository owner. The timestamps are real, which is why that history is so dense: about two hours from the first of those commits to the last merge, with many commits made in batches. `CVS-NN` in commit messages is a key from a private task tracker and means nothing outside it.

Because of that, don't take the description on trust. `mvn -B clean verify` and `make demo` are the evidence.
