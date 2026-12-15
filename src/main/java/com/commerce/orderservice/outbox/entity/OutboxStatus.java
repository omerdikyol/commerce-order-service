package com.commerce.orderservice.outbox.entity;

public enum OutboxStatus {
    PENDING,
    PUBLISHED,
    DEAD_LETTER
}
