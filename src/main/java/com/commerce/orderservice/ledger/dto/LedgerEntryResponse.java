package com.commerce.orderservice.ledger.dto;

import com.commerce.orderservice.ledger.entity.EntryDirection;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import lombok.Builder;

@Builder
public record LedgerEntryResponse(
        Long id,
        Long transactionId,
        String referenceType,
        String referenceId,
        EntryDirection direction,
        BigDecimal amount,
        String description,
        LocalDateTime createdAt
) {
}
