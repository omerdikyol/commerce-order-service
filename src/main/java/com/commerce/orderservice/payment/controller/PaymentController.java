package com.commerce.orderservice.payment.controller;

import com.commerce.orderservice.payment.dto.PaymentResponse;
import com.commerce.orderservice.payment.dto.RefundRequest;
import com.commerce.orderservice.payment.service.PaymentService;
import com.commerce.orderservice.security.SecurityUserPrincipal;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/orders/{orderId}")
@RequiredArgsConstructor
@Tag(name = "Payments & Refunds", description = "Order payment lifecycle and idempotent partial/full refunds")
@SecurityRequirement(name = "bearerAuth")
public class PaymentController {

    private final PaymentService paymentService;

    @GetMapping("/payment")
    @Operation(summary = "Get the payment aggregate and refund history for an order")
    public ResponseEntity<PaymentResponse> getPayment(
            @AuthenticationPrincipal SecurityUserPrincipal principal,
            @PathVariable Long orderId
    ) {
        return ResponseEntity.ok(paymentService.getPaymentForOrder(principal.getUserId(), orderId));
    }

    @PostMapping("/refund")
    @Operation(summary = "Issue an idempotent partial or full refund against a captured order payment")
    public ResponseEntity<PaymentResponse> refundOrder(
            @AuthenticationPrincipal SecurityUserPrincipal principal,
            @PathVariable Long orderId,
            @RequestHeader("Idempotency-Key") String idempotencyKey,
            @Valid @RequestBody RefundRequest request
    ) {
        return ResponseEntity.ok(paymentService.refundOrder(
                principal.getUserId(),
                orderId,
                idempotencyKey,
                request
        ));
    }
}
