package com.commerce.orderservice.saga.event;

import java.math.BigDecimal;

public record PaymentSucceededEvent(
        Long orderId,
        Long userId,
        BigDecimal totalAmount,
        Long ledgerTransactionId
) {
}
