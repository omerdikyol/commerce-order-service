package com.commerce.orderservice.saga.event;

import java.math.BigDecimal;
import java.util.List;

public record OrderCreatedEvent(
        Long orderId,
        Long userId,
        BigDecimal totalAmount,
        List<OrderLinePayload> items
) {
    public record OrderLinePayload(Long productId, int quantity, BigDecimal priceAtPurchase) {
    }
}
