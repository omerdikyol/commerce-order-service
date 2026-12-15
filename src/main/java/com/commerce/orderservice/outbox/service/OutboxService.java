package com.commerce.orderservice.outbox.service;

import com.commerce.orderservice.outbox.entity.OutboxEvent;
import com.commerce.orderservice.outbox.entity.OutboxStatus;
import com.commerce.orderservice.outbox.repository.OutboxEventRepository;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.LocalDateTime;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class OutboxService {

    private final OutboxEventRepository outboxEventRepository;
    private final ObjectMapper objectMapper;
    private final TraceContextSupport traceContextSupport;

    @Transactional(propagation = Propagation.MANDATORY)
    public OutboxEvent enqueue(
            String aggregateType,
            String aggregateId,
            String topic,
            String eventType,
            Object payloadObject
    ) {
        String payload;
        try {
            payload = objectMapper.writeValueAsString(payloadObject);
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("Failed to serialize outbox payload for " + eventType, ex);
        }

        LocalDateTime now = LocalDateTime.now();
        OutboxEvent event = OutboxEvent.builder()
                .id(UUID.randomUUID())
                .aggregateType(aggregateType)
                .aggregateId(aggregateId)
                .topic(topic)
                .eventType(eventType)
                .payload(payload)
                .traceparent(traceContextSupport.currentTraceparent())
                .status(OutboxStatus.PENDING)
                .retryCount(0)
                .nextAttemptAt(now)
                .createdAt(now)
                .build();

        return outboxEventRepository.save(event);
    }
}
