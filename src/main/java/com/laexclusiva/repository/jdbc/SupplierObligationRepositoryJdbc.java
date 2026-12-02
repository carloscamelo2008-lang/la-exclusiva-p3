package com.laexclusiva.repository.jdbc;

import com.laexclusiva.model.PaymentMethod;
import com.laexclusiva.model.SupplierObligation;
import com.laexclusiva.model.SupplierObligationPayment;
import com.laexclusiva.persistence.jdbc.JdbcConnectionProvider;
import com.laexclusiva.persistence.jdbc.JdbcTransactionManager;
import com.laexclusiva.repository.SupplierObligationRepository;
import java.math.BigDecimal;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/** Repositorio JDBC de obligaciones de proveedor; las escrituras dependen de la transacción exterior. */
public final class SupplierObligationRepositoryJdbc implements SupplierObligationRepository {
    private final JdbcConnectionProvider connections;
    private final JdbcTransactionManager transactions;

    public SupplierObligationRepositoryJdbc(JdbcConnectionProvider connections, JdbcTransactionManager transactions) {
        if (connections == null || transactions == null) {
            throw new IllegalArgumentException("El proveedor y el coordinador JDBC son obligatorios.");
        }
        this.connections = connections;
        this.transactions = transactions;
    }

    @Override public Optional<SupplierObligation> insert(SupplierObligation value) {
        String sql = """
                INSERT INTO supplier_obligation
                    (supplier_id, purchase_order_id, concept, original_amount, paid_amount,
                     created_by_user_id, created_by_username, created_at, idempotency_key, request_fingerprint)
                VALUES (?, ?, ?, ?, 0, ?, ?, ?, ?, ?)
                ON CONFLICT (idempotency_key) DO NOTHING
                RETURNING id
                """;
        return connections.withConnection(connection -> {
            Long insertedId = null;
            try (PreparedStatement statement = connection.prepareStatement(sql)) {
                statement.setLong(1, value.supplierId());
                statement.setObject(2, value.purchaseOrderId(), java.sql.Types.BIGINT);
                statement.setString(3, value.concept());
                statement.setBigDecimal(4, value.originalAmount());
                statement.setLong(5, value.createdByUserId());
                statement.setString(6, value.createdByUsername());
                statement.setObject(7, value.createdAt());
                statement.setString(8, value.idempotencyKey());
                statement.setString(9, value.requestFingerprint());
                try (ResultSet rows = statement.executeQuery()) {
                    if (!rows.next()) return Optional.empty();
                    insertedId = rows.getLong("id");
                }
            }
            return find(insertedId);
        });
    }

    @Override public Optional<SupplierObligation> find(long id) {
        return queryOne(selectSql() + " WHERE obligation.id = ?", statement -> statement.setLong(1, id));
    }

    @Override public Optional<SupplierObligation> lock(long id) {
        return queryOne(selectSql() + " WHERE obligation.id = ? FOR UPDATE OF obligation",
                statement -> statement.setLong(1, id));
    }

    @Override public Optional<SupplierObligation> findByIdempotencyKey(String key) {
        return queryOne(selectSql() + " WHERE obligation.idempotency_key = ?", statement -> statement.setString(1, key));
    }

    @Override public List<SupplierObligation> findAll() {
        return connections.withConnection(connection -> {
            try (PreparedStatement statement = connection.prepareStatement(selectSql()
                    + " ORDER BY obligation.created_at DESC, obligation.id DESC")) {
                try (ResultSet rows = statement.executeQuery()) {
                    List<SupplierObligation> result = new ArrayList<>();
                    while (rows.next()) result.add(mapObligation(rows));
                    return List.copyOf(result);
                }
            }
        });
    }

    @Override public List<SupplierObligationPayment> findPayments(long obligationId) {
        return connections.withConnection(connection -> {
            try (PreparedStatement statement = connection.prepareStatement(paymentSelect()
                    + " WHERE payment.obligation_id = ? ORDER BY payment.paid_at, payment.id")) {
                statement.setLong(1, obligationId);
                try (ResultSet rows = statement.executeQuery()) {
                    List<SupplierObligationPayment> result = new ArrayList<>();
                    while (rows.next()) result.add(mapPayment(rows));
                    return List.copyOf(result);
                }
            }
        });
    }

    @Override public Optional<SupplierObligationPayment> findPaymentByIdempotencyKey(String key) {
        return connections.withConnection(connection -> {
            try (PreparedStatement statement = connection.prepareStatement(paymentSelect()
                    + " WHERE payment.idempotency_key = ?")) {
                statement.setString(1, key);
                try (ResultSet rows = statement.executeQuery()) {
                    return rows.next() ? Optional.of(mapPayment(rows)) : Optional.empty();
                }
            }
        });
    }

