package com.commerce.orderservice.integration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.doAnswer;

import com.commerce.orderservice.dto.order.OrderCreateRequest;
import com.commerce.orderservice.dto.order.OrderItemRequest;
import com.commerce.orderservice.dto.order.OrderResponse;
import com.commerce.orderservice.entity.Order;
import com.commerce.orderservice.entity.Product;
import com.commerce.orderservice.entity.User;
import com.commerce.orderservice.entity.enums.OrderStatus;
import com.commerce.orderservice.entity.enums.Role;
import com.commerce.orderservice.ledger.service.LedgerReconciliationService;
import com.commerce.orderservice.ledger.service.LedgerService;
import com.commerce.orderservice.outbox.entity.OutboxEvent;
import com.commerce.orderservice.outbox.entity.OutboxStatus;
import com.commerce.orderservice.outbox.repository.OutboxEventRepository;
import com.commerce.orderservice.repository.OrderRepository;
import com.commerce.orderservice.repository.ProductRepository;
import com.commerce.orderservice.repository.UserRepository;
import com.commerce.orderservice.saga.service.InventorySagaHandler;
import com.commerce.orderservice.service.OrderService;
import com.github.dockerjava.api.DockerClient;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.testcontainers.DockerClientFactory;

@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@TestPropertySource(properties = {
        "app.kafka.topics.order-events=fi.commerce.order.events",
        "app.kafka.topics.payment-events=fi.commerce.payment.events",
        "app.kafka.topics.inventory-events=fi.commerce.inventory.events"
})
class FailureInjectionIntegrationTest extends AbstractIntegrationTest {

    @Autowired
    private OrderService orderService;

    @Autowired
    private LedgerService ledgerService;

    @Autowired
    private LedgerReconciliationService reconciliationService;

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

