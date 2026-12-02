package com.laexclusiva.service;

import com.laexclusiva.model.CashCategory;
import com.laexclusiva.model.CashDirection;
import com.laexclusiva.model.CashMovement;
import com.laexclusiva.model.PaymentMethod;
import com.laexclusiva.model.Permission;
import com.laexclusiva.model.SupplierObligation;
import com.laexclusiva.model.SupplierObligationPayment;
import com.laexclusiva.model.UserSession;
import com.laexclusiva.persistence.jdbc.TransactionBoundary;
import com.laexclusiva.repository.CashMovementRepository;
import com.laexclusiva.repository.PurchaseOrderRepository.OrderWithLines;
import com.laexclusiva.repository.SupplierObligationRepository;
import com.laexclusiva.repository.UserRepository;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Objects;

/** Registra obligaciones y pagos de proveedor sin inferir deuda desde pedidos o recepciones. */
public final class SupplierObligationService {
    private final SupplierObligationRepository obligations;
    private final CashMovementRepository cash;
    private final SupplierService suppliers;
    private final PurchaseOrderService orders;
    private final UserRepository users;
    private final AuthorizationService authorization;
    private final TransactionBoundary transactions;
    private final Clock clock;

    public SupplierObligationService(SupplierObligationRepository obligations, CashMovementRepository cash,
            SupplierService suppliers, PurchaseOrderService orders, UserRepository users,
            AuthorizationService authorization, TransactionBoundary transactions, Clock clock) {
        this.obligations = Objects.requireNonNull(obligations);
        this.cash = Objects.requireNonNull(cash);
        this.suppliers = Objects.requireNonNull(suppliers);
        this.orders = Objects.requireNonNull(orders);
        this.users = Objects.requireNonNull(users);
        this.authorization = Objects.requireNonNull(authorization);
        this.transactions = Objects.requireNonNull(transactions);
        this.clock = Objects.requireNonNull(clock);
        authorization.requireSessionAuthority();
    }

    /** Registra un importe declarado por el negocio; la recepción no genera este asiento. */
    public SupplierObligation create(UserSession session, long supplierId, Long purchaseOrderId,
            String concept, BigDecimal originalAmount, String idempotencyKey) {
        return authorization.execute(session, Permission.MANAGE_SUPPLIER_PAYABLES, () -> {
            PurchaseActorResolver.Actor actor = PurchaseActorResolver.resolve(authorization, users, session);
            if (actor.userId() == null || actor.userId() <= 0) {
                throw new SecurityException("La obligación requiere una cuenta administradora persistida.");
            }
            var supplier = suppliers.findById(session, supplierId)
                    .orElseThrow(() -> new IllegalArgumentException("Seleccione un proveedor existente."));
            if (purchaseOrderId != null) {
                OrderWithLines order = orders.findById(session, purchaseOrderId)
                        .orElseThrow(() -> new IllegalArgumentException("El pedido asociado no existe."));
                if (order.order().supplierId() != supplierId) {
                    throw new IllegalArgumentException("El pedido seleccionado pertenece a otro proveedor.");
                }
            }
            String detail = requireText(concept, 240, "El concepto es obligatorio.");
            BigDecimal total = requireMoney(originalAmount);
            String key = requireKey(idempotencyKey);
            String fingerprint = FinancialRequestFingerprint.calculate("SUPPLIER_OBLIGATION_CREATE",
                    Long.toString(supplierId), purchaseOrderId == null ? "" : Long.toString(purchaseOrderId),
                    detail, total.toPlainString(), Long.toString(actor.userId()));
            return transactions.inTransaction(() -> {
                var proposed = new SupplierObligation(0, supplierId, supplier.name(), purchaseOrderId,
                        detail, total, BigDecimal.ZERO.setScale(2), actor.userId(), actor.username(),
                        LocalDateTime.now(clock), key, fingerprint);
                var inserted = obligations.insert(proposed);
                if (inserted.isPresent()) return inserted.get();
                SupplierObligation existing = obligations.findByIdempotencyKey(key)
                        .orElseThrow(() -> new IllegalStateException("No se confirmó la obligación registrada."));
                if (!existing.requestFingerprint().equals(fingerprint)) {
                    throw new IllegalArgumentException("La referencia de obligación ya se usó con otros datos.");
                }
                return existing;
            });
        });
    }

