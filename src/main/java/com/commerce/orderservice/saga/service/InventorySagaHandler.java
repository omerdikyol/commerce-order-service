package com.commerce.orderservice.saga.service;

import com.commerce.orderservice.entity.Order;
import com.commerce.orderservice.entity.OrderItem;
import com.commerce.orderservice.entity.Product;
import com.commerce.orderservice.entity.enums.OrderStatus;
import com.commerce.orderservice.ledger.entity.LedgerTransaction;
import com.commerce.orderservice.ledger.service.LedgerService;
import com.commerce.orderservice.outbox.service.IdempotentEventService;
import com.commerce.orderservice.outbox.service.OutboxService;
import com.commerce.orderservice.payment.service.PaymentService;
import com.commerce.orderservice.repository.OrderRepository;
import com.commerce.orderservice.repository.ProductRepository;
import com.commerce.orderservice.saga.config.KafkaTopicsConfig;
import com.commerce.orderservice.saga.event.PaymentSucceededEvent;
import com.commerce.orderservice.saga.event.StockReservationFailedEvent;
import com.commerce.orderservice.saga.event.StockReservedEvent;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Slf4j
@Service
@RequiredArgsConstructor
public class InventorySagaHandler {

    public static final String CONSUMER_GROUP = "inventory-service";

    private final IdempotentEventService idempotentEventService;
    private final OrderRepository orderRepository;
    private final ProductRepository productRepository;
    private final LedgerService ledgerService;
    private final PaymentService paymentService;
    private final OutboxService outboxService;
    private final KafkaTopicsConfig topics;

    @Transactional
    public void handlePaymentSucceeded(UUID eventId, PaymentSucceededEvent event) {
        if (!idempotentEventService.tryMarkProcessed(eventId, CONSUMER_GROUP)) {
            log.info("Skipping duplicate PaymentSucceededEvent {} for order {}", eventId, event.orderId());
            return;
        }

        Optional<Order> orderOpt = orderRepository.findWithItemsById(event.orderId());
        if (orderOpt.isEmpty()) {
            log.warn("Order {} not found for PaymentSucceededEvent {}", event.orderId(), eventId);
            return;
        }

        Order order = orderOpt.get();
        if (order.getStatus() != OrderStatus.PAID) {
            log.info("Order {} already in status {}, ignoring PaymentSucceededEvent", order.getId(), order.getStatus());
            return;
        }

        Map<Long, Integer> requiredByProduct = new HashMap<>();
        Set<Long> sortedProductIds = new TreeSet<>();
        for (OrderItem item : order.getOrderItems()) {
            Long productId = item.getProduct().getId();
            sortedProductIds.add(productId);
            requiredByProduct.merge(productId, item.getQuantity(), Integer::sum);
        }

        List<Product> lockedProducts = productRepository.findAllByIdInForUpdate(sortedProductIds);
        Map<Long, Product> productMap = new HashMap<>();
        for (Product product : lockedProducts) {
            productMap.put(product.getId(), product);
        }

        String insufficientReason = null;
        for (Map.Entry<Long, Integer> entry : requiredByProduct.entrySet()) {
            Product product = productMap.get(entry.getKey());
            if (product == null || product.getStockQuantity() < entry.getValue()) {
                int available = product != null ? product.getStockQuantity() : 0;
                insufficientReason = "Insufficient stock for product id " + entry.getKey()
                        + " (requested=" + entry.getValue() + ", available=" + available + ")";
                break;
            }
        }

        if (insufficientReason != null) {
            order.setStatus(OrderStatus.COMPENSATING);
            order.setFailureReason("INSUFFICIENT_STOCK");
            orderRepository.save(order);

            outboxService.enqueue(
                    "INVENTORY",
                    String.valueOf(order.getId()),
                    topics.getInventoryEvents(),
                    "StockReservationFailedEvent",
                    new StockReservationFailedEvent(
                            order.getId(),
                            event.userId(),
                            event.totalAmount(),
                            insufficientReason
                    )
            );
            log.info("Stock reservation failed for order {}: triggering compensation", order.getId());
            return;
        }

        for (Map.Entry<Long, Integer> entry : requiredByProduct.entrySet()) {
            Product product = productMap.get(entry.getKey());
            product.setStockQuantity(product.getStockQuantity() - entry.getValue());
        }
        productRepository.saveAll(lockedProducts);

        LedgerTransaction settleTx = ledgerService.settleOrderPayment(order.getId(), event.totalAmount());
        paymentService.recordCapture(order.getId(), event.totalAmount(), settleTx.getId());
        order.setStatus(OrderStatus.CONFIRMED);
        orderRepository.save(order);

        outboxService.enqueue(
                "INVENTORY",
                String.valueOf(order.getId()),
                topics.getInventoryEvents(),
                "StockReservedEvent",
                new StockReservedEvent(order.getId(), event.userId())
        );
        log.info("Stock reserved and revenue settled for order {}", order.getId());
    }
}
