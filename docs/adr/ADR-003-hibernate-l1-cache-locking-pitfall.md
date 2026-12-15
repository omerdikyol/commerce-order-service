# ADR-003: Preventing Hibernate L1 Cache Stale Reads on `SELECT ... FOR UPDATE`

## Context
During concurrent flash-sale integration testing (`OrderSagaIntegrationTest.concurrentOrdersForLastItems_neverOversellAndCompensateLosers`), 6 concurrent orders raced for 2 units of stock. Despite using `PESSIMISTIC_WRITE` (`SELECT ... FOR UPDATE`), 3 orders confirmed instead of 2 and ledger reconciliation reported account balance drift.

## Root Cause
Both `InventorySagaHandler` (via `@EntityGraph(attributePaths = {"orderItems", "orderItems.product"})`) and `LedgerService` (via `accountRepository.findByCode`) loaded `Product` and `LedgerAccount` entities into Hibernate's first-level persistence context *before* executing the locking query. When Hibernate executes a `FOR UPDATE` JPQL query for an entity already managed in the L1 cache, PostgreSQL acquires the row lock and returns the latest row, **but Hibernate discards the fresh columns and returns the stale L1-cached entity instance**.

## Decision
1. **Never pre-load locked aggregates into the L1 cache**:
   - `OrderRepository.findWithItemsById` fetches only `orderItems` (leaving `item.product` as an uninitialized proxy whose `getId()` does not trigger a load), ensuring `productRepository.findAllByIdInForUpdate` is always the first load.
   - `LedgerAccountRepository.findIdByCode` uses a scalar `Long` projection for all monetary paths, ensuring `accountRepository.findAllByIdInForUpdate` is always the first load.
2. **Defense in depth**: Added `@Version` optimistic locking to `Product`, `LedgerAccount`, and `Payment` (`V5__add_versioning_and_payments_aggregate.sql`) so any future stale write fails loudly with `OptimisticLockException` instead of silently corrupting balances or stock.
3. **Clean business-exception handling**: Split `LedgerService.postTransaction` into a validation pass and a mutation pass, and annotated `authorizeOrderPayment` with `noRollbackFor = InsufficientFundsException.class` so failed payments commit `OrderStatus.CANCELLED` cleanly without triggering `UnexpectedRollbackException`.
