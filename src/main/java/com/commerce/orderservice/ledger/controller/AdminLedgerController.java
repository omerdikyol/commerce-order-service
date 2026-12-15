package com.commerce.orderservice.ledger.controller;

import com.commerce.orderservice.ledger.dto.ReconciliationReportResponse;
import com.commerce.orderservice.ledger.dto.TrialBalanceResponse;
import com.commerce.orderservice.ledger.service.LedgerReconciliationService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/admin/ledger")
@RequiredArgsConstructor
@Tag(name = "Ledger Admin", description = "Double-entry ledger reconciliation and audit endpoints")
@SecurityRequirement(name = "bearerAuth")
public class AdminLedgerController {

    private final LedgerReconciliationService reconciliationService;

    @GetMapping("/reconcile")
    @Operation(summary = "Run an on-demand double-entry ledger reconciliation check (admin only)")
    public ResponseEntity<ReconciliationReportResponse> reconcile() {
        return ResponseEntity.ok(reconciliationService.reconcile());
    }

    @GetMapping("/trial-balance")
    @Operation(summary = "Generate a full double-entry trial balance across all ledger accounts (admin only)")
    public ResponseEntity<TrialBalanceResponse> trialBalance() {
        return ResponseEntity.ok(reconciliationService.trialBalance());
    }
}
