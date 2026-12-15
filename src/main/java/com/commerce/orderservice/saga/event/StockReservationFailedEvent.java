package com.commerce.orderservice.saga.event;

import java.math.BigDecimal;

public record StockReservationFailedEvent(
        Long orderId,
        Long userId,
        BigDecimal totalAmount,
        String reason
) {
}
