package com.commerce.orderservice.service;

import com.commerce.orderservice.dto.order.OrderCreateRequest;
import com.commerce.orderservice.dto.order.OrderItemRequest;
import com.commerce.orderservice.dto.order.OrderResponse;
import com.commerce.orderservice.entity.Order;
import com.commerce.orderservice.entity.OrderItem;
import com.commerce.orderservice.entity.Product;
import com.commerce.orderservice.entity.User;
import com.commerce.orderservice.entity.enums.OrderStatus;
import com.commerce.orderservice.exception.ConflictException;
import com.commerce.orderservice.exception.ResourceNotFoundException;
import com.commerce.orderservice.mapper.OrderMapper;
import com.commerce.orderservice.outbox.service.OutboxService;
import com.commerce.orderservice.repository.OrderRepository;
import com.commerce.orderservice.repository.ProductRepository;
import com.commerce.orderservice.repository.UserRepository;
import com.commerce.orderservice.saga.config.KafkaTopicsConfig;
import com.commerce.orderservice.saga.event.OrderCreatedEvent;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class OrderService {

    private final OrderRepository orderRepository;
    private final ProductRepository productRepository;
    private final UserRepository userRepository;
    private final OutboxService outboxService;
    private final KafkaTopicsConfig topics;

    @Transactional
    public OrderResponse createOrder(Long userId, OrderCreateRequest request) {
        return createOrder(userId, request, null);
    }

    @Transactional
    public OrderResponse createOrder(Long userId, OrderCreateRequest request, String idempotencyKey) {
        String normalizedKey = (idempotencyKey != null && !idempotencyKey.isBlank())
                ? idempotencyKey.trim()
                : null;
        String requestHash = computeRequestHash(request);

        if (normalizedKey != null) {
            Optional<Order> existing = orderRepository.findByUserIdAndIdempotencyKey(userId, normalizedKey);
            if (existing.isPresent()) {
                return verifyAndReturnExisting(existing.get(), requestHash);
            }
        }

        User user = userRepository.findById(userId)
                .orElseThrow(() -> new ResourceNotFoundException("User not found with id: " + userId));

        Order order = Order.builder()
                .user(user)
                .status(OrderStatus.PENDING)
                .totalAmount(BigDecimal.ZERO)
                .idempotencyKey(normalizedKey)
                .requestHash(requestHash)
                .build();

        Set<Long> uniqueProductIds = request.getItems().stream()
                .map(OrderItemRequest::getProductId)
                .collect(Collectors.toCollection(LinkedHashSet::new));
        Map<Long, Product> productsById = productRepository.findAllById(uniqueProductIds).stream()
                .collect(Collectors.toMap(Product::getId, Function.identity()));

        List<OrderItem> orderItems = new ArrayList<>();
        List<OrderCreatedEvent.OrderLinePayload> eventItems = new ArrayList<>();
        BigDecimal totalAmount = BigDecimal.ZERO;

        for (OrderItemRequest itemRequest : request.getItems()) {
            Product product = productsById.get(itemRequest.getProductId());
            if (product == null) {
                throw new ResourceNotFoundException(
                        "Product not found with id: " + itemRequest.getProductId()
                );
            }

            int requestedQuantity = itemRequest.getQuantity();
            BigDecimal itemPrice = product.getPrice().setScale(2, RoundingMode.HALF_UP);
            BigDecimal lineTotal = itemPrice.multiply(BigDecimal.valueOf(requestedQuantity));
            totalAmount = totalAmount.add(lineTotal);

            OrderItem orderItem = OrderItem.builder()
                    .order(order)
                    .product(product)
                    .quantity(requestedQuantity)
                    .priceAtPurchase(itemPrice)
                    .build();
            orderItems.add(orderItem);
            eventItems.add(new OrderCreatedEvent.OrderLinePayload(product.getId(), requestedQuantity, itemPrice));
        }

        order.setOrderItems(orderItems);
        order.setTotalAmount(totalAmount.setScale(2, RoundingMode.HALF_UP));

        Order savedOrder = orderRepository.save(order);

        outboxService.enqueue(
                "ORDER",
                String.valueOf(savedOrder.getId()),
                topics.getOrderEvents(),
                "OrderCreatedEvent",
                new OrderCreatedEvent(savedOrder.getId(), userId, savedOrder.getTotalAmount(), eventItems)
        );

        return OrderMapper.toResponse(savedOrder);
    }

    @Transactional(readOnly = true)
    public List<OrderResponse> getUserOrders(Long userId) {
        return orderRepository.findByUserId(userId).stream()
                .map(OrderMapper::toResponse)
                .toList();
    }

    @Transactional(readOnly = true)
    public Page<OrderResponse> getUserOrdersPaged(Long userId, OrderStatus status, Pageable pageable) {
        Page<Order> page = (status != null)
                ? orderRepository.findByUserIdAndStatus(userId, status, pageable)
                : orderRepository.findByUserId(userId, pageable);
        return page.map(OrderMapper::toResponse);
    }

    @Transactional(readOnly = true)
    public OrderResponse resolveExistingIdempotentOrder(Long userId, String idempotencyKey, OrderCreateRequest request) {
        Order existing = orderRepository.findByUserIdAndIdempotencyKey(userId, idempotencyKey.trim())
                .orElseThrow(() -> new ConflictException("Duplicate idempotency key conflict: " + idempotencyKey));
        return verifyAndReturnExisting(existing, computeRequestHash(request));
    }

    private OrderResponse verifyAndReturnExisting(Order existing, String requestHash) {
        if (existing.getRequestHash() != null && !existing.getRequestHash().equals(requestHash)) {
            throw new ConflictException(
                    "Idempotency-Key '" + existing.getIdempotencyKey() + "' was already used with a different request payload"
            );
        }
        return OrderMapper.toResponse(existing);
    }

    public static String computeRequestHash(OrderCreateRequest request) {
        String canonical = request.getItems().stream()
                .sorted(Comparator.comparing(OrderItemRequest::getProductId)
                        .thenComparing(OrderItemRequest::getQuantity))
                .map(i -> i.getProductId() + ":" + i.getQuantity())
                .collect(Collectors.joining(","));
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(canonical.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 unavailable", ex);
        }
    }

    @Transactional(readOnly = true)
    public OrderResponse getUserOrderById(Long userId, Long orderId) {
        Order order = orderRepository.findByIdAndUserId(orderId, userId)
                .orElseThrow(() -> new ResourceNotFoundException(
                        "Order not found for user with order id: " + orderId
                ));
        return OrderMapper.toResponse(order);
    }
}
