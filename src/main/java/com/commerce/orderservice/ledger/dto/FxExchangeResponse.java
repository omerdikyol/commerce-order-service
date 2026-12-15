package com.commerce.orderservice.ledger.dto;

import java.math.BigDecimal;
import lombok.Builder;

@Builder
public record FxExchangeResponse(
        String idempotencyKey,
        String fromCurrency,
        String toCurrency,
        BigDecimal debitedAmount,
        BigDecimal creditedAmount,
        BigDecimal appliedRate,
        Long sourceLedgerTxId,
        Long targetLedgerTxId,
        BigDecimal sourceWalletBalance,
        BigDecimal targetWalletBalance
) {
}
