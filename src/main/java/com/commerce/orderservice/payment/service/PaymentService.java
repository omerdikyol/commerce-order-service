package com.commerce.orderservice.payment.service;

import com.commerce.orderservice.exception.ConflictException;
import com.commerce.orderservice.exception.ResourceNotFoundException;
import com.commerce.orderservice.ledger.entity.LedgerTransaction;
import com.commerce.orderservice.ledger.service.LedgerService;
import com.commerce.orderservice.outbox.service.OutboxService;
import com.commerce.orderservice.payment.dto.PaymentResponse;
import com.commerce.orderservice.payment.dto.RefundRequest;
import com.commerce.orderservice.payment.entity.Payment;
import com.commerce.orderservice.payment.entity.PaymentRefund;
import com.commerce.orderservice.payment.entity.PaymentStatus;
import com.commerce.orderservice.payment.repository.PaymentRefundRepository;
import com.commerce.orderservice.payment.repository.PaymentRepository;
import com.commerce.orderservice.saga.config.KafkaTopicsConfig;
import com.commerce.orderservice.saga.event.PaymentRefundedEvent;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.List;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class PaymentService {

    private final PaymentRepository paymentRepository;
    private final PaymentRefundRepository refundRepository;
    private final LedgerService ledgerService;
    private final OutboxService outboxService;
    private final KafkaTopicsConfig topics;

    @Transactional
    public Payment recordAuthorization(Long orderId, Long userId, BigDecimal amount, Long authLedgerTxId) {
        return paymentRepository.findByOrderId(orderId).orElseGet(() -> paymentRepository.save(Payment.builder()
                .orderId(orderId)
                .userId(userId)
                .status(PaymentStatus.AUTHORIZED)
                .authorizedAmount(amount.setScale(2, RoundingMode.HALF_UP))
                .capturedAmount(BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP))
                .refundedAmount(BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP))
                .authLedgerTxId(authLedgerTxId)
                .build()));
    }

    @Transactional
    public Payment recordAuthorizationFailure(Long orderId, Long userId, BigDecimal amount, String reason) {
        return paymentRepository.findByOrderId(orderId).orElseGet(() -> paymentRepository.save(Payment.builder()
                .orderId(orderId)
                .userId(userId)
                .status(PaymentStatus.FAILED)
                .authorizedAmount(amount.setScale(2, RoundingMode.HALF_UP))
                .capturedAmount(BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP))
                .refundedAmount(BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP))
                .failureReason(reason)
                .build()));
    }

    @Transactional
    public void recordCapture(Long orderId, BigDecimal amount, Long captureLedgerTxId) {
        paymentRepository.findByOrderIdForUpdate(orderId).ifPresent(payment -> {
            if (payment.getStatus() == PaymentStatus.AUTHORIZED) {
                payment.setStatus(PaymentStatus.CAPTURED);
                payment.setCapturedAmount(amount.setScale(2, RoundingMode.HALF_UP));
                payment.setCaptureLedgerTxId(captureLedgerTxId);
                paymentRepository.save(payment);
            }
        });
    }

    @Transactional
    public void recordVoid(Long orderId, String reason) {
        paymentRepository.findByOrderIdForUpdate(orderId).ifPresent(payment -> {
            if (payment.getStatus() == PaymentStatus.AUTHORIZED) {
                payment.setStatus(PaymentStatus.VOIDED);
                payment.setFailureReason(reason);
                paymentRepository.save(payment);
            }
        });
    }

    @Transactional(readOnly = true)
    public PaymentResponse getPaymentForOrder(Long userId, Long orderId) {
        Payment payment = paymentRepository.findByOrderIdAndUserId(orderId, userId)
                .orElseThrow(() -> new ResourceNotFoundException("Payment not found for order id: " + orderId));
        return toResponse(payment);
    }

    @Transactional
    public PaymentResponse refundOrder(Long userId, Long orderId, String idempotencyKey, RefundRequest request) {
        if (idempotencyKey == null || idempotencyKey.isBlank()) {
            throw new IllegalArgumentException("Idempotency-Key header is required for refunds");
        }
        String normalizedKey = idempotencyKey.trim();

        Payment payment = paymentRepository.findByOrderIdForUpdate(orderId)
                .filter(p -> p.getUserId().equals(userId))
                .orElseThrow(() -> new ResourceNotFoundException("Payment not found for order id: " + orderId));

        Optional<PaymentRefund> existingRefund = refundRepository.findByIdempotencyKey(normalizedKey);
        if (existingRefund.isPresent()) {
            return toResponse(payment);
        }

        if (payment.getStatus() != PaymentStatus.CAPTURED && payment.getStatus() != PaymentStatus.PARTIALLY_REFUNDED) {
            throw new ConflictException(
                    "Payment for order " + orderId + " cannot be refunded in status " + payment.getStatus()
            );
        }

        BigDecimal refundAmount = request.getAmount().setScale(2, RoundingMode.HALF_UP);
        BigDecimal nextRefunded = payment.getRefundedAmount().add(refundAmount).setScale(2, RoundingMode.HALF_UP);
        if (nextRefunded.compareTo(payment.getCapturedAmount()) > 0) {
            throw new ConflictException(
                    "Refund amount " + refundAmount + " exceeds remaining refundable balance "
                            + payment.getCapturedAmount().subtract(payment.getRefundedAmount())
            );
        }

        LedgerTransaction ledgerTx = ledgerService.refundCapturedPayment(
                userId,
                orderId,
                refundAmount,
                normalizedKey,
                request.getReason()
        );

        PaymentRefund refund = refundRepository.save(PaymentRefund.builder()
                .paymentId(payment.getId())
                .idempotencyKey(normalizedKey)
                .amount(refundAmount)
                .reason(request.getReason())
                .ledgerTxId(ledgerTx.getId())
                .build());

        payment.setRefundedAmount(nextRefunded);
        payment.setStatus(
                nextRefunded.compareTo(payment.getCapturedAmount()) == 0
                        ? PaymentStatus.REFUNDED
                        : PaymentStatus.PARTIALLY_REFUNDED
        );
        paymentRepository.save(payment);

        outboxService.enqueue(
                "PAYMENT",
                String.valueOf(orderId),
                topics.getPaymentEvents(),
                "PaymentRefundedEvent",
                new PaymentRefundedEvent(orderId, userId, refund.getAmount(), ledgerTx.getId())
        );

        return toResponse(payment);
    }

    private PaymentResponse toResponse(Payment payment) {
        List<PaymentResponse.RefundItem> refunds = refundRepository.findByPaymentIdOrderByCreatedAtAsc(payment.getId())
                .stream()
                .map(r -> PaymentResponse.RefundItem.builder()
                        .id(r.getId())
                        .idempotencyKey(r.getIdempotencyKey())
                        .amount(r.getAmount())
                        .reason(r.getReason())
                        .ledgerTxId(r.getLedgerTxId())
                        .createdAt(r.getCreatedAt())
                        .build())
                .toList();

        return PaymentResponse.builder()
                .id(payment.getId())
                .orderId(payment.getOrderId())
                .status(payment.getStatus())
                .authorizedAmount(payment.getAuthorizedAmount())
                .capturedAmount(payment.getCapturedAmount())
                .refundedAmount(payment.getRefundedAmount())
                .currency(payment.getCurrency())
                .authLedgerTxId(payment.getAuthLedgerTxId())
                .captureLedgerTxId(payment.getCaptureLedgerTxId())
                .failureReason(payment.getFailureReason())
                .createdAt(payment.getCreatedAt())
                .updatedAt(payment.getUpdatedAt())
                .refunds(refunds)
                .build();
    }
}
