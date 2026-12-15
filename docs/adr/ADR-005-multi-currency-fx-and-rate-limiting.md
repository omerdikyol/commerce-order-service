# ADR-005: Four-Leg Multi-Currency FX Accounting, Token-Bucket Rate Limiting, and Immutable Audit Logs

## Context
International payments backbones must convert funds across currencies without breaking double-entry invariants, defend auth and order endpoints against burst abuse, and maintain a tamper-evident audit trail for financial and administrative actions.

## Decision
1. **Four-leg multi-currency FX settlement (`V7__add_multi_currency_fx_and_audit_log.sql`)**:
   - Mixing USD and EUR entries inside a single `ledger_transaction` breaks single-currency double-entry invariants.
   - Instead, `FxExchangeService.exchange` posts two balanced same-currency transactions inside one PostgreSQL `@Transactional` boundary via per-currency `FX_POSITION:<CCY>` clearing accounts:
     - Leg 1 (base currency): `DEBIT USER_WALLET:<user>:<base>` / `CREDIT FX_POSITION:<base>`
     - Leg 2 (quote currency): `DEBIT FX_POSITION:<quote>` / `CREDIT USER_WALLET:<user>:<quote>`
   - `LedgerReconciliationService` enforces `SUM(balance) == 0` **per currency** (`countUnbalancedCurrencies()`), preserving strict mathematical balance across every currency independently.
2. **Token-bucket rate limiting (`RateLimitFilter`, `RateLimiterService`)**:
   - Per-IP bucket on `/api/auth/**` and per-authenticated-user bucket on `/api/orders/**`, `/api/wallet/**`, and `/api/webhooks/**`.
   - Emits `X-RateLimit-Limit`, `X-RateLimit-Remaining`, and `Retry-After` headers with `429 Too Many Requests` and exports `ratelimit.rejected` to Prometheus.
3. **Append-only audit log (`audit_logs`)**:
   - Captures actor, action, resource, OpenTelemetry `trace_id`, `request_id`, and JSON metadata.
   - Reuses the PostgreSQL `prevent_ledger_mutation()` `BEFORE UPDATE OR DELETE` trigger so audit rows cannot be altered or deleted at the database layer.
