package com.commerce.orderservice.integration;

import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.redpanda.RedpandaContainer;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
public abstract class AbstractIntegrationTest {

    protected static final PostgreSQLContainer<?> POSTGRES =
            new PostgreSQLContainer<>("postgres:16-alpine")
                    .withDatabaseName("commerce_order_db")
                    .withUsername("postgres")
                    .withPassword("postgres");

    protected static final RedpandaContainer REDPANDA =
            new RedpandaContainer("docker.redpanda.com/redpandadata/redpanda:v24.2.4");

    static {
        POSTGRES.start();
        REDPANDA.start();
    }

    @DynamicPropertySource
    static void registerProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
        registry.add("spring.flyway.enabled", () -> "true");
        registry.add("spring.jpa.hibernate.ddl-auto", () -> "validate");

        registry.add("spring.kafka.bootstrap-servers", REDPANDA::getBootstrapServers);
        registry.add("spring.kafka.producer.properties.max.block.ms", () -> "1500");
        registry.add("spring.kafka.producer.properties.request.timeout.ms", () -> "1500");
        registry.add("spring.kafka.producer.properties.delivery.timeout.ms", () -> "2500");

        registry.add("app.kafka.enabled", () -> "true");
        registry.add("app.scheduling.enabled", () -> "true");
        registry.add("app.outbox.relay-enabled", () -> "true");
        registry.add("app.outbox.poll-interval-ms", () -> "100");
        registry.add("app.outbox.base-backoff-ms", () -> "150");
        registry.add("app.outbox.send-timeout-ms", () -> "1500");
        registry.add("app.outbox.max-retries", () -> "20");
        registry.add("app.webhook.dispatcher-enabled", () -> "true");
        registry.add("app.webhook.poll-interval-ms", () -> "150");
        registry.add("app.webhook.base-backoff-ms", () -> "150");

        // Practically no refill, so the rate-limit test does not depend on how fast its requests run.
        registry.add("app.ratelimit.auth.refill-per-second", () -> "0.001");

        registry.add("management.tracing.enabled", () -> "true");
        registry.add("management.tracing.sampling.probability", () -> "1.0");
    }
}
