package com.laexclusiva.repository.jdbc;

import com.laexclusiva.model.GeneralObligation;
import com.laexclusiva.persistence.jdbc.JdbcConnectionProvider;
import com.laexclusiva.persistence.jdbc.JdbcTransactionManager;
import com.laexclusiva.repository.GeneralObligationRepository;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

public final class GeneralObligationRepositoryJdbc implements GeneralObligationRepository {
    private static final String TABLE = "public.customer_general_obligation";
    private static final String COLUMNS = """
            id, customer_id, concept, original_amount, pending_amount, status, created_at,
            created_by_user_id, idempotency_key
            """;
    private final JdbcConnectionProvider connections;
    private final JdbcTransactionManager transactions;

    public GeneralObligationRepositoryJdbc(JdbcConnectionProvider connections, JdbcTransactionManager transactions) {
        this.connections = Objects.requireNonNull(connections);
        this.transactions = Objects.requireNonNull(transactions);
    }

    @Override
    public Optional<GeneralObligation> insert(GeneralObligation obligation) {
        requireTransaction();
        return connections.withConnection(connection -> {
            try (var statement = connection.prepareStatement("""
                    INSERT INTO public.customer_general_obligation
                        (customer_id, concept, original_amount, pending_amount, status,
                         created_at, created_by_user_id, idempotency_key)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?)
                    ON CONFLICT (idempotency_key) DO NOTHING
                    RETURNING
                    """ + COLUMNS)) {
                statement.setString(1, obligation.customerId());
                statement.setString(2, obligation.concept());
                statement.setBigDecimal(3, obligation.originalAmount());
                statement.setBigDecimal(4, obligation.pendingAmount());
                statement.setString(5, obligation.status().name());
                statement.setObject(6, obligation.createdAt());
                statement.setLong(7, obligation.createdByUserId());
                statement.setString(8, obligation.idempotencyKey());
                try (var rows = statement.executeQuery()) {
                    return rows.next() ? Optional.of(map(rows)) : Optional.empty();
                }
            }
        });
    }

    @Override
    public Optional<GeneralObligation> find(long id) {
        return find(id, "");
    }

    @Override
    public Optional<GeneralObligation> lock(long id) {
        requireTransaction();
        return find(id, " FOR UPDATE");
    }

    private Optional<GeneralObligation> find(long id, String lockingClause) {
        return connections.withConnection(connection -> {
            try (var statement = connection.prepareStatement(
                    "SELECT " + COLUMNS + " FROM " + TABLE + " WHERE id = ?" + lockingClause)) {
                statement.setLong(1, id);
                try (var rows = statement.executeQuery()) {
                    return rows.next() ? Optional.of(map(rows)) : Optional.empty();
                }
            }
        });
    }

    @Override
    public void updatePending(GeneralObligation obligation) {
        requireTransaction();
        connections.withConnection(connection -> {
            try (var statement = connection.prepareStatement(
                    "UPDATE " + TABLE + " SET pending_amount = ?, status = ? WHERE id = ?")) {
                statement.setBigDecimal(1, obligation.pendingAmount());
                statement.setString(2, obligation.status().name());
                statement.setLong(3, obligation.id());
                if (statement.executeUpdate() != 1) {
                    throw new SQLException("No se actualizó la obligación general bloqueada.");
                }
            }
            return null;
        });
    }

    @Override
    public List<GeneralObligation> findByCustomer(String customerId) {
        return connections.withConnection(connection -> {
            try (var statement = connection.prepareStatement(
                    "SELECT " + COLUMNS + " FROM " + TABLE + " WHERE customer_id = ? ORDER BY id")) {
                statement.setString(1, customerId);
                try (var rows = statement.executeQuery()) {
                    List<GeneralObligation> result = new ArrayList<>();
                    while (rows.next()) result.add(map(rows));
                    return List.copyOf(result);
                }
            }
        });
    }

    private static GeneralObligation map(ResultSet row) throws SQLException {
        return new GeneralObligation(row.getLong("id"), row.getString("customer_id"), row.getString("concept"),
                row.getBigDecimal("original_amount"), row.getBigDecimal("pending_amount"),
                GeneralObligation.Status.valueOf(row.getString("status")),
                row.getObject("created_at", LocalDateTime.class), row.getLong("created_by_user_id"),
                row.getString("idempotency_key"));
    }

    private void requireTransaction() {
        if (!transactions.isTransactionActive()) {
            throw new IllegalStateException("La operación de cartera requiere una transacción JDBC activa.");
        }
    }
}
