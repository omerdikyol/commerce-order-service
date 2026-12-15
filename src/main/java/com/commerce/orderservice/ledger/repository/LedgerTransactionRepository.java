package com.commerce.orderservice.ledger.repository;

import com.commerce.orderservice.ledger.entity.LedgerTransaction;
import java.util.Optional;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;

public interface LedgerTransactionRepository extends JpaRepository<LedgerTransaction, Long> {

    @EntityGraph(attributePaths = {"entries", "entries.account"})
    Optional<LedgerTransaction> findByIdempotencyKey(String idempotencyKey);
}
