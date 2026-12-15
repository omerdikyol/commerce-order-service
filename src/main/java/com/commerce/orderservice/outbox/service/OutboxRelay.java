package com.commerce.orderservice.outbox.service;

import com.commerce.orderservice.outbox.entity.OutboxEvent;
import com.commerce.orderservice.outbox.entity.OutboxStatus;
import com.commerce.orderservice.outbox.repository.OutboxEventRepository;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import lombok.extern.slf4j.Slf4j;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Slf4j
@Service
@ConditionalOnProperty(name = "app.outbox.relay-enabled", havingValue = "true", matchIfMissing = true)
public class OutboxRelay {

    private final OutboxEventRepository outboxEventRepository;
    private final KafkaTemplate<String, String> kafkaTemplate;
    private final TraceContextSupport traceContextSupport;
    private final int batchSize;
    private final int maxRetries;
    private final long sendTimeoutMs;
    private final long baseBackoffMs;
    private final Counter publishedCounter;
    private final Counter failedCounter;
    private final Counter deadLetterCounter;
    private final AtomicLong pendingGauge = new AtomicLong(0);

    public OutboxRelay(
            OutboxEventRepository outboxEventRepository,
            KafkaTemplate<String, String> kafkaTemplate,
            TraceContextSupport traceContextSupport,
            MeterRegistry meterRegistry,
            @Value("${app.outbox.batch-size:50}") int batchSize,
            @Value("${app.outbox.max-retries:10}") int maxRetries,
            @Value("${app.outbox.send-timeout-ms:3000}") long sendTimeoutMs,
            @Value("${app.outbox.base-backoff-ms:500}") long baseBackoffMs
    ) {
        this.outboxEventRepository = outboxEventRepository;
        this.kafkaTemplate = kafkaTemplate;
        this.traceContextSupport = traceContextSupport;
        this.batchSize = batchSize;
        this.maxRetries = maxRetries;
        this.sendTimeoutMs = sendTimeoutMs;
        this.baseBackoffMs = baseBackoffMs;
        this.publishedCounter = Counter.builder("outbox.events.published")
                .description("Outbox events successfully published to Kafka")
                .register(meterRegistry);
        this.failedCounter = Counter.builder("outbox.events.failed")
                .description("Outbox event publish attempts that failed")
                .register(meterRegistry);
        this.deadLetterCounter = Counter.builder("outbox.events.dead_letter")
                .description("Outbox events moved to DEAD_LETTER after exhausting retries")
                .register(meterRegistry);
        meterRegistry.gauge("outbox.events.pending", pendingGauge);
    }

    @Scheduled(fixedDelayString = "${app.outbox.poll-interval-ms:200}")
    @Transactional
    public int relayPendingBatch() {
        List<OutboxEvent> batch = outboxEventRepository.findPendingBatchForUpdate(LocalDateTime.now(), batchSize);
        if (batch.isEmpty()) {
            pendingGauge.set(0);
            return 0;
        }

        int published = 0;
        for (OutboxEvent event : batch) {
            boolean ok = traceContextSupport.runInExtractedSpan(
                    "outbox.publish " + event.getEventType(),
                    event.getTraceparent(),
                    () -> publishSingle(event)
            );
            if (ok) {
                published++;
            }
        }

        outboxEventRepository.saveAll(batch);
        pendingGauge.set(outboxEventRepository.countByStatus(OutboxStatus.PENDING));
        return published;
    }

    private boolean publishSingle(OutboxEvent event) {
        try {
            ProducerRecord<String, String> record = new ProducerRecord<>(
                    event.getTopic(),
                    event.getAggregateId(),
                    event.getPayload()
            );
            record.headers().add("event-id", event.getId().toString().getBytes(StandardCharsets.UTF_8));
            record.headers().add("event-type", event.getEventType().getBytes(StandardCharsets.UTF_8));
            record.headers().add("aggregate-id", event.getAggregateId().getBytes(StandardCharsets.UTF_8));
            if (event.getTraceparent() != null && !event.getTraceparent().isBlank()) {
                record.headers().add("traceparent", event.getTraceparent().getBytes(StandardCharsets.UTF_8));
            }

            kafkaTemplate.send(record).get(sendTimeoutMs, TimeUnit.MILLISECONDS);
            event.setStatus(OutboxStatus.PUBLISHED);
            event.setPublishedAt(LocalDateTime.now());
            event.setLastError(null);
            publishedCounter.increment();
            return true;
        } catch (Exception ex) {
            if (ex instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            int nextRetries = event.getRetryCount() + 1;
            event.setRetryCount(nextRetries);
            event.setLastError(ex.getClass().getSimpleName() + ": " + ex.getMessage());
            failedCounter.increment();

            if (nextRetries >= maxRetries) {
                event.setStatus(OutboxStatus.DEAD_LETTER);
                deadLetterCounter.increment();
                log.error("Outbox event {} moved to DEAD_LETTER after {} attempts", event.getId(), nextRetries, ex);
            } else {
                long backoffMs = Math.min(baseBackoffMs * (1L << Math.min(nextRetries - 1, 6)), 15_000L);
                event.setNextAttemptAt(LocalDateTime.now().plusNanos(backoffMs * 1_000_000L));
                log.warn(
                        "Failed to publish outbox event {} (attempt {}/{}), retrying in {}ms: {}",
                        event.getId(),
                        nextRetries,
                        maxRetries,
                        backoffMs,
                        ex.getMessage()
                );
            }
            return false;
        }
    }
}
