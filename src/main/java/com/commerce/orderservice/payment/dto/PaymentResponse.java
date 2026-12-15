package com.commerce.orderservice.payment.dto;

import com.commerce.orderservice.payment.entity.PaymentStatus;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import lombok.Builder;

@Builder
public record PaymentResponse(
        Long id,
        Long orderId,
        PaymentStatus status,
        BigDecimal authorizedAmount,
        BigDecimal capturedAmount,
        BigDecimal refundedAmount,
        String currency,
        Long authLedgerTxId,
        Long captureLedgerTxId,
        String failureReason,
        LocalDateTime createdAt,
        LocalDateTime updatedAt,
        List<RefundItem> refunds
) {
    @Builder
    public record RefundItem(
            Long id,
            String idempotencyKey,
            BigDecimal amount,
            String reason,
            Long ledgerTxId,
            LocalDateTime createdAt
    ) {
    }
}
