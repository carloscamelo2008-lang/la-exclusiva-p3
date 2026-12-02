package com.laexclusiva.model;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/** Abono a proveedor y referencia al único egreso de Caja que lo respalda. */
public record SupplierObligationPayment(long id, long obligationId, BigDecimal amount, PaymentMethod paymentMethod,
                                        long paidByUserId, String paidByUsername, LocalDateTime paidAt,
                                        String idempotencyKey, String requestFingerprint, long cashMovementId) {
    public SupplierObligationPayment {
        if (id < 0 || obligationId <= 0 || amount == null || amount.signum() <= 0 || paymentMethod == null
                || paidByUserId <= 0 || paidByUsername == null || paidByUsername.isBlank()
                || paidByUsername.length() > 80 || paidAt == null
                || idempotencyKey == null || idempotencyKey.isBlank() || idempotencyKey.length() > 64
                || requestFingerprint == null || !requestFingerprint.matches("[0-9a-f]{64}")
                || cashMovementId <= 0) {
            throw new IllegalArgumentException("Los datos del abono al proveedor no son válidos.");
        }
    }
}
