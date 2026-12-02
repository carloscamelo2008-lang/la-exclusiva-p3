package com.laexclusiva.repository;

import com.laexclusiva.model.SupplierObligation;
import com.laexclusiva.model.SupplierObligationPayment;
import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;

/** Persiste saldos explícitos y abonos vinculados a egresos de Caja. */
public interface SupplierObligationRepository {
    Optional<SupplierObligation> insert(SupplierObligation obligation);
    Optional<SupplierObligation> find(long id);
    Optional<SupplierObligation> lock(long id);
    Optional<SupplierObligation> findByIdempotencyKey(String key);
    List<SupplierObligation> findAll();
    List<SupplierObligationPayment> findPayments(long obligationId);
    Optional<SupplierObligationPayment> findPaymentByIdempotencyKey(String key);
    Optional<SupplierObligationPayment> insertPayment(SupplierObligationPayment payment);
    void addPaidAmount(long obligationId, BigDecimal amount);
}
