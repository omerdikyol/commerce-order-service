package com.commerce.orderservice.webhook.dto;

import java.time.LocalDateTime;
import lombok.Builder;

@Builder
public record WebhookEndpointResponse(
        Long id,
        String url,
        String signingSecret,
        String subscribedEvents,
        boolean active,
        int consecutiveFailures,
        LocalDateTime createdAt
) {
}
