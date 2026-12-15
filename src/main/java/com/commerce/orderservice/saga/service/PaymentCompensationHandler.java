package com.commerce.orderservice.saga.service;

import com.commerce.orderservice.entity.Order;
import com.commerce.orderservice.entity.enums.OrderStatus;
import com.commerce.orderservice.ledger.entity.LedgerTransaction;
import com.commerce.orderservice.ledger.service.LedgerService;
import com.commerce.orderservice.outbox.service.IdempotentEventService;
import com.commerce.orderservice.outbox.service.OutboxService;
import com.commerce.orderservice.payment.service.PaymentService;
import com.commerce.orderservice.repository.OrderRepository;
import com.commerce.orderservice.saga.config.KafkaTopicsConfig;
import com.commerce.orderservice.saga.event.PaymentRefundedEvent;
import com.commerce.orderservice.saga.event.StockReservationFailedEvent;
import java.util.Optional;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Slf4j
@Service
@RequiredArgsConstructor
public class PaymentCompensationHandler {

    public static final String CONSUMER_GROUP = "payment-compensation-service";

    private final IdempotentEventService idempotentEventService;
    private final OrderRepository orderRepository;
    private final LedgerService ledgerService;
    private final PaymentService paymentService;
    private final OutboxService outboxService;
    private final KafkaTopicsConfig topics;

    @Transactional
    public void handleStockReservationFailed(UUID eventId, StockReservationFailedEvent event) {
        if (!idempotentEventService.tryMarkProcessed(eventId, CONSUMER_GROUP)) {
            log.info("Skipping duplicate StockReservationFailedEvent {} for order {}", eventId, event.orderId());
            return;
        }

        Optional<Order> orderOpt = orderRepository.findById(event.orderId());
        if (orderOpt.isEmpty()) {
            log.warn("Order {} not found for StockReservationFailedEvent {}", event.orderId(), eventId);
            return;
        }

        Order order = orderOpt.get();
        if (order.getStatus() != OrderStatus.COMPENSATING) {
            log.info("Order {} already in status {}, ignoring StockReservationFailedEvent", order.getId(), order.getStatus());
            return;
        }

        LedgerTransaction refundTx = ledgerService.refundOrderPayment(
                event.userId(),
                event.orderId(),
                event.totalAmount()
        );
        paymentService.recordVoid(order.getId(), event.reason());
        order.setStatus(OrderStatus.CANCELLED);
        orderRepository.save(order);

        outboxService.enqueue(
                "PAYMENT",
                String.valueOf(order.getId()),
                topics.getPaymentEvents(),
                "PaymentRefundedEvent",
                new PaymentRefundedEvent(order.getId(), event.userId(), event.totalAmount(), refundTx.getId())
        );
        log.info("Compensating refund completed for order {} (ledger tx {})", order.getId(), refundTx.getId());
    }
}