    @MockitoSpyBean
    private InventorySagaHandler inventorySagaHandler;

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
                .description("Failure injection test product")
                .price(new BigDecimal(price))
                .stockQuantity(stock)
                .build());
    }

    @Test
    void duplicateKafkaDelivery_isDeduplicatedWithZeroDoubleChargeOrStockLoss() throws Exception {
        User user = createTestUser("fi_dup");
        Product product = createTestProduct("Headset", "60.00", 10);
        ledgerService.topUpWallet(user.getId(), new BigDecimal("200.00"), "fi-dup-" + UUID.randomUUID(), "Seed");

        OrderCreateRequest req = new OrderCreateRequest();
        OrderItemRequest item = new OrderItemRequest();
        item.setProductId(product.getId());
        item.setQuantity(2);
        req.setItems(List.of(item));

        OrderResponse created = orderService.createOrder(user.getId(), req, "fi-dup-order-" + UUID.randomUUID());

        await().atMost(Duration.ofSeconds(15)).untilAsserted(() ->
                assertThat(orderRepository.findById(created.id()).orElseThrow().getStatus())
                        .isEqualTo(OrderStatus.CONFIRMED)
        );

        // Replay the exact same OrderCreatedEvent and PaymentSucceededEvent 3x directly to Kafka
        List<OutboxEvent> orderEvents = outboxEventRepository.findByAggregateIdOrderByCreatedAtAsc(String.valueOf(created.id()));
        for (int i = 0; i < 3; i++) {
            for (OutboxEvent event : orderEvents) {
                ProducerRecord<String, String> replay = new ProducerRecord<>(
                        event.getTopic(),
                        event.getAggregateId(),
                        event.getPayload()
                );
                replay.headers().add("event-id", event.getId().toString().getBytes(StandardCharsets.UTF_8));
                replay.headers().add("event-type", event.getEventType().getBytes(StandardCharsets.UTF_8));
                replay.headers().add("aggregate-id", event.getAggregateId().getBytes(StandardCharsets.UTF_8));
                kafkaTemplate.send(replay).get(5, TimeUnit.SECONDS);
            }
        }

        // Give consumers time to receive and ignore all replayed duplicates
        Thread.sleep(1500);

        assertThat(ledgerService.getWallet(user.getId()).balance()).isEqualByComparingTo("80.00");
        assertThat(productRepository.findById(product.getId()).orElseThrow().getStockQuantity()).isEqualTo(8);
        assertThat(reconciliationService.reconcile().balanced()).isTrue();
    }

    @Test
    void crashMidSaga_recoversCleanlyOnRetryWithoutDoubleCharge() {
        User user = createTestUser("fi_crash");
        Product product = createTestProduct("USB-C Dock", "90.00", 5);
        ledgerService.topUpWallet(user.getId(), new BigDecimal("200.00"), "fi-crash-" + UUID.randomUUID(), "Seed");

        OrderCreateRequest req = new OrderCreateRequest();
        OrderItemRequest item = new OrderItemRequest();
        item.setProductId(product.getId());
        item.setQuantity(1);
        req.setItems(List.of(item));

        AtomicInteger attempts = new AtomicInteger(0);
        // Simulate a hard crash on the first inventory-reservation attempt for this user's order
        doAnswer(invocation -> {
            if (attempts.incrementAndGet() == 1) {
                throw new RuntimeException("Simulated crash mid-saga before stock reservation commit");
            }
            return invocation.callRealMethod();
        }).when(inventorySagaHandler).handlePaymentSucceeded(
                any(),
                argThat(evt -> evt != null && user.getId().equals(evt.userId()))
        );

        OrderResponse created = orderService.createOrder(user.getId(), req, "fi-crash-order-" + UUID.randomUUID());

        await().atMost(Duration.ofSeconds(20)).untilAsserted(() ->
                assertThat(orderRepository.findById(created.id()).orElseThrow().getStatus())
                        .isEqualTo(OrderStatus.CONFIRMED)
        );

        assertThat(attempts.get()).isGreaterThanOrEqualTo(2);
        assertThat(ledgerService.getWallet(user.getId()).balance()).isEqualByComparingTo("110.00");
        assertThat(productRepository.findById(product.getId()).orElseThrow().getStockQuantity()).isEqualTo(4);
        assertThat(reconciliationService.reconcile().balanced()).isTrue();
    }

    @Test
    void kafkaBrokerOutage_buffersInOutboxAndRecoversOnceBrokerReturns() {
        User user = createTestUser("fi_broker");
        Product product = createTestProduct("Webcam", "55.00", 5);
        ledgerService.topUpWallet(user.getId(), new BigDecimal("200.00"), "fi-broker-" + UUID.randomUUID(), "Seed");

        DockerClient dockerClient = DockerClientFactory.instance().client();
        String containerId = REDPANDA.getContainerId();

        OrderResponse created;
        dockerClient.pauseContainerCmd(containerId).exec();
        try {
            OrderCreateRequest req = new OrderCreateRequest();
            OrderItemRequest item = new OrderItemRequest();
            item.setProductId(product.getId());
            item.setQuantity(1);
            req.setItems(List.of(item));

            // Order creation must still succeed while Kafka is down because it writes to the DB outbox
            created = orderService.createOrder(user.getId(), req, "fi-broker-order-" + UUID.randomUUID());
            assertThat(created.status()).isEqualTo(OrderStatus.PENDING);

            // Wait until the relay has attempted publishing and recorded at least one retry while paused
            await().atMost(Duration.ofSeconds(12)).untilAsserted(() -> {
                List<OutboxEvent> events = outboxEventRepository.findByAggregateIdOrderByCreatedAtAsc(String.valueOf(created.id()));
                assertThat(events).hasSize(1);
                assertThat(events.getFirst().getStatus()).isEqualTo(OutboxStatus.PENDING);
                assertThat(events.getFirst().getRetryCount()).isGreaterThanOrEqualTo(1);
            });
        } finally {
            dockerClient.unpauseContainerCmd(containerId).exec();
        }

        // Once Redpanda is unpaused, the outbox relay flushes and the saga completes end-to-end
        await().atMost(Duration.ofSeconds(25)).untilAsserted(() -> {
            Order updated = orderRepository.findById(created.id()).orElseThrow();
            assertThat(updated.getStatus()).isEqualTo(OrderStatus.CONFIRMED);
        });

        assertThat(ledgerService.getWallet(user.getId()).balance()).isEqualByComparingTo("145.00");
        assertThat(productRepository.findById(product.getId()).orElseThrow().getStockQuantity()).isEqualTo(4);
        assertThat(reconciliationService.reconcile().balanced()).isTrue();
    }
}