    @Override public Optional<SupplierObligationPayment> insertPayment(SupplierObligationPayment value) {
        String sql = """
                INSERT INTO supplier_obligation_payment
                    (obligation_id, amount, payment_method, paid_by_user_id, paid_by_username, paid_at,
                     idempotency_key, request_fingerprint, cash_movement_id)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
                ON CONFLICT (idempotency_key) DO NOTHING
                RETURNING id
                """;
        return connections.withConnection(connection -> {
            try (PreparedStatement statement = connection.prepareStatement(sql)) {
                statement.setLong(1, value.obligationId());
                statement.setBigDecimal(2, value.amount());
                statement.setString(3, value.paymentMethod().name());
                statement.setLong(4, value.paidByUserId());
                statement.setString(5, value.paidByUsername());
                statement.setObject(6, value.paidAt());
                statement.setString(7, value.idempotencyKey());
                statement.setString(8, value.requestFingerprint());
                statement.setLong(9, value.cashMovementId());
                try (ResultSet rows = statement.executeQuery()) {
                    if (!rows.next()) return Optional.empty();
                    return findPaymentByIdempotencyKey(value.idempotencyKey());
                }
            }
        });
    }

    @Override public void addPaidAmount(long obligationId, BigDecimal amount) {
        transactions.inTransaction(() -> connections.withConnection(connection -> {
            try (PreparedStatement statement = connection.prepareStatement("""
                    UPDATE supplier_obligation
                    SET paid_amount = paid_amount + ?
                    WHERE id = ? AND paid_amount + ? <= original_amount
                    """)) {
                statement.setBigDecimal(1, amount);
                statement.setLong(2, obligationId);
                statement.setBigDecimal(3, amount);
                if (statement.executeUpdate() != 1) {
                    throw new IllegalArgumentException("El abono supera el saldo pendiente de la obligación.");
                }
                return null;
            }
        }));
    }

    private Optional<SupplierObligation> queryOne(String sql, Binder binder) {
        return connections.withConnection(connection -> {
            try (PreparedStatement statement = connection.prepareStatement(sql)) {
                binder.bind(statement);
                try (ResultSet rows = statement.executeQuery()) {
                    return rows.next() ? Optional.of(mapObligation(rows)) : Optional.empty();
                }
            }
        });
    }

    private static String selectSql() {
        return "SELECT obligation.id, obligation.supplier_id, supplier.name AS supplier_name, "
                + "obligation.purchase_order_id, obligation.concept, obligation.original_amount, obligation.paid_amount, "
                + "obligation.created_by_user_id, obligation.created_by_username, obligation.created_at, "
                + "obligation.idempotency_key, obligation.request_fingerprint "
                + "FROM supplier_obligation obligation JOIN supplier ON supplier.id = obligation.supplier_id";
    }

    private static String paymentSelect() {
        return "SELECT id, obligation_id, amount, payment_method, paid_by_user_id, paid_by_username, paid_at, "
                + "idempotency_key, request_fingerprint, cash_movement_id FROM supplier_obligation_payment payment";
    }

    private static SupplierObligation mapObligation(ResultSet rows) throws java.sql.SQLException {
        return new SupplierObligation(rows.getLong("id"), rows.getLong("supplier_id"), rows.getString("supplier_name"),
                rows.getObject("purchase_order_id", Long.class), rows.getString("concept"),
                rows.getBigDecimal("original_amount"), rows.getBigDecimal("paid_amount"),
                rows.getLong("created_by_user_id"), rows.getString("created_by_username"),
                rows.getObject("created_at", LocalDateTime.class), rows.getString("idempotency_key"),
                rows.getString("request_fingerprint").trim());
    }

    private static SupplierObligationPayment mapPayment(ResultSet rows) throws java.sql.SQLException {
        return new SupplierObligationPayment(rows.getLong("id"), rows.getLong("obligation_id"),
                rows.getBigDecimal("amount"), PaymentMethod.valueOf(rows.getString("payment_method")),
                rows.getLong("paid_by_user_id"), rows.getString("paid_by_username"),
                rows.getObject("paid_at", LocalDateTime.class), rows.getString("idempotency_key"),
                rows.getString("request_fingerprint").trim(), rows.getLong("cash_movement_id"));
    }

    @FunctionalInterface private interface Binder { void bind(PreparedStatement statement) throws java.sql.SQLException; }
}
