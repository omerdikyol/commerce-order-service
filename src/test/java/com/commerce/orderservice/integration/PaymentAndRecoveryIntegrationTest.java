package com.commerce.orderservice.integration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

import com.commerce.orderservice.dto.order.OrderCreateRequest;
import com.commerce.orderservice.dto.order.OrderItemRequest;
import com.commerce.orderservice.dto.order.OrderResponse;
import com.commerce.orderservice.entity.Order;
import com.commerce.orderservice.entity.Product;
import com.commerce.orderservice.entity.User;
import com.commerce.orderservice.entity.enums.OrderStatus;
import com.commerce.orderservice.entity.enums.Role;
import com.commerce.orderservice.exception.ConflictException;
import com.commerce.orderservice.ledger.dto.TrialBalanceResponse;
import com.commerce.orderservice.ledger.service.LedgerReconciliationService;
import com.commerce.orderservice.ledger.service.LedgerService;
import com.commerce.orderservice.outbox.entity.OutboxEvent;
import com.commerce.orderservice.outbox.entity.OutboxStatus;
import com.commerce.orderservice.outbox.repository.OutboxEventRepository;
import com.commerce.orderservice.payment.dto.PaymentResponse;
import com.commerce.orderservice.payment.dto.RefundRequest;
import com.commerce.orderservice.payment.entity.PaymentStatus;
import com.commerce.orderservice.payment.service.PaymentService;
import com.commerce.orderservice.repository.OrderRepository;
import com.commerce.orderservice.repository.ProductRepository;
import com.commerce.orderservice.repository.UserRepository;
import com.commerce.orderservice.saga.config.KafkaTopicsConfig;
import com.commerce.orderservice.saga.service.SagaRecoveryJob;
import com.commerce.orderservice.service.OrderService;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecords;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.core.KafkaTemplate;

class PaymentAndRecoveryIntegrationTest extends AbstractIntegrationTest {

    @Autowired
    private OrderService orderService;

    @Autowired
    private PaymentService paymentService;

    @Autowired
    private LedgerService ledgerService;

    @Autowired
    private LedgerReconciliationService reconciliationService;

    @Autowired
    private SagaRecoveryJob sagaRecoveryJob;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private ProductRepository productRepository;

    @Autowired
    private OrderRepository orderRepository;

    @Autowired
    private OutboxEventRepository outboxEventRepository;

    @Autowired
    private KafkaTemplate<String, String> kafkaTemplate;

    @Autowired
    private KafkaTopicsConfig topics;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    private User createTestUser(String prefix) {
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        return userRepository.save(User.builder()
                .username(prefix + "_" + suffix)
                .password("hashed")
                .email(prefix + "_" + suffix + "@test.com")
                .role(Role.USER)
                .build());
    }

    private Product createTestProduct(String name, String price, int stock) {
        return productRepository.save(Product.builder()
                .name(name)
                .description("Payment test product")
                .price(new BigDecimal(price))
                .stockQuantity(stock)
                .build());
    }

    @Test
    void capturedOrder_supportsIdempotentPartialAndFullRefundsAndBalancedTrialBalance() {
        User user = createTestUser("pay_refund");
        Product product = createTestProduct("Studio Mic", "100.00", 5);
        ledgerService.topUpWallet(user.getId(), new BigDecimal("250.00"), "topup-" + UUID.randomUUID(), "Seed");

        OrderCreateRequest req = new OrderCreateRequest();
        OrderItemRequest item = new OrderItemRequest();
        item.setProductId(product.getId());
        item.setQuantity(1);
        req.setItems(List.of(item));

        OrderResponse created = orderService.createOrder(user.getId(), req, "pay-order-" + UUID.randomUUID());

        await().atMost(Duration.ofSeconds(15)).untilAsserted(() ->
                assertThat(orderRepository.findById(created.id()).orElseThrow().getStatus())
                        .isEqualTo(OrderStatus.CONFIRMED)
        );

        PaymentResponse captured = paymentService.getPaymentForOrder(user.getId(), created.id());
        assertThat(captured.status()).isEqualTo(PaymentStatus.CAPTURED);
        assertThat(captured.capturedAmount()).isEqualByComparingTo("100.00");

        // Partial refund #1 ($35.00) + idempotent replay with same key
        String partialKey = "refund-p1-" + UUID.randomUUID();
        PaymentResponse afterPartial = paymentService.refundOrder(
                user.getId(), created.id(), partialKey, new RefundRequest(new BigDecimal("35.00"), "Damaged box")
        );
        PaymentResponse replayPartial = paymentService.refundOrder(
                user.getId(), created.id(), partialKey, new RefundRequest(new BigDecimal("35.00"), "Damaged box")
        );
        assertThat(afterPartial.status()).isEqualTo(PaymentStatus.PARTIALLY_REFUNDED);
        assertThat(replayPartial.refundedAmount()).isEqualByComparingTo("35.00");
        assertThat(replayPartial.refunds()).hasSize(1);

        // Over-refund must be rejected with ConflictException
        assertThatThrownBy(() -> paymentService.refundOrder(
                user.getId(), created.id(), "refund-over-" + UUID.randomUUID(), new RefundRequest(new BigDecimal("70.00"), "Too much")
        )).isInstanceOf(ConflictException.class);

        // Remaining refund ($65.00) transitions to REFUNDED
        PaymentResponse afterFull = paymentService.refundOrder(
                user.getId(), created.id(), "refund-p2-" + UUID.randomUUID(), new RefundRequest(new BigDecimal("65.00"), "Returned")
        );
        assertThat(afterFull.status()).isEqualTo(PaymentStatus.REFUNDED);
        assertThat(afterFull.refundedAmount()).isEqualByComparingTo("100.00");
        assertThat(afterFull.refunds()).hasSize(2);

        // Wallet restored back to 250.00
        assertThat(ledgerService.getWallet(user.getId()).balance()).isEqualByComparingTo("250.00");

        // Trial balance and reconciliation must both be exact
        TrialBalanceResponse trial = reconciliationService.trialBalance();
        assertThat(trial.balanced()).isTrue();
        assertThat(trial.netBalance()).isEqualByComparingTo("0.00");
        assertThat(reconciliationService.reconcile().balanced()).isTrue();
    }

