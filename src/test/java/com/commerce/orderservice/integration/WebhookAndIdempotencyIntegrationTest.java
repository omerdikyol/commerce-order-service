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
import com.commerce.orderservice.ledger.service.LedgerReconciliationService;
import com.commerce.orderservice.ledger.service.LedgerService;
import com.commerce.orderservice.payment.entity.PaymentStatus;
import com.commerce.orderservice.payment.service.PaymentService;
import com.commerce.orderservice.repository.OrderRepository;
import com.commerce.orderservice.repository.ProductRepository;
import com.commerce.orderservice.repository.UserRepository;
import com.commerce.orderservice.saga.service.SagaRecoveryJob;
import com.commerce.orderservice.service.OrderService;
import com.commerce.orderservice.webhook.dto.WebhookCreateRequest;
import com.commerce.orderservice.webhook.dto.WebhookEndpointResponse;
import com.commerce.orderservice.webhook.entity.WebhookDelivery;
import com.commerce.orderservice.webhook.entity.WebhookDeliveryStatus;
import com.commerce.orderservice.webhook.service.WebhookService;
import com.commerce.orderservice.webhook.service.WebhookSigningService;
import com.sun.net.httpserver.HttpServer;
import java.io.OutputStream;
import java.math.BigDecimal;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.jdbc.core.JdbcTemplate;

class WebhookAndIdempotencyIntegrationTest extends AbstractIntegrationTest {

    @Autowired
    private OrderService orderService;

    @Autowired
    private LedgerService ledgerService;

    @Autowired
    private LedgerReconciliationService reconciliationService;

    @Autowired
    private PaymentService paymentService;

    @Autowired
    private SagaRecoveryJob sagaRecoveryJob;

    @Autowired
    private WebhookService webhookService;

    @Autowired
    private WebhookSigningService signingService;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private ProductRepository productRepository;

