package com.commerce.orderservice.saga.service;

import com.commerce.orderservice.entity.Order;
import com.commerce.orderservice.entity.enums.OrderStatus;
import com.commerce.orderservice.ledger.entity.LedgerTransaction;
import com.commerce.orderservice.ledger.service.LedgerService;
import com.commerce.orderservice.outbox.service.OutboxService;
import com.commerce.orderservice.payment.service.PaymentService;
import com.commerce.orderservice.repository.OrderRepository;
import com.commerce.orderservice.saga.config.KafkaTopicsConfig;
import com.commerce.orderservice.saga.event.PaymentRefundedEvent;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Slf4j
@Service
public class SagaRecoveryJob {

    private final OrderRepository orderRepository;
    private final LedgerService ledgerService;
    private final PaymentService paymentService;
    private final OutboxService outboxService;
    private final KafkaTopicsConfig topics;
    private final Duration stuckTimeout;
    private final Duration paidHoldTimeout;
    private final Counter recoveredCounter;
    private final Counter expiredHoldCounter;

    public SagaRecoveryJob(
            OrderRepository orderRepository,
            LedgerService ledgerService,
            PaymentService paymentService,
            OutboxService outboxService,
            KafkaTopicsConfig topics,
            MeterRegistry meterRegistry,
            @Value("${app.saga.stuck-timeout-seconds:60}") long stuckTimeoutSeconds,
            @Value("${app.saga.paid-hold-timeout-seconds:300}") long paidHoldTimeoutSeconds
    ) {
        this.orderRepository = orderRepository;
        this.ledgerService = ledgerService;
        this.paymentService = paymentService;
        this.outboxService = outboxService;
        this.topics = topics;
        this.stuckTimeout = Duration.ofSeconds(stuckTimeoutSeconds);
        this.paidHoldTimeout = Duration.ofSeconds(paidHoldTimeoutSeconds);
        this.recoveredCounter = Counter.builder("saga.stuck.recovered")
                .description("Stuck COMPENSATING sagas recovered by the sweep job")
                .register(meterRegistry);
        this.expiredHoldCounter = Counter.builder("saga.hold.expired")
                .description("Stale PAID escrow holds expired and voided by the sweep job")
                .register(meterRegistry);
    }

    @Scheduled(fixedDelayString = "${app.saga.recovery-interval-ms:30000}")
    public void scheduledSweep() {
        int recovered = recoverStuckCompensatingOrders(stuckTimeout);
        int expired = expireStalePaidHolds(paidHoldTimeout);
        if (recovered > 0 || expired > 0) {
            log.warn("SagaRecoveryJob recovered {} stuck COMPENSATING and expired {} stale PAID holds", recovered, expired);
        }
    }

    @Transactional
    public int expireStalePaidHolds(Duration timeout) {
        LocalDateTime cutoff = LocalDateTime.now().minus(timeout);
        List<Order> stalePaid = orderRepository.findByStatusAndUpdatedAtBefore(OrderStatus.PAID, cutoff);
        int expired = 0;

        for (Order order : stalePaid) {
            Long userId = order.getUser().getId();
            LedgerTransaction refundTx = ledgerService.refundOrderPayment(userId, order.getId(), order.getTotalAmount());
            paymentService.recordVoid(order.getId(), "Escrow hold expired before inventory confirmation");
            order.setStatus(OrderStatus.CANCELLED);
            order.setFailureReason("HOLD_EXPIRED");
            orderRepository.save(order);

            outboxService.enqueue(
                    "PAYMENT",
                    String.valueOf(order.getId()),
                    topics.getPaymentEvents(),
                    "PaymentRefundedEvent",
                    new PaymentRefundedEvent(order.getId(), userId, order.getTotalAmount(), refundTx.getId())
            );
            expired++;
            expiredHoldCounter.increment();
            log.warn("Expired stale PAID hold for order {} via idempotent ledger refund tx {}", order.getId(), refundTx.getId());
        }
        return expired;
    }

    @Transactional
    public int recoverStuckCompensatingOrders(Duration timeout) {
        LocalDateTime cutoff = LocalDateTime.now().minus(timeout);
        List<Order> stuckOrders = orderRepository.findByStatusAndUpdatedAtBefore(OrderStatus.COMPENSATING, cutoff);
        int recovered = 0;

        for (Order order : stuckOrders) {
            Long userId = order.getUser().getId();
            // Idempotency key "order-refund:<orderId>" makes this safe even if a Kafka consumer races
            LedgerTransaction refundTx = ledgerService.refundOrderPayment(userId, order.getId(), order.getTotalAmount());
            paymentService.recordVoid(order.getId(), "Recovered stuck compensation saga");
            order.setStatus(OrderStatus.CANCELLED);
            orderRepository.save(order);

            outboxService.enqueue(
                    "PAYMENT",
                    String.valueOf(order.getId()),
                    topics.getPaymentEvents(),
                    "PaymentRefundedEvent",
                    new PaymentRefundedEvent(order.getId(), userId, order.getTotalAmount(), refundTx.getId())
            );
            recovered++;
            recoveredCounter.increment();
            log.warn("Recovered stuck COMPENSATING order {} via idempotent ledger refund tx {}", order.getId(), refundTx.getId());
        }
        return recovered;
    }
}