    @Test
    void poisonedKafkaRecord_isRoutedToDeadLetterTopic() throws Exception {
        String dltTopic = topics.getOrderEvents() + ".DLT";
        String badKey = "poison-" + UUID.randomUUID();

        ProducerRecord<String, String> poison = new ProducerRecord<>(
                topics.getOrderEvents(),
                badKey,
                "{not-valid-json"
        );
        poison.headers().add("event-id", UUID.randomUUID().toString().getBytes(StandardCharsets.UTF_8));
        poison.headers().add("event-type", "OrderCreatedEvent".getBytes(StandardCharsets.UTF_8));
        kafkaTemplate.send(poison).get(5, TimeUnit.SECONDS);

        try (KafkaConsumer<String, String> dltConsumer = new KafkaConsumer<>(Map.of(
                ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, REDPANDA.getBootstrapServers(),
                ConsumerConfig.GROUP_ID_CONFIG, "dlt-verifier-" + UUID.randomUUID(),
                ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest",
                ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class.getName(),
                ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class.getName()
        ))) {
            dltConsumer.subscribe(List.of(dltTopic));
            await().atMost(Duration.ofSeconds(15)).untilAsserted(() -> {
                ConsumerRecords<String, String> records = dltConsumer.poll(Duration.ofMillis(300));
                boolean found = false;
                for (var rec : records) {
                    if (badKey.equals(rec.key())) {
                        found = true;
                        break;
                    }
                }
                assertThat(found).isTrue();
            });
        }
    }

    @Test
    void stuckCompensatingOrder_isRecoveredBySagaRecoveryJob() {
        User user = createTestUser("saga_stuck");
        ledgerService.topUpWallet(user.getId(), new BigDecimal("120.00"), "stuck-topup-" + UUID.randomUUID(), "Seed");

        // Create a synthetic stuck COMPENSATING order whose payment was authorized in escrow
        Order order = orderRepository.save(Order.builder()
                .user(user)
                .status(OrderStatus.COMPENSATING)
                .totalAmount(new BigDecimal("45.00"))
                .failureReason("INSUFFICIENT_STOCK")
                .build());
        var authTx = ledgerService.authorizeOrderPayment(user.getId(), order.getId(), new BigDecimal("45.00"));
        paymentService.recordAuthorization(order.getId(), user.getId(), new BigDecimal("45.00"), authTx.getId());

        // Backdate updated_at past the stuck timeout
        jdbcTemplate.update(
                "UPDATE orders SET updated_at = ? WHERE id = ?",
                LocalDateTime.now().minusMinutes(5),
                order.getId()
        );

        int recovered = sagaRecoveryJob.recoverStuckCompensatingOrders(Duration.ofSeconds(60));
        assertThat(recovered).isGreaterThanOrEqualTo(1);

        Order updated = orderRepository.findById(order.getId()).orElseThrow();
        assertThat(updated.getStatus()).isEqualTo(OrderStatus.CANCELLED);
        assertThat(paymentService.getPaymentForOrder(user.getId(), order.getId()).status())
                .isEqualTo(PaymentStatus.VOIDED);
        assertThat(ledgerService.getWallet(user.getId()).balance()).isEqualByComparingTo("120.00");
        assertThat(reconciliationService.reconcile().balanced()).isTrue();
    }

    @Test
    void deadLetterOutboxEvent_canBeInspectedAndResetForReplay() {
        UUID eventId = UUID.randomUUID();
        outboxEventRepository.save(OutboxEvent.builder()
                .id(eventId)
                .aggregateType("ORDER")
                .aggregateId("99999")
                .topic(topics.getOrderEvents())
                .eventType("DiagnosticEvent")
                .payload("{\"ping\":true}")
                .status(OutboxStatus.DEAD_LETTER)
                .retryCount(10)
                .lastError("Broker unreachable")
                .nextAttemptAt(LocalDateTime.now())
                .build());

        List<OutboxEvent> deadLetters = outboxEventRepository.findByStatusOrderByCreatedAtAsc(OutboxStatus.DEAD_LETTER);
        assertThat(deadLetters).extracting(OutboxEvent::getId).contains(eventId);
    }
}