    @Autowired
    private OrderRepository orderRepository;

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
                .description("Test product")
                .price(new BigDecimal(price))
                .stockQuantity(stock)
                .build());
    }

    @Test
    void idempotencyKey_returnsSameOrderOnIdenticalRetryAndRejectsDifferentPayload() {
        User user = createTestUser("idem_hash");
        Product product = createTestProduct("SSD", "80.00", 10);
        ledgerService.topUpWallet(user.getId(), new BigDecimal("500.00"), "topup-" + UUID.randomUUID(), "Seed");

        String key = "idem-order-" + UUID.randomUUID();

        OrderCreateRequest req1 = new OrderCreateRequest();
        OrderItemRequest item1 = new OrderItemRequest();
        item1.setProductId(product.getId());
        item1.setQuantity(1);
        req1.setItems(List.of(item1));

        OrderResponse first = orderService.createOrder(user.getId(), req1, key);
        OrderResponse identicalRetry = orderService.createOrder(user.getId(), req1, key);
        assertThat(identicalRetry.id()).isEqualTo(first.id());

        // Same key with a DIFFERENT quantity must be rejected (409 Conflict)
        OrderCreateRequest reqDifferent = new OrderCreateRequest();
        OrderItemRequest item2 = new OrderItemRequest();
        item2.setProductId(product.getId());
        item2.setQuantity(3);
        reqDifferent.setItems(List.of(item2));

        assertThatThrownBy(() -> orderService.createOrder(user.getId(), reqDifferent, key))
                .isInstanceOf(ConflictException.class)
                .hasMessageContaining("different request payload");

        // Pagination with status filter
        await().atMost(Duration.ofSeconds(15)).untilAsserted(() ->
                assertThat(orderRepository.findById(first.id()).orElseThrow().getStatus())
                        .isEqualTo(OrderStatus.CONFIRMED)
        );
        Page<OrderResponse> page = orderService.getUserOrdersPaged(user.getId(), OrderStatus.CONFIRMED, PageRequest.of(0, 10));
        assertThat(page.getTotalElements()).isEqualTo(1);
        assertThat(page.getContent().getFirst().id()).isEqualTo(first.id());
    }

    @Test
    void stalePaidEscrowHold_isExpiredAndRefundedBySagaRecoveryJob() {
        User user = createTestUser("hold_expiry");
        ledgerService.topUpWallet(user.getId(), new BigDecimal("150.00"), "hold-topup-" + UUID.randomUUID(), "Seed");

        Order order = orderRepository.save(Order.builder()
                .user(user)
                .status(OrderStatus.PAID)
                .totalAmount(new BigDecimal("60.00"))
                .build());
        var authTx = ledgerService.authorizeOrderPayment(user.getId(), order.getId(), new BigDecimal("60.00"));
        paymentService.recordAuthorization(order.getId(), user.getId(), new BigDecimal("60.00"), authTx.getId());

        jdbcTemplate.update(
                "UPDATE orders SET updated_at = ? WHERE id = ?",
                LocalDateTime.now().minusMinutes(10),
                order.getId()
        );

        int expired = sagaRecoveryJob.expireStalePaidHolds(Duration.ofSeconds(60));
        assertThat(expired).isGreaterThanOrEqualTo(1);

        Order updated = orderRepository.findById(order.getId()).orElseThrow();
        assertThat(updated.getStatus()).isEqualTo(OrderStatus.CANCELLED);
        assertThat(updated.getFailureReason()).isEqualTo("HOLD_EXPIRED");
        assertThat(paymentService.getPaymentForOrder(user.getId(), order.getId()).status())
                .isEqualTo(PaymentStatus.VOIDED);
        assertThat(ledgerService.getWallet(user.getId()).balance()).isEqualByComparingTo("150.00");
        assertThat(reconciliationService.reconcile().balanced()).isTrue();
    }

    @Test
    void signedWebhook_retriesTransient500AndDeliversValidHmacSignature() throws Exception {
        AtomicInteger serverHits = new AtomicInteger(0);
        AtomicReference<String> receivedBody = new AtomicReference<>();
        AtomicReference<String> receivedSig = new AtomicReference<>();
        AtomicReference<String> receivedEventType = new AtomicReference<>();

        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/webhook", exchange -> {
            byte[] bodyBytes = exchange.getRequestBody().readAllBytes();
            int hit = serverHits.incrementAndGet();
            if (hit == 1) {
                // Fail first attempt to exercise exponential backoff retry
                exchange.sendResponseHeaders(500, -1);
                exchange.close();
                return;
            }
            receivedBody.set(new String(bodyBytes, StandardCharsets.UTF_8));
            receivedSig.set(exchange.getRequestHeaders().getFirst("X-Commerce-Signature"));
            receivedEventType.set(exchange.getRequestHeaders().getFirst("X-Commerce-Event-Type"));
            byte[] ok = "{\"received\":true}".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, ok.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(ok);
            }
        });
        server.start();

        try {
            int port = server.getAddress().getPort();
            User user = createTestUser("wh_user");
            Product product = createTestProduct("Webcam Pro", "45.00", 5);
            ledgerService.topUpWallet(user.getId(), new BigDecimal("200.00"), "wh-topup-" + UUID.randomUUID(), "Seed");

            WebhookEndpointResponse endpoint = webhookService.registerEndpoint(
                    user.getId(),
                    new WebhookCreateRequest("http://127.0.0.1:" + port + "/webhook", List.of("StockReservedEvent"))
            );
            assertThat(endpoint.signingSecret()).startsWith("whsec_");

            OrderCreateRequest req = new OrderCreateRequest();
            OrderItemRequest item = new OrderItemRequest();
            item.setProductId(product.getId());
            item.setQuantity(1);
            req.setItems(List.of(item));

            OrderResponse created = orderService.createOrder(user.getId(), req, "wh-order-" + UUID.randomUUID());

            await().atMost(Duration.ofSeconds(20)).untilAsserted(() -> {
                List<WebhookDelivery> deliveries = webhookService.listDeliveries(user.getId(), endpoint.id());
                assertThat(deliveries).hasSize(1);
                assertThat(deliveries.getFirst().getStatus()).isEqualTo(WebhookDeliveryStatus.DELIVERED);
                assertThat(deliveries.getFirst().getAttemptCount()).isEqualTo(2);
                assertThat(deliveries.getFirst().getLastHttpStatus()).isEqualTo(200);
            });

            assertThat(serverHits.get()).isEqualTo(2);
            assertThat(receivedEventType.get()).isEqualTo("StockReservedEvent");
            assertThat(receivedBody.get()).contains("\"orderId\":" + created.id());
            assertThat(signingService.verifyHeader(receivedBody.get(), receivedSig.get(), endpoint.signingSecret(), 300))
                    .isTrue();
            assertThat(signingService.verifyHeader(receivedBody.get() + "tampered", receivedSig.get(), endpoint.signingSecret(), 300))
                    .isFalse();
        } finally {
            server.stop(0);
        }
    }
}