    /** Registra un abono y su egreso de Caja dentro de la misma transacción. */
    public SupplierObligationPayment pay(UserSession session, long obligationId, BigDecimal amount,
            PaymentMethod method, String idempotencyKey) {
        return authorization.execute(session, Permission.MANAGE_SUPPLIER_PAYABLES, () -> {
            PurchaseActorResolver.Actor actor = PurchaseActorResolver.resolve(authorization, users, session);
            if (actor.userId() == null || actor.userId() <= 0) {
                throw new SecurityException("El pago requiere una cuenta administradora persistida.");
            }
            if (obligationId <= 0 || method == null) {
                throw new IllegalArgumentException("Seleccione una obligación y un medio de pago.");
            }
            BigDecimal payment = requireMoney(amount);
            String key = requireKey(idempotencyKey);
            String fingerprint = FinancialRequestFingerprint.calculate("SUPPLIER_OBLIGATION_PAYMENT",
                    Long.toString(obligationId), payment.toPlainString(), method.name(), Long.toString(actor.userId()));
            return transactions.inTransaction(() -> {
                SupplierObligationPayment replay = replay(key, fingerprint);
                if (replay != null) return replay;
                SupplierObligation obligation = obligations.lock(obligationId)
                        .orElseThrow(SupplierObligationService::missing);
                // Revisa otra vez tras el bloqueo para recuperar escrituras concurrentes con la misma clave.
                replay = replay(key, fingerprint);
                if (replay != null) return replay;
                if (payment.compareTo(obligation.pendingAmount()) > 0) {
                    throw new IllegalArgumentException("El abono supera el saldo pendiente de la obligación.");
                }
                LocalDateTime paidAt = LocalDateTime.now(clock);
                String cashKey = "SUPPLIER_OBLIGATION_PAYMENT:" + key;
                String sourceReference = "obligation:" + obligationId + ":payment:" + key;
                CashMovement movement = new CashMovement(0, CashDirection.EXPENSE, CashCategory.SUPPLIER_PAYMENT,
                        payment, paidAt, "Abono a proveedor: " + obligation.supplierName() + " / obligación " + obligationId,
                        cashKey, "SUPPLIER_OBLIGATION_PAYMENT", sourceReference, actor.userId(), method);
                CashMovementRepository.SaveResult cashResult = cash.saveOnce(movement,
                        CashWorkflowJdbc.cashFingerprint(movement));
                if (!cashResult.inserted()) {
                    throw new IllegalStateException("Ya existe un egreso asociado sin un abono conciliado. "
                            + "No se repitió el pago; solicite conciliación administrativa.");
                }
                var proposed = new SupplierObligationPayment(0, obligationId, payment, method, actor.userId(),
                        actor.username(), paidAt, key, fingerprint, cashResult.movement().id());
                SupplierObligationPayment saved = obligations.insertPayment(proposed)
                        .orElseThrow(() -> new IllegalStateException("La referencia de pago ya está en uso."));
                obligations.addPaidAmount(obligationId, payment);
                return saved;
            });
        });
    }

    /** Consulta saldos y pagos en una misma instantánea para el libro de proveedores. */
    public List<SupplierObligation> findAll(UserSession session) {
        return authorization.execute(session, Permission.VIEW_SUPPLIER_PAYABLES, () ->
                transactions.inReadOnlyRepeatableRead(obligations::findAll));
    }

    /** Recupera el historial conciliado del abono de una obligación existente. */
    public List<SupplierObligationPayment> findPayments(UserSession session, long obligationId) {
        return authorization.execute(session, Permission.VIEW_SUPPLIER_PAYABLES, () ->
                transactions.inReadOnlyRepeatableRead(() -> {
                    obligations.find(obligationId).orElseThrow(SupplierObligationService::missing);
                    return obligations.findPayments(obligationId);
                }));
    }

    private SupplierObligationPayment replay(String key, String fingerprint) {
        var existing = obligations.findPaymentByIdempotencyKey(key).orElse(null);
        if (existing == null) return null;
        if (!existing.requestFingerprint().equals(fingerprint)) {
            throw new IllegalArgumentException("La referencia de pago ya se usó con otros datos.");
        }
        var movement = cash.findByIdempotencyKey("SUPPLIER_OBLIGATION_PAYMENT:" + key).orElse(null);
        if (movement == null || movement.movement().id() != existing.cashMovementId()
                || movement.movement().direction() != CashDirection.EXPENSE
                || movement.movement().category() != CashCategory.SUPPLIER_PAYMENT
                || movement.movement().amount().compareTo(existing.amount()) != 0
                || movement.movement().paymentMethod() != existing.paymentMethod()
                || !Objects.equals(movement.movement().userId(), existing.paidByUserId())
                || !"SUPPLIER_OBLIGATION_PAYMENT".equals(movement.movement().sourceType())
                || !("obligation:" + existing.obligationId() + ":payment:" + key)
                        .equals(movement.movement().sourceReference())
                || movement.fingerprint() == null || !movement.fingerprint().matches("[0-9a-f]{64}")) {
            throw new IllegalStateException("El abono y el egreso de Caja requieren conciliación administrativa.");
        }
        return existing;
    }

    private static BigDecimal requireMoney(BigDecimal value) {
        if (value == null || value.signum() <= 0) throw new IllegalArgumentException("El importe debe ser mayor que cero.");
        try {
            BigDecimal normalized = value.setScale(2, RoundingMode.UNNECESSARY);
            if (normalized.precision() > 19) throw new IllegalArgumentException("El importe supera NUMERIC(19,2).");
            return normalized;
        } catch (ArithmeticException failure) {
            throw new IllegalArgumentException("El importe admite máximo dos decimales.", failure);
        }
    }

    private static String requireText(String value, int max, String message) {
        if (value == null || value.isBlank()) throw new IllegalArgumentException(message);
        String normalized = value.trim();
        if (normalized.length() > max) throw new IllegalArgumentException("El texto supera " + max + " caracteres.");
        return normalized;
    }

    private static String requireKey(String key) {
        return requireText(key, 64, "La referencia de la operación es obligatoria.");
    }

    private static IllegalArgumentException missing() {
        return new IllegalArgumentException("No existe la obligación de proveedor seleccionada.");
    }
}
