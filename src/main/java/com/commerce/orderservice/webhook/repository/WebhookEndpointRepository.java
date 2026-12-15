package com.commerce.orderservice.webhook.repository;

import com.commerce.orderservice.webhook.entity.WebhookEndpoint;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;

public interface WebhookEndpointRepository extends JpaRepository<WebhookEndpoint, Long> {

    List<WebhookEndpoint> findByUserIdAndActiveTrue(Long userId);

    List<WebhookEndpoint> findByUserIdOrderByCreatedAtDesc(Long userId);

    Optional<WebhookEndpoint> findByIdAndUserId(Long id, Long userId);
}
