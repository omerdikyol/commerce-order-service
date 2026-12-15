package com.commerce.orderservice.ledger.service;

import com.commerce.orderservice.ledger.dto.ReconciliationReportResponse;
import com.commerce.orderservice.ledger.dto.TrialBalanceResponse;
import com.commerce.orderservice.ledger.entity.LedgerAccount;
import com.commerce.orderservice.ledger.repository.LedgerAccountRepository;
import com.commerce.orderservice.ledger.repository.LedgerEntryRepository;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Slf4j
@Service
public class LedgerReconciliationService {

    private final LedgerAccountRepository accountRepository;
    private final LedgerEntryRepository entryRepository;
    private final Counter reconciliationRuns;
    private final AtomicLong lastDiscrepancyCount = new AtomicLong(0);

    public LedgerReconciliationService(
            LedgerAccountRepository accountRepository,
            LedgerEntryRepository entryRepository,
            MeterRegistry meterRegistry
    ) {
        this.accountRepository = accountRepository;
        this.entryRepository = entryRepository;
        this.reconciliationRuns = Counter.builder("ledger.reconciliation.runs")
                .description("Number of ledger reconciliation checks executed")
                .register(meterRegistry);
        meterRegistry.gauge("ledger.reconciliation.discrepancies", lastDiscrepancyCount);
    }

    @Scheduled(fixedDelayString = "${app.ledger.reconciliation-interval-ms:60000}")
    public void scheduledReconcile() {
        ReconciliationReportResponse report = reconcile();
        if (!report.balanced()) {
            log.error("LEDGER RECONCILIATION FAILED: {}", report);
        } else {
            log.debug("Ledger reconciliation passed at {}", report.checkedAt());
        }
    }

    @Transactional(readOnly = true)
    public ReconciliationReportResponse reconcile() {
        reconciliationRuns.increment();

        long unbalanced = entryRepository.countUnbalancedTransactions();
        long drifted = entryRepository.countDriftedAccountBalances();
        long negativeRestricted = entryRepository.countNegativeRestrictedAccounts();
        long unbalancedCurrencies = entryRepository.countUnbalancedCurrencies();
        BigDecimal globalNet = accountRepository.sumAllBalances().setScale(2, RoundingMode.HALF_UP);

        boolean zeroSum = globalNet.compareTo(BigDecimal.ZERO) == 0;
        long totalDiscrepancies = unbalanced + drifted + negativeRestricted + unbalancedCurrencies + (zeroSum ? 0 : 1);
        lastDiscrepancyCount.set(totalDiscrepancies);

        return ReconciliationReportResponse.builder()
                .balanced(totalDiscrepancies == 0)
                .unbalancedTransactions(unbalanced)
                .driftedAccounts(drifted)
                .negativeRestrictedAccounts(negativeRestricted)
                .globalNetBalance(globalNet)
                .checkedAt(Instant.now())
                .build();
    }

    @Transactional(readOnly = true)
    public TrialBalanceResponse trialBalance() {
        List<LedgerAccount> accounts = accountRepository.findAll().stream()
                .sorted(Comparator.comparing(LedgerAccount::getCode))
                .toList();

        BigDecimal totalCredits = BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP);
        BigDecimal totalDebits = BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP);
        List<TrialBalanceResponse.AccountLine> lines = accounts.stream()
                .map(a -> TrialBalanceResponse.AccountLine.builder()
                        .accountId(a.getId())
                        .code(a.getCode())
                        .accountType(a.getAccountType())
                        .currency(a.getCurrency())
                        .balance(a.getBalance())
                        .build())
                .toList();

        for (LedgerAccount account : accounts) {
            if (account.getBalance().compareTo(BigDecimal.ZERO) >= 0) {
                totalCredits = totalCredits.add(account.getBalance());
            } else {
                totalDebits = totalDebits.add(account.getBalance().abs());
            }
        }
        BigDecimal net = totalCredits.subtract(totalDebits).setScale(2, RoundingMode.HALF_UP);

        return TrialBalanceResponse.builder()
                .balanced(net.compareTo(BigDecimal.ZERO) == 0)
                .totalDebits(totalDebits)
                .totalCredits(totalCredits)
                .netBalance(net)
                .generatedAt(Instant.now())
                .accounts(lines)
                .build();
    }
}
