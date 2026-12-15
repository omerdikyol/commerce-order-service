package com.commerce.orderservice.webhook.controller;

import com.commerce.orderservice.security.SecurityUserPrincipal;
import com.commerce.orderservice.webhook.dto.WebhookCreateRequest;
import com.commerce.orderservice.webhook.dto.WebhookEndpointResponse;
import com.commerce.orderservice.webhook.entity.WebhookDelivery;
import com.commerce.orderservice.webhook.service.WebhookService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/webhooks")
@RequiredArgsConstructor
@Tag(name = "Webhooks", description = "HMAC-SHA256 signed outbound webhook subscriptions and delivery logs")
@SecurityRequirement(name = "bearerAuth")
public class WebhookController {

    private final WebhookService webhookService;

    @PostMapping
    @Operation(summary = "Register a new outbound webhook endpoint (returns signing secret once)")
    public ResponseEntity<WebhookEndpointResponse> createEndpoint(
            @AuthenticationPrincipal SecurityUserPrincipal principal,
            @Valid @RequestBody WebhookCreateRequest request
    ) {
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(webhookService.registerEndpoint(principal.getUserId(), request));
    }

    @GetMapping
    @Operation(summary = "List registered webhook endpoints for the authenticated user")
    public ResponseEntity<List<WebhookEndpointResponse>> listEndpoints(
            @AuthenticationPrincipal SecurityUserPrincipal principal
    ) {
        return ResponseEntity.ok(webhookService.listEndpoints(principal.getUserId()));
    }

    @GetMapping("/{endpointId}/deliveries")
    @Operation(summary = "Inspect webhook delivery attempts and HTTP responses for an endpoint")
    public ResponseEntity<List<WebhookDelivery>> listDeliveries(
            @AuthenticationPrincipal SecurityUserPrincipal principal,
            @PathVariable Long endpointId
    ) {
        return ResponseEntity.ok(webhookService.listDeliveries(principal.getUserId(), endpointId));
    }

    @DeleteMapping("/{endpointId}")
    @Operation(summary = "Delete a webhook endpoint")
    public ResponseEntity<Void> deleteEndpoint(
            @AuthenticationPrincipal SecurityUserPrincipal principal,
            @PathVariable Long endpointId
    ) {
        webhookService.deleteEndpoint(principal.getUserId(), endpointId);
        return ResponseEntity.noContent().build();
    }
}
