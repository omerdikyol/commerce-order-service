package com.commerce.orderservice.ledger.dto;

import com.commerce.orderservice.ledger.entity.AccountType;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import lombok.Builder;

@Builder
public record TrialBalanceResponse(
        boolean balanced,
        BigDecimal totalDebits,
        BigDecimal totalCredits,
        BigDecimal netBalance,
        Instant generatedAt,
        List<AccountLine> accounts
) {
    @Builder
    public record AccountLine(
            Long accountId,
            String code,
            AccountType accountType,
            String currency,
            BigDecimal balance
    ) {
    }
}
