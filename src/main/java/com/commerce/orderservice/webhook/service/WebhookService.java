package com.commerce.orderservice.webhook.service;

import com.commerce.orderservice.exception.ResourceNotFoundException;
import com.commerce.orderservice.webhook.dto.WebhookCreateRequest;
import com.commerce.orderservice.webhook.dto.WebhookEndpointResponse;
import com.commerce.orderservice.webhook.entity.WebhookDelivery;
import com.commerce.orderservice.webhook.entity.WebhookDeliveryStatus;
import com.commerce.orderservice.webhook.entity.WebhookEndpoint;
import com.commerce.orderservice.webhook.repository.WebhookDeliveryRepository;
import com.commerce.orderservice.webhook.repository.WebhookEndpointRepository;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Slf4j
@Service
@RequiredArgsConstructor
public class WebhookService {

    private final WebhookEndpointRepository endpointRepository;
    private final WebhookDeliveryRepository deliveryRepository;
    private final WebhookSigningService signingService;

    @Transactional
    public WebhookEndpointResponse registerEndpoint(Long userId, WebhookCreateRequest request) {
        String events = (request.getEvents() == null || request.getEvents().isEmpty())
                ? "*"
                : String.join(",", request.getEvents().stream().map(String::trim).filter(s -> !s.isEmpty()).toList());

        WebhookEndpoint saved = endpointRepository.save(WebhookEndpoint.builder()
                .userId(userId)
                .url(request.getUrl().trim())
                .signingSecret(signingService.generateSecret())
                .subscribedEvents(events)
                .active(true)
                .build());

        // Return full signingSecret once on creation
        return toResponse(saved, true);
    }

    @Transactional(readOnly = true)
    public List<WebhookEndpointResponse> listEndpoints(Long userId) {
        return endpointRepository.findByUserIdOrderByCreatedAtDesc(userId).stream()
                .map(e -> toResponse(e, false))
                .toList();
    }

    @Transactional(readOnly = true)
    public List<WebhookDelivery> listDeliveries(Long userId, Long endpointId) {
        endpointRepository.findByIdAndUserId(endpointId, userId)
                .orElseThrow(() -> new ResourceNotFoundException("Webhook endpoint not found: " + endpointId));
        return deliveryRepository.findByEndpointIdOrderByCreatedAtDesc(endpointId);
    }

    @Transactional
    public void deleteEndpoint(Long userId, Long endpointId) {
        WebhookEndpoint endpoint = endpointRepository.findByIdAndUserId(endpointId, userId)
                .orElseThrow(() -> new ResourceNotFoundException("Webhook endpoint not found: " + endpointId));
        endpointRepository.delete(endpoint);
    }

    @Transactional
    public int enqueueForUser(Long userId, UUID eventId, String eventType, String payload) {
        List<WebhookEndpoint> endpoints = endpointRepository.findByUserIdAndActiveTrue(userId);
        int enqueued = 0;
        LocalDateTime now = LocalDateTime.now();

        for (WebhookEndpoint endpoint : endpoints) {
            if (!endpoint.subscribesTo(eventType)) {
                continue;
            }
            if (deliveryRepository.existsByEndpointIdAndEventId(endpoint.getId(), eventId)) {
                continue;
            }
            deliveryRepository.save(WebhookDelivery.builder()
                    .id(UUID.randomUUID())
                    .endpointId(endpoint.getId())
                    .eventId(eventId)
                    .eventType(eventType)
                    .payload(payload)
                    .status(WebhookDeliveryStatus.PENDING)
                    .nextAttemptAt(now)
                    .createdAt(now)
                    .build());
            enqueued++;
        }
        return enqueued;
    }

    private WebhookEndpointResponse toResponse(WebhookEndpoint endpoint, boolean revealSecret) {
        String secret = revealSecret
                ? endpoint.getSigningSecret()
                : endpoint.getSigningSecret().substring(0, Math.min(12, endpoint.getSigningSecret().length())) + "...";
        return WebhookEndpointResponse.builder()
                .id(endpoint.getId())
                .url(endpoint.getUrl())
                .signingSecret(secret)
                .subscribedEvents(endpoint.getSubscribedEvents())
                .active(endpoint.isActive())
                .consecutiveFailures(endpoint.getConsecutiveFailures())
                .createdAt(endpoint.getCreatedAt())
                .build();
    }
}
