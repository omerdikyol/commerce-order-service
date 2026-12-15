package com.commerce.orderservice.ledger.service;

import com.commerce.orderservice.audit.service.AuditLogService;
import com.commerce.orderservice.exception.ResourceNotFoundException;
import com.commerce.orderservice.ledger.dto.FxExchangeRequest;
import com.commerce.orderservice.ledger.dto.FxExchangeResponse;
import com.commerce.orderservice.ledger.entity.EntryDirection;
import com.commerce.orderservice.ledger.entity.FxRate;
import com.commerce.orderservice.ledger.entity.LedgerTransaction;
import com.commerce.orderservice.ledger.repository.FxRateRepository;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class FxExchangeService {

    private final FxRateRepository fxRateRepository;
    private final LedgerService ledgerService;
    private final AuditLogService auditLogService;

    @Transactional(readOnly = true)
    public List<FxRate> listRates() {
        return fxRateRepository.findAll();
    }

    /**
     * Executes an atomic 4-leg multi-currency double-entry FX conversion:
     *   Leg 1 (base currency):  DEBIT USER_WALLET:<user>:<base> / CREDIT FX_POSITION:<base>
     *   Leg 2 (quote currency): DEBIT FX_POSITION:<quote>       / CREDIT USER_WALLET:<user>:<quote>
     * Each currency remains strictly zero-sum across all accounts.
     */
    @Transactional
    public FxExchangeResponse exchange(Long userId, String idempotencyKey, FxExchangeRequest request) {
        String from = LedgerService.normalizeCurrency(request.getFromCurrency());
        String to = LedgerService.normalizeCurrency(request.getToCurrency());
        if (from.equals(to)) {
            throw new IllegalArgumentException("Source and target currencies must differ");
        }

        String effectiveKey = (idempotencyKey == null || idempotencyKey.isBlank())
                ? "fx:" + userId + ":" + UUID.randomUUID()
                : idempotencyKey.trim();

        FxRate fxRate = fxRateRepository.findByBaseCurrencyAndQuoteCurrency(from, to)
                .orElseThrow(() -> new ResourceNotFoundException("FX rate not configured for pair " + from + "/" + to));

        BigDecimal debited = request.getAmount().setScale(2, RoundingMode.HALF_UP);
        BigDecimal credited = debited.multiply(fxRate.getRate()).setScale(2, RoundingMode.HALF_UP);
        if (credited.compareTo(BigDecimal.ZERO) <= 0) {
            throw new IllegalArgumentException("Converted amount must be strictly positive");
        }

        Long sourceWalletId = ledgerService.getOrCreateUserWalletId(userId, from);
        Long targetWalletId = ledgerService.getOrCreateUserWalletId(userId, to);
        Long sourceFxPosId = ledgerService.requireSystemAccountId("FX_POSITION:" + from);
        Long targetFxPosId = ledgerService.requireSystemAccountId("FX_POSITION:" + to);

        LedgerTransaction sourceTx = ledgerService.postTransaction(
                effectiveKey + ":src",
                "FX_EXCHANGE_DEBIT",
                effectiveKey,
                "FX sell " + debited + " " + from + " -> " + to + " @" + fxRate.getRate(),
                List.of(
                        new LedgerService.LedgerLine(sourceWalletId, EntryDirection.DEBIT, debited),
                        new LedgerService.LedgerLine(sourceFxPosId, EntryDirection.CREDIT, debited)
                )
        );

        LedgerTransaction targetTx = ledgerService.postTransaction(
                effectiveKey + ":dst",
                "FX_EXCHANGE_CREDIT",
                effectiveKey,
                "FX buy " + credited + " " + to + " from " + from + " @" + fxRate.getRate(),
                List.of(
                        new LedgerService.LedgerLine(targetFxPosId, EntryDirection.DEBIT, credited),
                        new LedgerService.LedgerLine(targetWalletId, EntryDirection.CREDIT, credited)
                )
        );

        auditLogService.record(
                userId,
                "FX_EXCHANGE",
                "LEDGER_FX",
                effectiveKey,
                Map.of(
                        "fromCurrency", from,
                        "toCurrency", to,
                        "debitedAmount", debited,
                        "creditedAmount", credited,
                        "rate", fxRate.getRate(),
                        "sourceTxId", sourceTx.getId(),
                        "targetTxId", targetTx.getId()
                )
        );

        return FxExchangeResponse.builder()
                .idempotencyKey(effectiveKey)
                .fromCurrency(from)
                .toCurrency(to)
                .debitedAmount(debited)
                .creditedAmount(credited)
                .appliedRate(fxRate.getRate())
                .sourceLedgerTxId(sourceTx.getId())
                .targetLedgerTxId(targetTx.getId())
                .sourceWalletBalance(ledgerService.getWallet(userId, from).balance())
                .targetWalletBalance(ledgerService.getWallet(userId, to).balance())
                .build();
    }
}
