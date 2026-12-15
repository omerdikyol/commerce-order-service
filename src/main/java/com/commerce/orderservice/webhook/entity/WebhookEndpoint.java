package com.commerce.orderservice.webhook.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.PrePersist;
import jakarta.persistence.Table;
import java.time.LocalDateTime;
import java.util.Arrays;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

@Entity
@Table(name = "webhook_endpoints")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class WebhookEndpoint {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "user_id", nullable = false)
    private Long userId;

    @Column(nullable = false, length = 500)
    private String url;

    @Column(name = "signing_secret", nullable = false, length = 128)
    private String signingSecret;

    @Column(name = "subscribed_events", nullable = false, length = 500)
    @Builder.Default
    private String subscribedEvents = "*";

    @Column(nullable = false)
    @Builder.Default
    private boolean active = true;

    @Column(name = "consecutive_failures", nullable = false)
    @Builder.Default
    private int consecutiveFailures = 0;

    @Column(name = "created_at", nullable = false)
    private LocalDateTime createdAt;

    @PrePersist
    public void prePersist() {
        if (createdAt == null) {
            createdAt = LocalDateTime.now();
        }
        if (subscribedEvents == null || subscribedEvents.isBlank()) {
            subscribedEvents = "*";
        }
    }

    public boolean subscribesTo(String eventType) {
        if ("*".equals(subscribedEvents.trim())) {
            return true;
        }
        return Arrays.stream(subscribedEvents.split(","))
                .map(String::trim)
                .anyMatch(e -> e.equals(eventType));
    }
}
