package com.commerce.orderservice.ledger.dto;

import java.math.BigDecimal;
import java.time.Instant;
import lombok.Builder;

@Builder
public record ReconciliationReportResponse(
        boolean balanced,
        long unbalancedTransactions,
        long driftedAccounts,
        long negativeRestrictedAccounts,
        BigDecimal globalNetBalance,
        Instant checkedAt
) {
}
