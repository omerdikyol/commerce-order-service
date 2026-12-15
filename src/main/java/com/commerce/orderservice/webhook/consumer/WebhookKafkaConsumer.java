package com.commerce.orderservice.webhook.consumer;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.commerce.orderservice.webhook.service.WebhookService;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.common.header.Header;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

@Slf4j
@Component
@RequiredArgsConstructor
@ConditionalOnProperty(name = "app.kafka.enabled", havingValue = "true", matchIfMissing = true)
public class WebhookKafkaConsumer {

    private final ObjectMapper objectMapper;
    private final WebhookService webhookService;

    @KafkaListener(
            topics = {
                    "${app.kafka.topics.payment-events:commerce.payment.events}",
                    "${app.kafka.topics.inventory-events:commerce.inventory.events}"
            },
            groupId = "webhook-dispatcher"
    )
    public void onDomainEvent(ConsumerRecord<String, String> record) throws Exception {
        String eventType = header(record, "event-type");
        String eventIdRaw = header(record, "event-id");
        if (eventType == null || eventIdRaw == null) {
            return;
        }
        JsonNode root = objectMapper.readTree(record.value());
        JsonNode userIdNode = root.get("userId");
        if (userIdNode == null || !userIdNode.isNumber()) {
            return;
        }
        long userId = userIdNode.asLong();
        UUID eventId = UUID.fromString(eventIdRaw);
        int enqueued = webhookService.enqueueForUser(userId, eventId, eventType, record.value());
        if (enqueued > 0) {
            log.debug("Enqueued {} webhook delivery(s) for user={} eventType={}", enqueued, userId, eventType);
        }
    }

    private String header(ConsumerRecord<String, String> record, String key) {
        Header h = record.headers().lastHeader(key);
        return h == null ? null : new String(h.value(), StandardCharsets.UTF_8);
    }
}
