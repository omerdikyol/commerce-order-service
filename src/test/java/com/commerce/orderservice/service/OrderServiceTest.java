package com.commerce.orderservice.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.commerce.orderservice.dto.order.OrderCreateRequest;
import com.commerce.orderservice.dto.order.OrderItemRequest;
import com.commerce.orderservice.dto.order.OrderResponse;
import com.commerce.orderservice.entity.Order;
import com.commerce.orderservice.entity.Product;
import com.commerce.orderservice.entity.User;
import com.commerce.orderservice.entity.enums.OrderStatus;
import com.commerce.orderservice.entity.enums.Role;
import com.commerce.orderservice.exception.ResourceNotFoundException;
import com.commerce.orderservice.outbox.service.OutboxService;
import com.commerce.orderservice.repository.OrderRepository;
import com.commerce.orderservice.repository.ProductRepository;
import com.commerce.orderservice.repository.UserRepository;
import com.commerce.orderservice.saga.config.KafkaTopicsConfig;
import com.commerce.orderservice.saga.event.OrderCreatedEvent;
import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class OrderServiceTest {

    @Mock
    private OrderRepository orderRepository;
    @Mock
    private ProductRepository productRepository;
    @Mock
    private UserRepository userRepository;
    @Mock
    private OutboxService outboxService;
    @Mock
    private KafkaTopicsConfig topics;

    @InjectMocks
    private OrderService orderService;

    private User user;
    private Product product;

    @BeforeEach
    void setUp() {
        user = User.builder()
                .id(10L)
                .username("alice")
                .password("hashed")
                .email("alice@test.com")
                .role(Role.USER)
                .build();

        product = Product.builder()
                .id(5L)
                .name("Keyboard")
                .price(new BigDecimal("25.00"))
                .stockQuantity(10)
                .build();
    }

    @Test
    void createOrder_persistsPendingOrderAndEnqueuesOutboxEvent() {
        OrderCreateRequest request = new OrderCreateRequest();
        OrderItemRequest item = new OrderItemRequest();
        item.setProductId(5L);
        item.setQuantity(2);
        request.setItems(List.of(item));

        when(userRepository.findById(10L)).thenReturn(Optional.of(user));
        when(productRepository.findAllById(any())).thenReturn(List.of(product));
        when(topics.getOrderEvents()).thenReturn("commerce.order.events");
        when(orderRepository.save(any(Order.class))).thenAnswer(invocation -> {
            Order saved = invocation.getArgument(0, Order.class);
            saved.setId(99L);
            return saved;
        });

        OrderResponse response = orderService.createOrder(10L, request, "idem-1");

        assertEquals(99L, response.id());
        assertEquals(OrderStatus.PENDING, response.status());
        assertEquals(new BigDecimal("50.00"), response.totalAmount());

        ArgumentCaptor<Order> orderCaptor = ArgumentCaptor.forClass(Order.class);
        verify(orderRepository).save(orderCaptor.capture());
        assertEquals("idem-1", orderCaptor.getValue().getIdempotencyKey());
        assertEquals(1, orderCaptor.getValue().getOrderItems().size());

        verify(outboxService).enqueue(
                eq("ORDER"),
                eq("99"),
                eq("commerce.order.events"),
                eq("OrderCreatedEvent"),
                any(OrderCreatedEvent.class)
        );
    }

    @Test
    void createOrder_withDuplicateIdempotencyKey_returnsExistingOrderWithoutNewOutboxEvent() {
        OrderCreateRequest request = new OrderCreateRequest();
        OrderItemRequest item = new OrderItemRequest();
        item.setProductId(5L);
        item.setQuantity(2);
        request.setItems(List.of(item));

        Order existing = Order.builder()
                .id(77L)
                .user(user)
                .status(OrderStatus.CONFIRMED)
                .totalAmount(new BigDecimal("50.00"))
                .idempotencyKey("idem-dup")
                .build();

        when(orderRepository.findByUserIdAndIdempotencyKey(10L, "idem-dup")).thenReturn(Optional.of(existing));

        OrderResponse response = orderService.createOrder(10L, request, "idem-dup");

        assertEquals(77L, response.id());
        assertEquals(OrderStatus.CONFIRMED, response.status());
        verify(orderRepository, never()).save(any(Order.class));
        verify(outboxService, never()).enqueue(any(), any(), any(), any(), any());
    }

    @Test
    void createOrder_whenProductMissing_throwsAndDoesNotPersistOrder() {
        OrderCreateRequest request = new OrderCreateRequest();
        OrderItemRequest item = new OrderItemRequest();
        item.setProductId(999L);
        item.setQuantity(1);
        request.setItems(List.of(item));

        when(userRepository.findById(10L)).thenReturn(Optional.of(user));
        when(productRepository.findAllById(any())).thenReturn(List.of());

        assertThrows(ResourceNotFoundException.class, () -> orderService.createOrder(10L, request));

        verify(orderRepository, never()).save(any(Order.class));
        verify(outboxService, never()).enqueue(any(), any(), any(), any(), any());
    }
}
