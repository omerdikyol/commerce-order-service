# ADR-004: Stripe-Style Idempotency Verification and Signed Outbound Webhooks

## Context
Two production failure modes commonly bite payment APIs:
1. **Idempotency key misuse & concurrent retries**: Clients occasionally reuse an `Idempotency-Key` with a modified payload (which must be rejected, not silently ignored), or send two simultaneous retries that race past a read-before-write check and hit the PostgreSQL unique index.
2. **Reliable merchant notifications**: Internal Kafka events cannot be exposed directly to external callers; merchants need HTTP callbacks with cryptographic integrity, replay protection, and retry semantics.

## Decision
1. **Payload-hashed idempotency (`V6__add_idempotency_hash_and_webhooks.sql`)**:
   - `OrderService` computes a canonical SHA-256 `request_hash` over sorted `(productId:quantity)` pairs and persists it on `orders`.
   - Reusing an `Idempotency-Key` with the same hash returns the existing order; reusing it with a different hash throws `ConflictException` (`409 Conflict`).
   - Concurrent duplicate inserts caught by PostgreSQL's `uq_orders_user_idempotency` unique index are resolved via `OrderService.resolveExistingIdempotentOrder` instead of surfacing a `500`.
2. **Signed outbound webhooks (`webhook_endpoints`, `webhook_deliveries`)**:
   - `WebhookKafkaConsumer` fans out `StockReservedEvent`, `PaymentFailedEvent`, and `PaymentRefundedEvent` to active subscribed merchant endpoints (deduplicated per `(endpoint_id, event_id)`).
   - `WebhookDispatcher` polls pending deliveries with `FOR UPDATE SKIP LOCKED`, signs every request with `X-Commerce-Signature: t=<epoch>,v1=<HMAC-SHA256(t + "." + body, secret)>`, retries transient non-2xx/network errors with exponential backoff, and auto-disables endpoints after 10 consecutive terminal failures.
3. **Escrow hold expiry**:
   - `SagaRecoveryJob` sweeps both stuck `COMPENSATING` orders and stale `PAID` escrow holds past SLA, voiding the payment and refunding the user's wallet idempotently (`order-refund:<orderId>`).
