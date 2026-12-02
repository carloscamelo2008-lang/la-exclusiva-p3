package com.laexclusiva.model;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/** Deuda registrada explícitamente con un proveedor, independiente de la recepción de inventario. */
public record SupplierObligation(long id, long supplierId, String supplierName, Long purchaseOrderId,
                                 String concept, BigDecimal originalAmount, BigDecimal paidAmount,
                                 long createdByUserId, String createdByUsername, LocalDateTime createdAt,
                                 String idempotencyKey, String requestFingerprint) {
    public enum Status { PENDING, PAID }

    public SupplierObligation {
        if (id < 0 || supplierId <= 0 || supplierName == null || supplierName.isBlank()
                || (purchaseOrderId != null && purchaseOrderId <= 0)
                || concept == null || concept.isBlank() || concept.length() > 240
                || originalAmount == null || originalAmount.signum() <= 0
                || paidAmount == null || paidAmount.signum() < 0 || paidAmount.compareTo(originalAmount) > 0
                || createdByUserId <= 0 || createdByUsername == null || createdByUsername.isBlank()
                || createdByUsername.length() > 80 || createdAt == null
                || idempotencyKey == null || idempotencyKey.isBlank() || idempotencyKey.length() > 64
                || requestFingerprint == null || !requestFingerprint.matches("[0-9a-f]{64}")) {
            throw new IllegalArgumentException("Los datos de la obligación del proveedor no son válidos.");
        }
    }

    /** @return importe pendiente, derivado de los valores registrados */
    public BigDecimal pendingAmount() { return originalAmount.subtract(paidAmount); }

    /** @return estado derivado del saldo, sin una bandera independiente que pueda quedar desactualizada */
    public Status status() { return pendingAmount().signum() == 0 ? Status.PAID : Status.PENDING; }
}
