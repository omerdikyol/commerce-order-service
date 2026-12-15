package com.commerce.orderservice.ledger.repository;

import com.commerce.orderservice.ledger.entity.LedgerEntry;
import java.util.List;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

public interface LedgerEntryRepository extends JpaRepository<LedgerEntry, Long> {

    @EntityGraph(attributePaths = {"transaction", "account"})
    List<LedgerEntry> findByAccountIdOrderByCreatedAtDescIdDesc(Long accountId, Pageable pageable);

    @Query(value = """
            SELECT COUNT(*) FROM (
                SELECT transaction_id
                FROM ledger_entries
                GROUP BY transaction_id
                HAVING SUM(CASE WHEN direction = 'DEBIT' THEN amount ELSE 0 END)
                    <> SUM(CASE WHEN direction = 'CREDIT' THEN amount ELSE 0 END)
            ) unbalanced
            """, nativeQuery = true)
    long countUnbalancedTransactions();

    @Query(value = """
            SELECT COUNT(*) FROM (
                SELECT a.id
                FROM ledger_accounts a
                LEFT JOIN ledger_entries e ON e.account_id = a.id
                GROUP BY a.id, a.balance
                HAVING a.balance <> COALESCE(
                    SUM(CASE WHEN e.direction = 'CREDIT' THEN e.amount ELSE -e.amount END),
                    0
                )
            ) drifted
            """, nativeQuery = true)
    long countDriftedAccountBalances();

    @Query(value = """
            SELECT COUNT(*)
            FROM ledger_accounts
            WHERE allow_negative = FALSE AND balance < 0
            """, nativeQuery = true)
    long countNegativeRestrictedAccounts();

    @Query(value = """
            SELECT COUNT(*) FROM (
                SELECT currency
                FROM ledger_accounts
                GROUP BY currency
                HAVING SUM(balance) <> 0
            ) unbalanced_currencies
            """, nativeQuery = true)
    long countUnbalancedCurrencies();
}
