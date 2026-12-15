package com.commerce.orderservice.integration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.commerce.orderservice.dto.order.OrderCreateRequest;
import com.commerce.orderservice.dto.order.OrderItemRequest;
import com.commerce.orderservice.dto.order.OrderResponse;
import com.commerce.orderservice.entity.Order;
import com.commerce.orderservice.entity.Product;
import com.commerce.orderservice.entity.User;
import com.commerce.orderservice.entity.enums.OrderStatus;
import com.commerce.orderservice.entity.enums.Role;
import com.commerce.orderservice.ledger.dto.ReconciliationReportResponse;
import com.commerce.orderservice.ledger.service.LedgerReconciliationService;
import com.commerce.orderservice.ledger.service.LedgerService;
import com.commerce.orderservice.outbox.entity.OutboxEvent;
import com.commerce.orderservice.outbox.entity.OutboxStatus;
import com.commerce.orderservice.outbox.repository.OutboxEventRepository;
import com.commerce.orderservice.repository.OrderRepository;
import com.commerce.orderservice.repository.ProductRepository;
import com.commerce.orderservice.repository.UserRepository;
import com.commerce.orderservice.service.OrderService;
import java.math.BigDecimal;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

class OrderSagaIntegrationTest extends AbstractIntegrationTest {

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
                .description("Test product")
                .price(new BigDecimal(price))
                .stockQuantity(stock)
                .build());
    }

    @Test
    void happyPathSaga_authorizesPaymentReservesStockAndSettlesRevenue() {
        User user = createTestUser("saga_ok");
        Product product = createTestProduct("Mechanical Keyboard", "75.00", 5);
        ledgerService.topUpWallet(user.getId(), new BigDecimal("200.00"), "topup-" + UUID.randomUUID(), "Seed");
        BigDecimal revenueBefore = ledgerService.getAccountBalance(LedgerService.MERCHANT_REVENUE_CODE);

        OrderCreateRequest request = new OrderCreateRequest();
        OrderItemRequest item = new OrderItemRequest();
        item.setProductId(product.getId());
        item.setQuantity(2);
        request.setItems(List.of(item));

        OrderResponse created = orderService.createOrder(user.getId(), request, "order-ok-" + UUID.randomUUID());
        assertThat(created.status()).isEqualTo(OrderStatus.PENDING);

        await().atMost(Duration.ofSeconds(15)).untilAsserted(() -> {
            Order updated = orderRepository.findById(created.id()).orElseThrow();
            assertThat(updated.getStatus()).isEqualTo(OrderStatus.CONFIRMED);
        });

        assertThat(ledgerService.getWallet(user.getId()).balance()).isEqualByComparingTo("50.00");
        assertThat(ledgerService.getAccountBalance(LedgerService.MERCHANT_REVENUE_CODE))
                .isEqualByComparingTo(revenueBefore.add(new BigDecimal("150.00")));
        assertThat(productRepository.findById(product.getId()).orElseThrow().getStockQuantity()).isEqualTo(3);

        await().atMost(Duration.ofSeconds(10)).untilAsserted(() -> {
            List<OutboxEvent> events = outboxEventRepository.findByAggregateIdOrderByCreatedAtAsc(String.valueOf(created.id()));
            assertThat(events).extracting(OutboxEvent::getEventType)
                    .contains("OrderCreatedEvent", "PaymentSucceededEvent", "StockReservedEvent");
            assertThat(events).allMatch(e -> e.getStatus() == OutboxStatus.PUBLISHED);
        });

        ReconciliationReportResponse report = reconciliationService.reconcile();
        assertThat(report.balanced()).isTrue();
    }

    @Test
    void insufficientFunds_cancelsOrderWithoutTouchingStock() {
        User user = createTestUser("saga_nofunds");
        Product product = createTestProduct("Monitor", "300.00", 4);
        ledgerService.topUpWallet(user.getId(), new BigDecimal("50.00"), "topup-" + UUID.randomUUID(), "Seed");

        OrderCreateRequest request = new OrderCreateRequest();
        OrderItemRequest item = new OrderItemRequest();
        item.setProductId(product.getId());
        item.setQuantity(1);
        request.setItems(List.of(item));

        OrderResponse created = orderService.createOrder(user.getId(), request, "order-nf-" + UUID.randomUUID());

        await().atMost(Duration.ofSeconds(15)).untilAsserted(() -> {
            Order updated = orderRepository.findById(created.id()).orElseThrow();
            assertThat(updated.getStatus()).isEqualTo(OrderStatus.CANCELLED);
            assertThat(updated.getFailureReason()).isEqualTo("INSUFFICIENT_FUNDS");
        });

        assertThat(ledgerService.getWallet(user.getId()).balance()).isEqualByComparingTo("50.00");
        assertThat(productRepository.findById(product.getId()).orElseThrow().getStockQuantity()).isEqualTo(4);
        assertThat(reconciliationService.reconcile().balanced()).isTrue();
    }

    @Test
    void insufficientStock_triggersPaymentCompensationAndRefundsWallet() {
        User user = createTestUser("saga_comp");
        Product product = createTestProduct("Limited GPU", "400.00", 1);
        ledgerService.topUpWallet(user.getId(), new BigDecimal("1000.00"), "topup-" + UUID.randomUUID(), "Seed");

        OrderCreateRequest request = new OrderCreateRequest();
        OrderItemRequest item = new OrderItemRequest();
        item.setProductId(product.getId());
        item.setQuantity(2); // exceeds stock of 1
        request.setItems(List.of(item));

        OrderResponse created = orderService.createOrder(user.getId(), request, "order-comp-" + UUID.randomUUID());

        await().atMost(Duration.ofSeconds(15)).untilAsserted(() -> {
            Order updated = orderRepository.findById(created.id()).orElseThrow();
            assertThat(updated.getStatus()).isEqualTo(OrderStatus.CANCELLED);
            assertThat(updated.getFailureReason()).isEqualTo("INSUFFICIENT_STOCK");
        });

        // Wallet must be fully refunded back to 1000.00 and stock untouched
        assertThat(ledgerService.getWallet(user.getId()).balance()).isEqualByComparingTo("1000.00");
        assertThat(productRepository.findById(product.getId()).orElseThrow().getStockQuantity()).isEqualTo(1);
        assertThat(reconciliationService.reconcile().balanced()).isTrue();
    }

    @Test
    void concurrentOrdersForLastItems_neverOversellAndCompensateLosers() throws Exception {
        Product product = createTestProduct("Flash Sale Item", "40.00", 2);
        int buyers = 6;
        List<User> users = new ArrayList<>();
        for (int i = 0; i < buyers; i++) {
            User u = createTestUser("flash_" + i);
            ledgerService.topUpWallet(u.getId(), new BigDecimal("100.00"), "flash-topup-" + u.getId(), "Seed");
            users.add(u);
        }

        ExecutorService pool = Executors.newFixedThreadPool(buyers);
        CountDownLatch gate = new CountDownLatch(1);
        List<Future<Long>> futures = new ArrayList<>();

        for (User u : users) {
            Callable<Long> task = () -> {
                gate.await();
                OrderCreateRequest req = new OrderCreateRequest();
                OrderItemRequest item = new OrderItemRequest();
                item.setProductId(product.getId());
                item.setQuantity(1);
                req.setItems(List.of(item));
                return orderService.createOrder(u.getId(), req, "flash-order-" + u.getId()).id();
            };
            futures.add(pool.submit(task));
        }

        gate.countDown();
        List<Long> orderIds = new ArrayList<>();
        for (Future<Long> f : futures) {
            orderIds.add(f.get());
        }
        pool.shutdown();

        await().atMost(Duration.ofSeconds(20)).untilAsserted(() -> {
            List<Order> orders = orderRepository.findAllById(orderIds);
            assertThat(orders).allMatch(o -> o.getStatus() == OrderStatus.CONFIRMED || o.getStatus() == OrderStatus.CANCELLED);
        });

        List<Order> finalOrders = orderRepository.findAllById(orderIds);
        long confirmed = finalOrders.stream().filter(o -> o.getStatus() == OrderStatus.CONFIRMED).count();
        long cancelled = finalOrders.stream().filter(o -> o.getStatus() == OrderStatus.CANCELLED).count();

        assertThat(confirmed).isEqualTo(2);
        assertThat(cancelled).isEqualTo(4);
        assertThat(productRepository.findById(product.getId()).orElseThrow().getStockQuantity()).isZero();

        // Winners have 60.00, losers refunded back to 100.00
        for (Order o : finalOrders) {
            BigDecimal expected = o.getStatus() == OrderStatus.CONFIRMED
                    ? new BigDecimal("60.00")
                    : new BigDecimal("100.00");
            assertThat(ledgerService.getWallet(o.getUser().getId()).balance()).isEqualByComparingTo(expected);
        }
        assertThat(reconciliationService.reconcile().balanced()).isTrue();
    }
}
