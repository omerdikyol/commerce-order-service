package com.commerce.orderservice.saga.consumer;

import com.commerce.orderservice.outbox.service.TraceContextSupport;
import com.commerce.orderservice.saga.event.OrderCreatedEvent;
import com.commerce.orderservice.saga.event.PaymentSucceededEvent;
import com.commerce.orderservice.saga.event.StockReservationFailedEvent;
import com.commerce.orderservice.saga.service.InventorySagaHandler;
import com.commerce.orderservice.saga.service.PaymentCompensationHandler;
import com.commerce.orderservice.saga.service.PaymentSagaHandler;
import com.fasterxml.jackson.databind.ObjectMapper;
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
public class SagaKafkaConsumers {

    private final ObjectMapper objectMapper;
    private final TraceContextSupport traceContextSupport;
    private final PaymentSagaHandler paymentSagaHandler;
    private final InventorySagaHandler inventorySagaHandler;
    private final PaymentCompensationHandler paymentCompensationHandler;

    @KafkaListener(topics = "${app.kafka.topics.order-events:commerce.order.events}", groupId = PaymentSagaHandler.CONSUMER_GROUP)
    public void onOrderEvent(ConsumerRecord<String, String> record) throws Exception {
        String eventType = header(record, "event-type");
        if (!"OrderCreatedEvent".equals(eventType)) {
            return;
        }
        UUID eventId = parseEventId(record);
        String traceparent = header(record, "traceparent");
        OrderCreatedEvent event = objectMapper.readValue(record.value(), OrderCreatedEvent.class);

        traceContextSupport.runInExtractedSpan(
                "saga.payment.authorize",
                traceparent,
                () -> paymentSagaHandler.handleOrderCreated(eventId, event)
        );
    }

    @KafkaListener(topics = "${app.kafka.topics.payment-events:commerce.payment.events}", groupId = InventorySagaHandler.CONSUMER_GROUP)
    public void onPaymentEvent(ConsumerRecord<String, String> record) throws Exception {
        String eventType = header(record, "event-type");
        if (!"PaymentSucceededEvent".equals(eventType)) {
            return;
        }
        UUID eventId = parseEventId(record);
        String traceparent = header(record, "traceparent");
        PaymentSucceededEvent event = objectMapper.readValue(record.value(), PaymentSucceededEvent.class);

        traceContextSupport.runInExtractedSpan(
                "saga.inventory.reserve",
                traceparent,
                () -> inventorySagaHandler.handlePaymentSucceeded(eventId, event)
        );
    }

    @KafkaListener(topics = "${app.kafka.topics.inventory-events:commerce.inventory.events}", groupId = PaymentCompensationHandler.CONSUMER_GROUP)
    public void onInventoryEvent(ConsumerRecord<String, String> record) throws Exception {
        String eventType = header(record, "event-type");
        if (!"StockReservationFailedEvent".equals(eventType)) {
            return;
        }
        UUID eventId = parseEventId(record);
        String traceparent = header(record, "traceparent");
        StockReservationFailedEvent event = objectMapper.readValue(record.value(), StockReservationFailedEvent.class);

        traceContextSupport.runInExtractedSpan(
                "saga.payment.compensate",
                traceparent,
                () -> paymentCompensationHandler.handleStockReservationFailed(eventId, event)
        );
    }

    private UUID parseEventId(ConsumerRecord<String, String> record) {
        String raw = header(record, "event-id");
        if (raw == null || raw.isBlank()) {
            throw new IllegalArgumentException("Missing event-id header on Kafka record key=" + record.key());
        }
        return UUID.fromString(raw);
    }

    private String header(ConsumerRecord<String, String> record, String key) {
        Header header = record.headers().lastHeader(key);
        return header == null ? null : new String(header.value(), StandardCharsets.UTF_8);
    }
}
