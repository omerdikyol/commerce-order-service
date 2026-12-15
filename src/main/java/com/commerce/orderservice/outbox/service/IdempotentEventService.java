package com.commerce.orderservice.outbox.service;

import com.commerce.orderservice.outbox.repository.ProcessedEventRepository;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class IdempotentEventService {

    private final ProcessedEventRepository processedEventRepository;

    @Transactional(propagation = Propagation.MANDATORY)
    public boolean tryMarkProcessed(UUID eventId, String consumerGroup) {
        int inserted = processedEventRepository.insertIfAbsent(eventId, consumerGroup);
        return inserted > 0;
    }
}
