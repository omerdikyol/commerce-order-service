package com.commerce.orderservice.saga.event;

public record StockReservedEvent(
        Long orderId,
        Long userId
) {
}
