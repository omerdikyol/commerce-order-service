package com.commerce.orderservice.webhook.service;

import com.commerce.orderservice.webhook.entity.WebhookDelivery;
import com.commerce.orderservice.webhook.entity.WebhookDeliveryStatus;
import com.commerce.orderservice.webhook.entity.WebhookEndpoint;
import com.commerce.orderservice.webhook.repository.WebhookDeliveryRepository;
import com.commerce.orderservice.webhook.repository.WebhookEndpointRepository;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Slf4j
@Service
@ConditionalOnProperty(name = "app.webhook.dispatcher-enabled", havingValue = "true", matchIfMissing = true)
public class WebhookDispatcher {

    private static final int AUTO_DISABLE_THRESHOLD = 10;

    private final WebhookDeliveryRepository deliveryRepository;
    private final WebhookEndpointRepository endpointRepository;
    private final WebhookSigningService signingService;
    private final HttpClient httpClient;
    private final int batchSize;
    private final int maxAttempts;
    private final long baseBackoffMs;
    private final Counter succeededCounter;
    private final Counter failedCounter;

    public WebhookDispatcher(
            WebhookDeliveryRepository deliveryRepository,
            WebhookEndpointRepository endpointRepository,
            WebhookSigningService signingService,
            MeterRegistry meterRegistry,
            @Value("${app.webhook.batch-size:25}") int batchSize,
            @Value("${app.webhook.max-attempts:5}") int maxAttempts,
            @Value("${app.webhook.base-backoff-ms:250}") long baseBackoffMs,
            @Value("${app.webhook.timeout-ms:3000}") long timeoutMs
    ) {
        this.deliveryRepository = deliveryRepository;
        this.endpointRepository = endpointRepository;
        this.signingService = signingService;
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofMillis(timeoutMs))
                .build();
        this.batchSize = batchSize;
        this.maxAttempts = maxAttempts;
        this.baseBackoffMs = baseBackoffMs;
        this.succeededCounter = Counter.builder("webhook.deliveries.succeeded")
                .description("Outbound signed webhooks delivered successfully")
                .register(meterRegistry);
        this.failedCounter = Counter.builder("webhook.deliveries.failed")
                .description("Outbound signed webhook delivery attempts that failed")
                .register(meterRegistry);
    }

    @Scheduled(fixedDelayString = "${app.webhook.poll-interval-ms:250}")
    @Transactional
    public int dispatchPendingBatch() {
        List<WebhookDelivery> batch = deliveryRepository.findPendingBatchForUpdate(LocalDateTime.now(), batchSize);
        if (batch.isEmpty()) {
            return 0;
        }
        int delivered = 0;
        for (WebhookDelivery delivery : batch) {
            if (deliverSingle(delivery)) {
                delivered++;
            }
        }
        deliveryRepository.saveAll(batch);
        return delivered;
    }

    private boolean deliverSingle(WebhookDelivery delivery) {
        Optional<WebhookEndpoint> endpointOpt = endpointRepository.findById(delivery.getEndpointId());
        if (endpointOpt.isEmpty() || !endpointOpt.get().isActive()) {
            delivery.setStatus(WebhookDeliveryStatus.FAILED);
            delivery.setLastError("Endpoint missing or inactive");
            return false;
        }
        WebhookEndpoint endpoint = endpointOpt.get();
        int attempt = delivery.getAttemptCount() + 1;
        delivery.setAttemptCount(attempt);

        try {
            String signature = signingService.signHeader(delivery.getPayload(), endpoint.getSigningSecret(), Instant.now());
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(endpoint.getUrl()))
                    .timeout(Duration.ofSeconds(3))
                    .header("Content-Type", "application/json")
                    .header("X-Commerce-Event-Id", delivery.getEventId().toString())
                    .header("X-Commerce-Event-Type", delivery.getEventType())
                    .header("X-Commerce-Signature", signature)
                    .POST(HttpRequest.BodyPublishers.ofString(delivery.getPayload()))
                    .build();

            HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
            delivery.setLastHttpStatus(response.statusCode());

            if (response.statusCode() >= 200 && response.statusCode() < 300) {
                delivery.setStatus(WebhookDeliveryStatus.DELIVERED);
                delivery.setDeliveredAt(LocalDateTime.now());
                delivery.setLastError(null);
                if (endpoint.getConsecutiveFailures() > 0) {
                    endpoint.setConsecutiveFailures(0);
                    endpointRepository.save(endpoint);
                }
                succeededCounter.increment();
                return true;
            }
            handleFailure(delivery, endpoint, attempt, "HTTP " + response.statusCode());
        } catch (Exception ex) {
            if (ex instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            handleFailure(delivery, endpoint, attempt, ex.getClass().getSimpleName() + ": " + ex.getMessage());
        }
        return false;
    }

    private void handleFailure(WebhookDelivery delivery, WebhookEndpoint endpoint, int attempt, String error) {
        failedCounter.increment();
        delivery.setLastError(error);
        if (attempt >= maxAttempts) {
            delivery.setStatus(WebhookDeliveryStatus.FAILED);
            int failures = endpoint.getConsecutiveFailures() + 1;
            endpoint.setConsecutiveFailures(failures);
            if (failures >= AUTO_DISABLE_THRESHOLD) {
                endpoint.setActive(false);
                log.warn("Auto-disabled webhook endpoint {} after {} consecutive failures", endpoint.getId(), failures);
            }
            endpointRepository.save(endpoint);
        } else {
            long backoffMs = Math.min(baseBackoffMs * (1L << Math.min(attempt - 1, 5)), 15_000L);
            delivery.setNextAttemptAt(LocalDateTime.now().plusNanos(backoffMs * 1_000_000L));
        }
    }
}
