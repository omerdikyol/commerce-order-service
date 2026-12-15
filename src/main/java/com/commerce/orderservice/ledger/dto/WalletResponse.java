package com.commerce.orderservice.ledger.dto;

import java.math.BigDecimal;
import java.util.List;
import lombok.Builder;

@Builder
public record WalletResponse(
        Long accountId,
        String accountCode,
        String currency,
        BigDecimal balance,
        List<LedgerEntryResponse> recentEntries
) {
}
