package com.laexclusiva.repository.jdbc;

import com.laexclusiva.model.CommercialReportPeriod;
import com.laexclusiva.model.CommercialSalesReportFilter;
import com.laexclusiva.model.DailySalesReceiptsReportRow;
import com.laexclusiva.model.SalesBySellerProductReportRow;
import com.laexclusiva.persistence.jdbc.JdbcConnectionProvider;
import com.laexclusiva.persistence.jdbc.JdbcTransactionManager;
import com.laexclusiva.repository.CommercialReportQuery;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

/** Consultas PostgreSQL de solo lectura para facturación y recaudos de ventas. */
public final class CommercialReportQueryJdbc implements CommercialReportQuery {
    private final JdbcConnectionProvider connections;
    private final JdbcTransactionManager transactions;

    /** Comparte la conexión y el coordinador JDBC de la composición PostgreSQL.
     * @param connections proveedor de conexiones compartido
     * @param transactions coordinador de lecturas consistentes
     * @throws IllegalArgumentException si falta una dependencia */
    public CommercialReportQueryJdbc(JdbcConnectionProvider connections, JdbcTransactionManager transactions) {
        if (connections == null || transactions == null) {
            throw new IllegalArgumentException("El proveedor y coordinador JDBC son obligatorios.");
        }
        this.connections = connections;
        this.transactions = transactions;
    }

    @Override
    public List<SalesBySellerProductReportRow> salesBySellerAndProduct(CommercialSalesReportFilter filter) {
        if (filter == null) throw new IllegalArgumentException("El filtro de ventas es obligatorio.");
        StringBuilder sql = new StringBuilder("""
                SELECT seller.id AS seller_id, seller.name AS seller_name,
                       product.id AS product_id, product.name AS product_name,
                       COUNT(DISTINCT sale.id) AS sale_count,
                       SUM(line.quantity::BIGINT * CASE line.presentation_code
                               WHEN 'UNIT' THEN 1::BIGINT
                               WHEN 'HALF_BASKET' THEN line.units_per_basket_snapshot::BIGINT / 2
                               WHEN 'FULL_BASKET' THEN line.units_per_basket_snapshot::BIGINT
                           END) AS units_sold,
                       SUM(line.unit_price * line.quantity) AS invoiced_total
                FROM sale sale
                JOIN seller seller ON seller.id = sale.seller_id
                JOIN sale_line line ON line.sale_id = sale.id
                JOIN beer_product product ON product.id = line.product_id
                WHERE sale.created_at >= ? AND sale.created_at < ?
                """);
        List<Object> parameters = new ArrayList<>();
        parameters.add(filter.period().startInclusive());
        parameters.add(filter.period().endExclusive());
        if (filter.sellerId() != null) {
            sql.append(" AND sale.seller_id = ?");
            parameters.add(filter.sellerId());
        }
        if (filter.productId() != null) {
            sql.append(" AND line.product_id = ?");
            parameters.add(filter.productId());
        }
        sql.append(" GROUP BY seller.id, seller.name, product.id, product.name"
                + " ORDER BY seller.name, seller.id, product.name, product.id");
        return transactions.inReadOnlyRepeatableRead(() -> connections.withConnection(connection -> {
            try (PreparedStatement statement = connection.prepareStatement(sql.toString())) {
                bind(statement, parameters);
                try (ResultSet rows = statement.executeQuery()) {
                    List<SalesBySellerProductReportRow> result = new ArrayList<>();
                    while (rows.next()) {
                        result.add(new SalesBySellerProductReportRow(rows.getString("seller_id"),
                                rows.getString("seller_name"), rows.getString("product_id"),
                                rows.getString("product_name"), rows.getLong("sale_count"),
                                rows.getLong("units_sold"), rows.getBigDecimal("invoiced_total")));
                    }
                    return List.copyOf(result);
                }
            }
        }));
    }

    @Override
    public List<DailySalesReceiptsReportRow> salesReceiptsByEffectiveDate(CommercialReportPeriod period) {
        if (period == null) throw new IllegalArgumentException("El período de recaudos es obligatorio.");
        return transactions.inReadOnlyRepeatableRead(() -> connections.withConnection(connection -> {
            String sql = """
                    SELECT CAST(occurred_at AS DATE) AS effective_date, COUNT(*) AS receipt_count,
                           SUM(amount) AS amount
                    FROM cash_movement
                    WHERE direction = 'INCOME'
                      AND category IN ('SALE_INITIAL_PAYMENT', 'SALE_INSTALLMENT')
                      AND source_type IN ('SALE_INITIAL', 'SALE_INSTALLMENT')
                      AND occurred_at >= ? AND occurred_at < ?
                    GROUP BY CAST(occurred_at AS DATE)
                    ORDER BY effective_date
                    """;
            try (PreparedStatement statement = connection.prepareStatement(sql)) {
                statement.setObject(1, period.startInclusive());
                statement.setObject(2, period.endExclusive());
                try (ResultSet rows = statement.executeQuery()) {
                    List<DailySalesReceiptsReportRow> result = new ArrayList<>();
                    while (rows.next()) {
                        LocalDate date = rows.getObject("effective_date", LocalDate.class);
                        result.add(new DailySalesReceiptsReportRow(date, rows.getLong("receipt_count"),
                                rows.getBigDecimal("amount")));
                    }
                    return List.copyOf(result);
                }
            }
        }));
    }

    private static void bind(PreparedStatement statement, List<Object> parameters) throws SQLException {
        for (int index = 0; index < parameters.size(); index++) {
            statement.setObject(index + 1, parameters.get(index));
        }
    }
}
