# ADR-002: Transactional Outbox, Kafka Saga, and Dead-Letter Recovery

## Context
Publishing to Kafka directly inside a `@Transactional` service creates the dual-write problem: a crash or broker outage between DB commit and Kafka publish leaves the order stuck with no downstream event, or publishes an event for a rolled-back transaction.

## Decision
1. **Transactional Outbox (`outbox_events`)**: Order creation, payment authorization, stock reservation, and compensation write their domain state and outbox event in the same PostgreSQL ACID transaction.
2. **Concurrent-safe relay**: `OutboxRelay` polls due rows with `SELECT ... FOR UPDATE SKIP LOCKED`, publishes synchronously with `acks=all` and `enable.idempotence=true`, retries with exponential backoff during broker outages, and transitions exhausted rows to `DEAD_LETTER` (replayable via `/api/admin/outbox/{id}/replay`).
3. **Idempotent consumers (`processed_events`)**: Every Kafka listener inserts `(event_id, consumer_group)` with `ON CONFLICT DO NOTHING` inside its business transaction, turning at-least-once Kafka delivery into effectively-once state transitions.
4. **Dead-Letter Topics (`.DLT`) & Stuck-Saga Sweep**: `KafkaTopicsConfig` configures `DefaultErrorHandler` with `DeadLetterPublishingRecoverer` (3 retries then `<topic>.DLT`, immediate DLT for malformed JSON / missing headers). `SagaRecoveryJob` periodically sweeps `COMPENSATING` orders past their SLA and executes idempotent ledger refunds.

## Consequences
- `POST /api/orders` remains available (`201 Created`) even during complete Kafka outages; buffered events flush automatically once the broker returns.
- Distributed traces remain connected across async boundaries via W3C `traceparent` stored in `outbox_events` and propagated through Kafka headers.
