# ADR-001: Double-Entry, Append-Only PostgreSQL Ledger

## Context
A naive wallet implementation stores a mutable `balance` column updated with `UPDATE users SET balance = balance - ?`. That design makes partial failures, double-charges, and accounting drift impossible to audit or reconcile after the fact.

## Decision
Model all monetary movements as a strict **double-entry, append-only ledger** in PostgreSQL (`V3__add_double_entry_ledger.sql` and `V5__add_versioning_and_payments_aggregate.sql`):

1. **Zero-sum double-entry**: Every `ledger_transaction` requires at least two `ledger_entries` where `SUM(DEBIT) == SUM(CREDIT)`. Accounts use credit-normal balances (`balance = SUM(CREDIT) - SUM(DEBIT)`), so `SYSTEM_FUNDING` carries a negative balance equal and opposite to the sum of all user wallets, escrow, and merchant revenue. The global sum of all account balances is always `0.00`.
2. **Append-only enforcement at the DB layer**: PostgreSQL `BEFORE UPDATE OR DELETE` triggers (`prevent_ledger_mutation()`) forbid mutating or deleting `ledger_transactions` and `ledger_entries`. Corrections and refunds are always new compensating transactions.
3. **Concurrency & non-negative invariants**: `LedgerService.postTransaction` locks involved `ledger_accounts` in ascending `id` order (`SELECT ... FOR UPDATE ORDER BY id ASC`) to prevent deadlocks, validates all resulting balances before mutating any entity, and is backed by both a DB `CHECK (allow_negative OR balance >= 0)` constraint and `@Version` optimistic locking.
4. **Idempotency & reconciliation**: Every transaction is keyed by a unique `idempotency_key`. `LedgerReconciliationService` runs scheduled and on-demand checks verifying zero unbalanced transactions, zero materialized-balance drift, zero negative restricted accounts, and a `0.00` trial balance.

## Consequences
- Every cent in the system is traceable from `SYSTEM_FUNDING -> USER_WALLET -> MERCHANT_ESCROW -> MERCHANT_REVENUE` (and back on voids/refunds).
- Slightly higher write amplification (2+ entry rows per transfer), offset by batched JDBC inserts and indexed account lookups.
