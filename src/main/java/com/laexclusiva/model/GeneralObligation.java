package com.laexclusiva.model;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/** Obligación individual y saldo persistido. */
public record GeneralObligation(long id, String customerId, String concept, BigDecimal originalAmount,
                                BigDecimal pendingAmount, Status status, LocalDateTime createdAt,
                                long createdByUserId, String idempotencyKey) {
    public enum Status { OPEN, PAID }

    public GeneralObligation {
        if (id < 0 || customerId == null || customerId.isBlank() || concept == null || concept.isBlank()
                || originalAmount == null || originalAmount.signum() <= 0 || pendingAmount == null
                || pendingAmount.signum() < 0 || pendingAmount.compareTo(originalAmount) > 0
                || status == null || (status == Status.PAID) != (pendingAmount.signum() == 0)
                || createdAt == null || createdByUserId <= 0 || idempotencyKey == null || idempotencyKey.isBlank()) {
            throw new IllegalArgumentException("Los datos o el estado de la obligación no son válidos.");
        }
    }

    public GeneralObligation applyPayment(BigDecimal amount) {
        if (status != Status.OPEN || amount == null || amount.signum() <= 0 || amount.compareTo(pendingAmount) > 0) {
            throw new IllegalArgumentException("El abono requiere una obligación abierta y no puede superar su saldo.");
        }
        BigDecimal remaining = pendingAmount.subtract(amount);
        return new GeneralObligation(id, customerId, concept, originalAmount, remaining,
                remaining.signum() == 0 ? Status.PAID : Status.OPEN, createdAt, createdByUserId, idempotencyKey);
    }
}
