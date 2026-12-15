package com.commerce.orderservice.integration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.commerce.orderservice.audit.entity.AuditLog;
import com.commerce.orderservice.audit.repository.AuditLogRepository;
import com.commerce.orderservice.entity.User;
import com.commerce.orderservice.entity.enums.Role;
import com.commerce.orderservice.ledger.dto.FxExchangeRequest;
import com.commerce.orderservice.ledger.dto.FxExchangeResponse;
import com.commerce.orderservice.ledger.service.FxExchangeService;
import com.commerce.orderservice.ledger.service.LedgerReconciliationService;
import com.commerce.orderservice.ledger.service.LedgerService;
import com.commerce.orderservice.ratelimit.RateLimiterService;
import com.commerce.orderservice.repository.UserRepository;
import java.net.URI;
import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;

class FxRateLimitAuditIntegrationTest extends AbstractIntegrationTest {

    @Autowired
    private FxExchangeService fxExchangeService;

    @Autowired
    private LedgerService ledgerService;

    @Autowired
    private LedgerReconciliationService reconciliationService;

    @Autowired
    private AuditLogRepository auditLogRepository;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private RateLimiterService rateLimiterService;

    @Autowired
    private TestRestTemplate restTemplate;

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

    @Test
    void multiCurrencyFxExchange_postsFourBalancedLegsReconcilesPerCurrencyAndWritesImmutableAuditLog() {
        User user = createTestUser("fx_user");
        ledgerService.topUpWallet(user.getId(), new BigDecimal("200.00"), "fx-topup-" + UUID.randomUUID(), "Seed USD");

        String fxKey = "fx-usd-eur-" + UUID.randomUUID();
        FxExchangeRequest req = new FxExchangeRequest("USD", "EUR", new BigDecimal("100.00"));

        FxExchangeResponse first = fxExchangeService.exchange(user.getId(), fxKey, req);
        FxExchangeResponse replay = fxExchangeService.exchange(user.getId(), fxKey, req);

        assertThat(first.debitedAmount()).isEqualByComparingTo("100.00");
        assertThat(first.creditedAmount()).isEqualByComparingTo("92.00");
        assertThat(first.sourceWalletBalance()).isEqualByComparingTo("100.00");
        assertThat(first.targetWalletBalance()).isEqualByComparingTo("92.00");
        assertThat(replay.sourceWalletBalance()).isEqualByComparingTo("100.00");
        assertThat(replay.targetWalletBalance()).isEqualByComparingTo("92.00");

        // Per-currency zero-sum and global reconciliation must pass
        assertThat(reconciliationService.reconcile().balanced()).isTrue();

        // Audit log recorded and strictly append-only at the DB trigger layer
        List<AuditLog> logs = auditLogRepository.findByResourceTypeAndResourceIdOrderByCreatedAtAsc("LEDGER_FX", fxKey);
        assertThat(logs).isNotEmpty();
        Long auditId = logs.getFirst().getId();

        assertThatThrownBy(() ->
                jdbcTemplate.update("UPDATE audit_logs SET action = 'TAMPERED' WHERE id = ?", auditId)
        ).isInstanceOf(DataAccessException.class)
                .hasMessageContaining("append-only");

        assertThatThrownBy(() ->
                jdbcTemplate.update("DELETE FROM audit_logs WHERE id = ?", auditId)
        ).isInstanceOf(DataAccessException.class)
                .hasMessageContaining("append-only");
    }

    @Test
    void rateLimitFilter_returns429WithRetryAfterWhenAuthBucketExhausted() {
        rateLimiterService.reset();

        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        headers.set("X-Forwarded-For", "198.51.100.42");
        HttpEntity<Map<String, String>> entity = new HttpEntity<>(
                Map.of("username", "nonexistent_rate_user", "password", "WrongPass123"),
                headers
        );

        ResponseEntity<String> lastResponse = null;
        // Auth capacity is 20 and refill is near zero in tests; the 21st request must get 429
        for (int i = 0; i < 20; i++) {
            lastResponse = restTemplate.postForEntity("/api/auth/login", entity, String.class);
            assertThat(lastResponse.getStatusCode()).isNotEqualTo(HttpStatus.TOO_MANY_REQUESTS);
        }

        // Claiming another client address from an untrusted peer must not buy a fresh bucket
        HttpHeaders spoofed = new HttpHeaders();
        spoofed.setContentType(MediaType.APPLICATION_JSON);
        spoofed.set("X-Forwarded-For", "203.0.113.7");
        spoofed.set("Forwarded", "for=203.0.113.7");
        lastResponse = restTemplate.postForEntity(
                "/api/auth/login", new HttpEntity<>(entity.getBody(), spoofed), String.class);

        assertThat(lastResponse).isNotNull();
        assertThat(lastResponse.getStatusCode()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS);
        assertThat(lastResponse.getHeaders().getFirst("Retry-After")).isNotBlank();
        assertThat(lastResponse.getHeaders().getFirst("X-RateLimit-Remaining")).isEqualTo("0");

        // Spring MVC routes on the decoded path, so percent-encoding it must not skip the limit
        for (String path : new String[] {"/api/%61uth/login", "/%61pi/auth/login"}) {
            ResponseEntity<String> encoded = restTemplate.postForEntity(
                    URI.create(restTemplate.getRootUri() + path), entity, String.class);
            assertThat(encoded.getStatusCode()).as(path).isEqualTo(HttpStatus.TOO_MANY_REQUESTS);
            assertThat(encoded.getHeaders().getFirst("X-RateLimit-Remaining")).as(path).isEqualTo("0");
        }

        rateLimiterService.reset();
    }
}
