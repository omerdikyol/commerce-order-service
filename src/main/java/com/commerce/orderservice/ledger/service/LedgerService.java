package com.commerce.orderservice.ledger.service;

import com.commerce.orderservice.entity.User;
import com.commerce.orderservice.exception.InsufficientFundsException;
import com.commerce.orderservice.exception.ResourceNotFoundException;
import com.commerce.orderservice.exception.UnbalancedLedgerTransactionException;
import com.commerce.orderservice.ledger.dto.LedgerEntryResponse;
import com.commerce.orderservice.ledger.dto.WalletResponse;
import com.commerce.orderservice.ledger.entity.AccountType;
import com.commerce.orderservice.ledger.entity.EntryDirection;
import com.commerce.orderservice.ledger.entity.LedgerAccount;
import com.commerce.orderservice.ledger.entity.LedgerEntry;
import com.commerce.orderservice.ledger.entity.LedgerTransaction;
import com.commerce.orderservice.ledger.repository.LedgerAccountRepository;
import com.commerce.orderservice.ledger.repository.LedgerEntryRepository;
import com.commerce.orderservice.ledger.repository.LedgerTransactionRepository;
import com.commerce.orderservice.repository.UserRepository;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class LedgerService {

    public static final String SYSTEM_FUNDING_CODE = "SYSTEM_FUNDING";
    public static final String MERCHANT_ESCROW_CODE = "MERCHANT_ESCROW";
    public static final String MERCHANT_REVENUE_CODE = "MERCHANT_REVENUE";

    private final LedgerAccountRepository accountRepository;
    private final LedgerTransactionRepository transactionRepository;
    private final LedgerEntryRepository entryRepository;
    private final UserRepository userRepository;

    public record LedgerLine(Long accountId, EntryDirection direction, BigDecimal amount) {
    }

    @Transactional
    public LedgerAccount getOrCreateUserWallet(Long userId) {
        return getOrCreateUserWallet(userId, "USD");
    }

    @Transactional
    public LedgerAccount getOrCreateUserWallet(Long userId, String rawCurrency) {
        String currency = normalizeCurrency(rawCurrency);
        String code = walletCode(userId, currency);
        Optional<LedgerAccount> existing = accountRepository.findByCode(code);
        if (existing.isPresent()) {
            return existing.get();
        }
        User user = userRepository.findById(userId)
                .orElseThrow(() -> new ResourceNotFoundException("User not found with id: " + userId));

        LedgerAccount wallet = LedgerAccount.builder()
                .code(code)
                .user(user)
                .accountType(AccountType.USER_WALLET)
                .currency(currency)
                .allowNegative(false)
                .balance(BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP))
                .build();
        return accountRepository.saveAndFlush(wallet);
    }

    @Transactional
    public Long getOrCreateUserWalletId(Long userId) {
        return getOrCreateUserWalletId(userId, "USD");
    }

    @Transactional
    public Long getOrCreateUserWalletId(Long userId, String rawCurrency) {
        String currency = normalizeCurrency(rawCurrency);
        String code = walletCode(userId, currency);
        Optional<Long> existingId = accountRepository.findIdByCode(code);
        if (existingId.isPresent()) {
            return existingId.get();
        }
        return getOrCreateUserWallet(userId, currency).getId();
    }

    @Transactional
    public WalletResponse topUpWallet(Long userId, BigDecimal rawAmount, String idempotencyKey, String description) {
        BigDecimal amount = normalizeAmount(rawAmount);
        String effectiveKey = (idempotencyKey == null || idempotencyKey.isBlank())
                ? "wallet-topup:" + userId + ":" + UUID.randomUUID()
                : idempotencyKey.trim();

        Long fundingId = requireSystemAccountId(SYSTEM_FUNDING_CODE);
        Long walletId = getOrCreateUserWalletId(userId);

        postTransaction(
                effectiveKey,
                "WALLET_TOPUP",
                String.valueOf(userId),
                description != null ? description : "Wallet top-up",
                List.of(
                        new LedgerLine(fundingId, EntryDirection.DEBIT, amount),
                        new LedgerLine(walletId, EntryDirection.CREDIT, amount)
                )
        );

        return getWallet(userId);
    }

    @Transactional(noRollbackFor = InsufficientFundsException.class)
    public LedgerTransaction authorizeOrderPayment(Long userId, Long orderId, BigDecimal rawAmount) {
        BigDecimal amount = normalizeAmount(rawAmount);
        Long walletId = getOrCreateUserWalletId(userId);
        Long escrowId = requireSystemAccountId(MERCHANT_ESCROW_CODE);

        return postTransaction(
                "order-payment:" + orderId,
                "ORDER_PAYMENT",
                String.valueOf(orderId),
                "Payment authorization for order #" + orderId,
                List.of(
                        new LedgerLine(walletId, EntryDirection.DEBIT, amount),
                        new LedgerLine(escrowId, EntryDirection.CREDIT, amount)
                )
        );
    }

    @Transactional
    public LedgerTransaction settleOrderPayment(Long orderId, BigDecimal rawAmount) {
        BigDecimal amount = normalizeAmount(rawAmount);
        Long escrowId = requireSystemAccountId(MERCHANT_ESCROW_CODE);
        Long revenueId = requireSystemAccountId(MERCHANT_REVENUE_CODE);

        return postTransaction(
                "order-settlement:" + orderId,
                "ORDER_SETTLEMENT",
                String.valueOf(orderId),
                "Revenue settlement for confirmed order #" + orderId,
                List.of(
                        new LedgerLine(escrowId, EntryDirection.DEBIT, amount),
                        new LedgerLine(revenueId, EntryDirection.CREDIT, amount)
                )
        );
    }

    @Transactional
    public LedgerTransaction refundOrderPayment(Long userId, Long orderId, BigDecimal rawAmount) {
        BigDecimal amount = normalizeAmount(rawAmount);
        Long escrowId = requireSystemAccountId(MERCHANT_ESCROW_CODE);
        Long walletId = getOrCreateUserWalletId(userId);

        return postTransaction(
                "order-refund:" + orderId,
                "ORDER_REFUND",
                String.valueOf(orderId),
                "Compensating refund for cancelled order #" + orderId,
                List.of(
                        new LedgerLine(escrowId, EntryDirection.DEBIT, amount),
                        new LedgerLine(walletId, EntryDirection.CREDIT, amount)
                )
        );
    }

    @Transactional
    public LedgerTransaction refundCapturedPayment(
            Long userId,
            Long orderId,
            BigDecimal rawAmount,
            String idempotencyKey,
            String reason
    ) {
        BigDecimal amount = normalizeAmount(rawAmount);
        Long revenueId = requireSystemAccountId(MERCHANT_REVENUE_CODE);
        Long walletId = getOrCreateUserWalletId(userId);

        return postTransaction(
                "captured-refund:" + orderId + ":" + idempotencyKey,
                "CAPTURED_REFUND",
                String.valueOf(orderId),
                reason != null && !reason.isBlank() ? reason : "Customer refund for order #" + orderId,
                List.of(
                        new LedgerLine(revenueId, EntryDirection.DEBIT, amount),
                        new LedgerLine(walletId, EntryDirection.CREDIT, amount)
                )
        );
    }

    @Transactional(noRollbackFor = InsufficientFundsException.class)
    public LedgerTransaction postTransaction(
            String idempotencyKey,
            String referenceType,
            String referenceId,
            String description,
            List<LedgerLine> lines
    ) {
        if (idempotencyKey == null || idempotencyKey.isBlank()) {
            throw new IllegalArgumentException("Ledger transaction idempotencyKey is required");
        }
        if (lines == null || lines.size() < 2) {
            throw new UnbalancedLedgerTransactionException("Double-entry transaction requires at least 2 entries");
        }

        Optional<LedgerTransaction> existing = transactionRepository.findByIdempotencyKey(idempotencyKey);
        if (existing.isPresent()) {
            return existing.get();
        }

        BigDecimal totalDebits = BigDecimal.ZERO;
        BigDecimal totalCredits = BigDecimal.ZERO;
        Set<Long> sortedAccountIds = new TreeSet<>();

        for (LedgerLine line : lines) {
            BigDecimal amt = normalizeAmount(line.amount());
            if (line.direction() == EntryDirection.DEBIT) {
                totalDebits = totalDebits.add(amt);
            } else {
                totalCredits = totalCredits.add(amt);
            }
            sortedAccountIds.add(line.accountId());
        }

        if (totalDebits.compareTo(totalCredits) != 0) {
            throw new UnbalancedLedgerTransactionException(
                    "Unbalanced ledger transaction: debits=" + totalDebits + ", credits=" + totalCredits
            );
        }

        // Acquire pessimistic write locks in deterministic account-id order to prevent deadlocks
        List<LedgerAccount> lockedAccounts = accountRepository.findAllByIdInForUpdate(sortedAccountIds);
        Map<Long, LedgerAccount> accountMap = new HashMap<>();
        for (LedgerAccount account : lockedAccounts) {
            accountMap.put(account.getId(), account);
        }
        if (accountMap.size() != sortedAccountIds.size()) {
            throw new ResourceNotFoundException("One or more ledger accounts were not found");
        }

        // Compute net delta per account before mutating balances
        Map<Long, BigDecimal> deltas = new HashMap<>();
        for (LedgerLine line : lines) {
            BigDecimal amt = normalizeAmount(line.amount());
            BigDecimal signed = line.direction() == EntryDirection.CREDIT ? amt : amt.negate();
            deltas.merge(line.accountId(), signed, BigDecimal::add);
        }

        List<LedgerAccount> orderedAccounts = lockedAccounts.stream()
                .sorted(Comparator.comparing(LedgerAccount::getId))
                .toList();

        // Pass 1: validate all target balances before mutating any entity (keeps persistence context clean on throw)
        Map<Long, BigDecimal> nextBalances = new HashMap<>();
        for (LedgerAccount account : orderedAccounts) {
            BigDecimal delta = deltas.getOrDefault(account.getId(), BigDecimal.ZERO);
            BigDecimal nextBalance = account.getBalance().add(delta).setScale(2, RoundingMode.HALF_UP);
            if (!account.isAllowNegative() && nextBalance.compareTo(BigDecimal.ZERO) < 0) {
                throw new InsufficientFundsException(
                        "Insufficient funds in account " + account.getCode()
                                + ": available=" + account.getBalance() + ", required=" + delta.abs()
                );
            }
            nextBalances.put(account.getId(), nextBalance);
        }

        // Pass 2: apply validated balances
        for (LedgerAccount account : orderedAccounts) {
            account.setBalance(nextBalances.get(account.getId()));
        }

        LedgerTransaction tx = LedgerTransaction.builder()
                .idempotencyKey(idempotencyKey)
                .referenceType(referenceType)
                .referenceId(referenceId)
                .description(description)
                .build();

        List<LedgerEntry> entries = new ArrayList<>();
        for (LedgerLine line : lines) {
            entries.add(LedgerEntry.builder()
                    .transaction(tx)
                    .account(accountMap.get(line.accountId()))
                    .direction(line.direction())
                    .amount(normalizeAmount(line.amount()))
                    .build());
        }
        tx.setEntries(entries);

        LedgerTransaction saved = transactionRepository.saveAndFlush(tx);
        accountRepository.saveAllAndFlush(orderedAccounts);
        return saved;
    }

    @Transactional
    public WalletResponse getWallet(Long userId) {
        return getWallet(userId, "USD");
    }

    @Transactional
    public WalletResponse getWallet(Long userId, String rawCurrency) {
        LedgerAccount wallet = getOrCreateUserWallet(userId, rawCurrency);
        List<LedgerEntryResponse> entries = entryRepository
                .findByAccountIdOrderByCreatedAtDescIdDesc(wallet.getId(), PageRequest.of(0, 50))
                .stream()
                .map(e -> LedgerEntryResponse.builder()
                        .id(e.getId())
                        .transactionId(e.getTransaction().getId())
                        .referenceType(e.getTransaction().getReferenceType())
                        .referenceId(e.getTransaction().getReferenceId())
                        .direction(e.getDirection())
                        .amount(e.getAmount())
                        .description(e.getTransaction().getDescription())
                        .createdAt(e.getCreatedAt())
                        .build())
                .toList();

        return WalletResponse.builder()
                .accountId(wallet.getId())
                .accountCode(wallet.getCode())
                .currency(wallet.getCurrency())
                .balance(wallet.getBalance())
                .recentEntries(entries)
                .build();
    }

    @Transactional(readOnly = true)
    public BigDecimal getAccountBalance(String code) {
        return requireSystemAccount(code).getBalance();
    }

    public Long requireSystemAccountId(String code) {
        return accountRepository.findIdByCode(code)
                .orElseThrow(() -> new ResourceNotFoundException("Ledger account not found: " + code));
    }

    private LedgerAccount requireSystemAccount(String code) {
        return accountRepository.findByCode(code)
                .orElseThrow(() -> new ResourceNotFoundException("Ledger account not found: " + code));
    }

    public static String walletCode(Long userId) {
        return walletCode(userId, "USD");
    }

    public static String walletCode(Long userId, String currency) {
        String normalized = normalizeCurrency(currency);
        return "USD".equals(normalized) ? "USER_WALLET:" + userId : "USER_WALLET:" + userId + ":" + normalized;
    }

    public static String normalizeCurrency(String rawCurrency) {
        if (rawCurrency == null || rawCurrency.isBlank()) {
            return "USD";
        }
        return rawCurrency.trim().toUpperCase();
    }

    private BigDecimal normalizeAmount(BigDecimal amount) {
        if (amount == null || amount.compareTo(BigDecimal.ZERO) <= 0) {
            throw new IllegalArgumentException("Ledger amount must be strictly positive");
        }
        return amount.setScale(2, RoundingMode.HALF_UP);
    }
}
