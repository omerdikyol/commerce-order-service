package com.commerce.orderservice.saga.service;

import com.commerce.orderservice.entity.Order;
import com.commerce.orderservice.entity.enums.OrderStatus;
import com.commerce.orderservice.exception.InsufficientFundsException;
import com.commerce.orderservice.ledger.entity.LedgerTransaction;
import com.commerce.orderservice.ledger.service.LedgerService;
import com.commerce.orderservice.outbox.service.IdempotentEventService;
import com.commerce.orderservice.outbox.service.OutboxService;
import com.commerce.orderservice.payment.service.PaymentService;
import com.commerce.orderservice.repository.OrderRepository;
import com.commerce.orderservice.saga.config.KafkaTopicsConfig;
import com.commerce.orderservice.saga.event.OrderCreatedEvent;
import com.commerce.orderservice.saga.event.PaymentFailedEvent;
import com.commerce.orderservice.saga.event.PaymentSucceededEvent;
import java.util.Optional;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Slf4j
@Service
@RequiredArgsConstructor
public class PaymentSagaHandler {

    public static final String CONSUMER_GROUP = "payment-service";

    private final IdempotentEventService idempotentEventService;
    private final OrderRepository orderRepository;
    private final LedgerService ledgerService;
    private final PaymentService paymentService;
    private final OutboxService outboxService;
    private final KafkaTopicsConfig topics;

    @Transactional
    public void handleOrderCreated(UUID eventId, OrderCreatedEvent event) {
        if (!idempotentEventService.tryMarkProcessed(eventId, CONSUMER_GROUP)) {
            log.info("Skipping duplicate OrderCreatedEvent {} for order {}", eventId, event.orderId());
            return;
        }

        Optional<Order> orderOpt = orderRepository.findById(event.orderId());
        if (orderOpt.isEmpty()) {
            log.warn("Order {} not found for OrderCreatedEvent {}", event.orderId(), eventId);
            return;
        }

        Order order = orderOpt.get();
        if (order.getStatus() != OrderStatus.PENDING) {
            log.info("Order {} already in status {}, ignoring OrderCreatedEvent", order.getId(), order.getStatus());
            return;
        }

        try {
            LedgerTransaction tx = ledgerService.authorizeOrderPayment(
                    event.userId(),
                    event.orderId(),
                    event.totalAmount()
            );
            paymentService.recordAuthorization(order.getId(), event.userId(), event.totalAmount(), tx.getId());
            order.setStatus(OrderStatus.PAID);
            orderRepository.save(order);

            outboxService.enqueue(
                    "PAYMENT",
                    String.valueOf(order.getId()),
                    topics.getPaymentEvents(),
                    "PaymentSucceededEvent",
                    new PaymentSucceededEvent(order.getId(), event.userId(), event.totalAmount(), tx.getId())
            );
            log.info("Payment authorized for order {} (ledger tx {})", order.getId(), tx.getId());
        } catch (InsufficientFundsException ex) {
            paymentService.recordAuthorizationFailure(order.getId(), event.userId(), event.totalAmount(), ex.getMessage());
            order.setStatus(OrderStatus.CANCELLED);
            order.setFailureReason("INSUFFICIENT_FUNDS");
            orderRepository.save(order);

            outboxService.enqueue(
                    "PAYMENT",
                    String.valueOf(order.getId()),
                    topics.getPaymentEvents(),
                    "PaymentFailedEvent",
                    new PaymentFailedEvent(order.getId(), event.userId(), ex.getMessage())
            );
            log.info("Payment failed for order {}: {}", order.getId(), ex.getMessage());
        }
    }
}
