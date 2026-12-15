package com.commerce.orderservice.integration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.commerce.orderservice.entity.User;
import com.commerce.orderservice.entity.enums.Role;
import com.commerce.orderservice.exception.InsufficientFundsException;
import com.commerce.orderservice.exception.UnbalancedLedgerTransactionException;
import com.commerce.orderservice.ledger.dto.ReconciliationReportResponse;
import com.commerce.orderservice.ledger.dto.WalletResponse;
import com.commerce.orderservice.ledger.entity.EntryDirection;
import com.commerce.orderservice.ledger.entity.LedgerAccount;
import com.commerce.orderservice.ledger.entity.LedgerTransaction;
import com.commerce.orderservice.ledger.repository.LedgerAccountRepository;
import com.commerce.orderservice.ledger.service.LedgerReconciliationService;
import com.commerce.orderservice.ledger.service.LedgerService;
import com.commerce.orderservice.repository.UserRepository;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;

class LedgerIntegrationTest extends AbstractIntegrationTest {

    @Autowired
    private LedgerService ledgerService;

    @Autowired
    private LedgerReconciliationService reconciliationService;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private LedgerAccountRepository accountRepository;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    private User createTestUser(String prefix) {
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        return userRepository.save(User.builder()
                .username(prefix + "_" + suffix)
                .password("hashed")
                .email(prefix + "_" + suffix + "@test.com")
                .role(Role.USER)
                .build());
    }

    @Test
    void doubleEntryTopUp_isIdempotentAndReconciles() {
        User user = createTestUser("ledger_idem");
        String key = "topup-" + UUID.randomUUID();

        WalletResponse first = ledgerService.topUpWallet(user.getId(), new BigDecimal("150.00"), key, "Initial deposit");
        WalletResponse duplicate = ledgerService.topUpWallet(user.getId(), new BigDecimal("150.00"), key, "Retry");

        assertThat(first.balance()).isEqualByComparingTo("150.00");
        assertThat(duplicate.balance()).isEqualByComparingTo("150.00");
        assertThat(duplicate.recentEntries()).hasSize(1);

        ReconciliationReportResponse report = reconciliationService.reconcile();
        assertThat(report.balanced()).isTrue();
        assertThat(report.globalNetBalance()).isEqualByComparingTo("0.00");
    }

    @Test
    void unbalancedTransaction_isRejected() {
        User user = createTestUser("ledger_unbal");
        LedgerAccount wallet = ledgerService.getOrCreateUserWallet(user.getId());
        LedgerAccount funding = accountRepository.findByCode(LedgerService.SYSTEM_FUNDING_CODE).orElseThrow();

        assertThatThrownBy(() -> ledgerService.postTransaction(
                "unbal-" + UUID.randomUUID(),
                "TEST",
                "1",
                "Broken entry",
                List.of(
                        new LedgerService.LedgerLine(funding.getId(), EntryDirection.DEBIT, new BigDecimal("100.00")),
                        new LedgerService.LedgerLine(wallet.getId(), EntryDirection.CREDIT, new BigDecimal("99.00"))
                )
        )).isInstanceOf(UnbalancedLedgerTransactionException.class);
    }

    @Test
    void appendOnlyTriggers_blockUpdateAndDeleteOnLedgerTables() {
        User user = createTestUser("ledger_append");
        ledgerService.topUpWallet(user.getId(), new BigDecimal("50.00"), "append-" + UUID.randomUUID(), "Topup");

        Long entryId = jdbcTemplate.queryForObject("SELECT MAX(id) FROM ledger_entries", Long.class);
        Long txId = jdbcTemplate.queryForObject("SELECT MAX(id) FROM ledger_transactions", Long.class);

        assertThatThrownBy(() ->
                jdbcTemplate.update("UPDATE ledger_entries SET amount = 999.00 WHERE id = ?", entryId)
        ).isInstanceOf(DataAccessException.class)
                .hasMessageContaining("append-only");

        assertThatThrownBy(() ->
                jdbcTemplate.update("DELETE FROM ledger_transactions WHERE id = ?", txId)
        ).isInstanceOf(DataAccessException.class)
                .hasMessageContaining("append-only");
    }

    @Test
    void concurrentDebits_neverOverdrawWallet() throws Exception {
        User user = createTestUser("ledger_race");
        ledgerService.topUpWallet(user.getId(), new BigDecimal("100.00"), "race-topup-" + UUID.randomUUID(), "Seed");
        LedgerAccount wallet = ledgerService.getOrCreateUserWallet(user.getId());
        LedgerAccount escrow = accountRepository.findByCode(LedgerService.MERCHANT_ESCROW_CODE).orElseThrow();

        int threads = 10;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch startGate = new CountDownLatch(1);
        AtomicInteger succeeded = new AtomicInteger();
        AtomicInteger insufficient = new AtomicInteger();

        List<Callable<Void>> tasks = new ArrayList<>();
        for (int i = 0; i < threads; i++) {
            final int idx = i;
            tasks.add(() -> {
                startGate.await();
                try {
                    LedgerTransaction tx = ledgerService.postTransaction(
                            "race-debit-" + user.getId() + "-" + idx,
                            "CONCURRENT_TEST",
                            String.valueOf(idx),
                            "Concurrent debit",
                            List.of(
                                    new LedgerService.LedgerLine(wallet.getId(), EntryDirection.DEBIT, new BigDecimal("30.00")),
                                    new LedgerService.LedgerLine(escrow.getId(), EntryDirection.CREDIT, new BigDecimal("30.00"))
                            )
                    );
                    if (tx != null) {
                        succeeded.incrementAndGet();
                    }
                } catch (InsufficientFundsException ex) {
                    insufficient.incrementAndGet();
                }
                return null;
            });
        }

        List<Future<Void>> futures = new ArrayList<>();
        for (Callable<Void> task : tasks) {
            futures.add(pool.submit(task));
        }
        startGate.countDown();
        for (Future<Void> f : futures) {
            f.get();
        }
        pool.shutdown();

        assertThat(succeeded.get()).isEqualTo(3);
        assertThat(insufficient.get()).isEqualTo(7);
        assertThat(ledgerService.getWallet(user.getId()).balance()).isEqualByComparingTo("10.00");

        ReconciliationReportResponse report = reconciliationService.reconcile();
        assertThat(report.balanced()).isTrue();
        assertThat(report.negativeRestrictedAccounts()).isZero();
    }
}
