package com.commerce.orderservice.outbox.controller;

import com.commerce.orderservice.exception.ConflictException;
import com.commerce.orderservice.exception.ResourceNotFoundException;
import com.commerce.orderservice.outbox.entity.OutboxEvent;
import com.commerce.orderservice.outbox.entity.OutboxStatus;
import com.commerce.orderservice.outbox.repository.OutboxEventRepository;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/admin/outbox")
@RequiredArgsConstructor
@Tag(name = "Outbox Admin", description = "Inspect and replay dead-lettered transactional outbox events")
@SecurityRequirement(name = "bearerAuth")
public class AdminOutboxController {

    private final OutboxEventRepository outboxEventRepository;

    @GetMapping("/stats")
    @Operation(summary = "Get counts of pending, published, and dead-letter outbox events")
    public ResponseEntity<Map<String, Long>> stats() {
        return ResponseEntity.ok(Map.of(
                "pending", outboxEventRepository.countByStatus(OutboxStatus.PENDING),
                "published", outboxEventRepository.countByStatus(OutboxStatus.PUBLISHED),
                "deadLetter", outboxEventRepository.countByStatus(OutboxStatus.DEAD_LETTER)
        ));
    }

    @GetMapping("/dead-letter")
    @Operation(summary = "List all dead-lettered outbox events awaiting operator replay")
    public ResponseEntity<List<OutboxEvent>> listDeadLetter() {
        return ResponseEntity.ok(outboxEventRepository.findByStatusOrderByCreatedAtAsc(OutboxStatus.DEAD_LETTER));
    }

    @PostMapping("/{eventId}/replay")
    @Transactional
    @Operation(summary = "Reset a dead-letter outbox event back to PENDING for immediate relay")
    public ResponseEntity<OutboxEvent> replay(@PathVariable UUID eventId) {
        OutboxEvent event = outboxEventRepository.findById(eventId)
                .orElseThrow(() -> new ResourceNotFoundException("Outbox event not found: " + eventId));
        if (event.getStatus() != OutboxStatus.DEAD_LETTER) {
            throw new ConflictException("Only DEAD_LETTER outbox events can be replayed (current: " + event.getStatus() + ")");
        }
        event.setStatus(OutboxStatus.PENDING);
        event.setRetryCount(0);
        event.setNextAttemptAt(LocalDateTime.now());
        event.setLastError(null);
        return ResponseEntity.ok(outboxEventRepository.save(event));
    }
}
