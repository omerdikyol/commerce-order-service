package com.commerce.orderservice.exception;

public class UnbalancedLedgerTransactionException extends RuntimeException {
    public UnbalancedLedgerTransactionException(String message) {
        super(message);
    }
}
