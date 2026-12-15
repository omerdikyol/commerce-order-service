package com.commerce.orderservice.ledger.controller;

import com.commerce.orderservice.ledger.dto.WalletResponse;
import com.commerce.orderservice.ledger.dto.WalletTopUpRequest;
import com.commerce.orderservice.ledger.service.LedgerService;
import com.commerce.orderservice.security.SecurityUserPrincipal;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/wallet")
@RequiredArgsConstructor
@Tag(name = "Wallet & Ledger", description = "Double-entry user wallet balance and top-ups")
@SecurityRequirement(name = "bearerAuth")
public class WalletController {

    private final LedgerService ledgerService;

    @GetMapping
    @Operation(summary = "Get the authenticated user's wallet balance and recent ledger entries")
    public ResponseEntity<WalletResponse> getWallet(@AuthenticationPrincipal SecurityUserPrincipal principal) {
        return ResponseEntity.ok(ledgerService.getWallet(principal.getUserId()));
    }

    @PostMapping("/topup")
    @Operation(summary = "Top up the authenticated user's wallet (idempotent via Idempotency-Key header)")
    public ResponseEntity<WalletResponse> topUp(
            @AuthenticationPrincipal SecurityUserPrincipal principal,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            @Valid @RequestBody WalletTopUpRequest request
    ) {
        return ResponseEntity.ok(ledgerService.topUpWallet(
                principal.getUserId(),
                request.getAmount(),
                idempotencyKey,
                request.getDescription()
        ));
    }
}
