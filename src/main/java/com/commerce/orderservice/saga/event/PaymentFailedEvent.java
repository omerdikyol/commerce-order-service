package com.commerce.orderservice.saga.event;

public record PaymentFailedEvent(
        Long orderId,
        Long userId,
        String reason
) {
}
