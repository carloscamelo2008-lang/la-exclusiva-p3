package com.laexclusiva.repository.jdbc;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.laexclusiva.model.CommercialReportPeriod;
import com.laexclusiva.model.CommercialSalesReportFilter;
import com.laexclusiva.model.DailySalesReceiptsReportRow;
import com.laexclusiva.model.SalesBySellerProductReportRow;
import com.laexclusiva.model.UserAccount;
import com.laexclusiva.model.UserRole;
import com.laexclusiva.persistence.jdbc.DatabaseConfig;
import com.laexclusiva.persistence.jdbc.JdbcConnectionProvider;
import com.laexclusiva.persistence.jdbc.JdbcTransactionManager;
import com.laexclusiva.security.PasswordHasher;
import com.laexclusiva.service.CommercialReportingService;
import com.laexclusiva.ui.IdentityServices;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;

/** Verifica agregaciones y límites de fecha contra PostgreSQL en una base dedicada y aislada. */
class CommercialReportQueryJdbcPostgresIntegrationTest {
    private static final String RUN_PROPERTY = "laexclusiva.test.postgres.commercialReports";
    private static final String FINGERPRINT = "a".repeat(64);

    @Test
    void filtersSalesAndEffectiveReceiptsWithoutMultiplyingAmounts() {
        Assumptions.assumeTrue(Boolean.getBoolean(RUN_PROPERTY),
                "Omitida: el laboratorio PostgreSQL comercial no habilitó esta suite.");
        String testUrl = System.getenv(DatabaseConfig.TEST_URL_ENV);
        Assumptions.assumeTrue(testUrl != null && !testUrl.isBlank(),
                "Omitida: LAEXCLUSIVA_TEST_DB_URL no está configurada.");

        DatabaseConfig config = DatabaseConfig.fromTestEnvironment();
        JdbcConnectionProvider connections = new JdbcConnectionProvider(config);
        JdbcTransactionManager transactions = new JdbcTransactionManager(connections);
        CommercialReportQueryJdbc query = new CommercialReportQueryJdbc(connections, transactions);
        String token = UUID.randomUUID().toString().replace("-", "").substring(0, 16).toUpperCase();
        Fixture fixture = new Fixture(token);
        boolean created = false;
        boolean workerCreated = false;
        IdentityServices identity = null;
        Long workerId = null;
        try {
            transactions.inTransaction(() -> {
                fixture.assertIdsAreUnused(connections);
                fixture.insert(connections);
            });
            created = true;

            CommercialReportPeriod period = new CommercialReportPeriod(
                    LocalDate.of(2030, 1, 10), LocalDate.of(2030, 1, 11));
            List<SalesBySellerProductReportRow> allSales = query.salesBySellerAndProduct(
                    new CommercialSalesReportFilter(period, null, null));
            assertEquals(3, allSales.size());
            assertMoney("590.00", allSales.stream().map(SalesBySellerProductReportRow::invoicedTotal)
                    .reduce(BigDecimal.ZERO, BigDecimal::add));
            SalesBySellerProductReportRow sellerOneProductOne = allSales.stream()
                    .filter(row -> row.sellerId().equals(fixture.sellerOne)
                            && row.productId().equals(fixture.productOne))
                    .findFirst().orElseThrow();
            assertEquals(2, sellerOneProductOne.saleCount());
            assertEquals(3, sellerOneProductOne.unitsSold());
            assertMoney("300.00", sellerOneProductOne.invoicedTotal());

            List<SalesBySellerProductReportRow> filtered = query.salesBySellerAndProduct(
                    new CommercialSalesReportFilter(period, fixture.sellerOne, fixture.productOne));
            assertEquals(1, filtered.size());
            assertEquals(sellerOneProductOne, filtered.get(0));
            assertTrue(query.salesBySellerAndProduct(new CommercialSalesReportFilter(
                    new CommercialReportPeriod(LocalDate.of(2029, 1, 1), LocalDate.of(2029, 1, 2)),
                    null, null)).isEmpty(), "Un período sin ventas debe devolver cero filas.");

            List<DailySalesReceiptsReportRow> receipts = query.salesReceiptsByEffectiveDate(period);
            assertEquals(2, receipts.size());
            assertEquals(LocalDate.of(2030, 1, 10), receipts.get(0).effectiveDate());
            assertEquals(2, receipts.get(0).receiptCount());
            assertMoney("230.00", receipts.get(0).amount());
            assertEquals(LocalDate.of(2030, 1, 11), receipts.get(1).effectiveDate());
            assertEquals(2, receipts.get(1).receiptCount());
            assertMoney("220.00", receipts.get(1).amount());
            assertMoney("450.00", receipts.stream().map(DailySalesReceiptsReportRow::amount)
                    .reduce(BigDecimal.ZERO, BigDecimal::add));
            assertTrue(query.salesReceiptsByEffectiveDate(new CommercialReportPeriod(
                    LocalDate.of(2029, 1, 1), LocalDate.of(2029, 1, 2))).isEmpty(),
                    "Un período sin recaudos debe devolver cero filas.");

            transactions.inTransaction(() -> fixture.insertLargeQuantitySale(connections));
            SalesBySellerProductReportRow largeTotal = query.salesBySellerAndProduct(
                    new CommercialSalesReportFilter(period, fixture.sellerOne, fixture.productOne)).get(0);
            assertEquals(3, largeTotal.saleCount());
            assertEquals(2_400_000_003L, largeTotal.unitsSold(),
                    "La conversión a BIGINT debe ocurrir antes de multiplicar cantidad por presentación.");

            identity = IdentityServices.postgres(connections);
            String password = "Commercial-Reports-PG-Fixture-2026";
            UserAccount worker = new UserAccount(null, "rpt-worker-" + token.toLowerCase(),
                    PasswordHasher.hash(password), UserRole.WORKER, fixture.sellerOne);
            identity.users().save(worker);
            workerCreated = true;
            workerId = worker.getId();
            CommercialReportingService authorized = new CommercialReportingService(query, identity.authorization());
            var session = identity.authentication().createSession(worker.getUsername(), password).orElseThrow();
            List<SalesBySellerProductReportRow> workerRows = authorized.salesBySellerAndProduct(session,
                    new CommercialSalesReportFilter(period, null, null));
            assertEquals(2, workerRows.size());
            assertTrue(workerRows.stream().allMatch(row -> row.sellerId().equals(fixture.sellerOne)));
            assertThrows(SecurityException.class, () -> authorized.salesBySellerAndProduct(session,
                    new CommercialSalesReportFilter(period, fixture.sellerTwo, null)));
            assertThrows(SecurityException.class, () -> authorized.salesReceiptsByEffectiveDate(session, period));
        } finally {
            try {
                if (workerCreated) identity.users().delete(workerId.toString());
            } finally {
                if (created) fixture.cleanup(connections, transactions);
            }
        }
    }

    private static void assertMoney(String expected, BigDecimal actual) {
        assertEquals(0, new BigDecimal(expected).compareTo(actual));
    }

    private static final class Fixture {
        private final String sellerOne;
        private final String sellerTwo;
        private final String productOne;
        private final String productTwo;
        private final String customerId;
        private final String customerPhone;
        private final List<String> saleIds;
        private final List<String> cashKeys;

        private Fixture(String token) {
            sellerOne = "RPT-S1-" + token;
            sellerTwo = "RPT-S2-" + token;
            productOne = "RPT-P1-" + token;
            productTwo = "RPT-P2-" + token;
            customerId = "RPT-C-" + token;
            customerPhone = new BigInteger(token, 16).toString();
            saleIds = List.of("RPT-A-" + token, "RPT-B-" + token, "RPT-C-" + token,
                    "RPT-BEFORE-" + token, "RPT-AFTER-" + token, "RPT-LARGE-" + token);
            cashKeys = List.of("RPT-CASH-" + token + "-A1", "RPT-CASH-" + token + "-A2",
                    "RPT-CASH-" + token + "-B1", "RPT-CASH-" + token + "-C1",
                    "RPT-CASH-" + token + "-BEFORE", "RPT-CASH-" + token + "-AFTER");
        }

        private void assertIdsAreUnused(JdbcConnectionProvider provider) {
            assertAbsent(provider, "seller", "id", List.of(sellerOne, sellerTwo));
            assertAbsent(provider, "beer_product", "id", List.of(productOne, productTwo));
            assertAbsent(provider, "customer", "id", List.of(customerId));
            assertAbsent(provider, "customer", "phone", List.of(customerPhone));
            assertAbsent(provider, "sale", "id", saleIds);
            assertAbsent(provider, "cash_movement", "idempotency_key", cashKeys);
        }

        private void insert(JdbcConnectionProvider provider) {
            execute(provider, "INSERT INTO seller (id,name,phone,address) VALUES (?,?,?,?)",
                    sellerOne, "Vendedor reporte ficticio 1", "RPT-3000000001", "Dirección de prueba");
            execute(provider, "INSERT INTO seller (id,name,phone,address) VALUES (?,?,?,?)",
                    sellerTwo, "Vendedor reporte ficticio 2", "RPT-3000000002", "Dirección de prueba");
            execute(provider, "INSERT INTO beer_product (id,name,volume_ml,units_per_basket,container_type,container_group) VALUES (?,?,?,?,?,?)",
                    productOne, "Producto reporte ficticio 1", 330, 24, "NON_RETURNABLE_CAN", null);
            execute(provider, "INSERT INTO beer_product (id,name,volume_ml,units_per_basket,container_type,container_group) VALUES (?,?,?,?,?,?)",
                    productTwo, "Producto reporte ficticio 2", 250, 24, "NON_RETURNABLE_CAN", null);
            execute(provider, "INSERT INTO customer (id,name,phone,address,balance) VALUES (?,?,?,?,?)",
                    customerId, "Cliente reporte ficticio", customerPhone, "Dirección de prueba", new BigDecimal("140.00"));

            LocalDateTime start = LocalDateTime.of(2030, 1, 10, 0, 0);
            LocalDateTime end = LocalDateTime.of(2030, 1, 11, 23, 59, 59, 999_999_000);
            insertSale(provider, saleIds.get(0), start, sellerOne, customerId);
            insertLine(provider, saleIds.get(0), productOne, "UNIT", 2, 24, "100.00");
            insertLine(provider, saleIds.get(0), productTwo, "HALF_BASKET", 1, 24, "60.00");
            insertSale(provider, saleIds.get(1), start.plusHours(12), sellerOne, null);
            insertLine(provider, saleIds.get(1), productOne, "UNIT", 1, 24, "100.00");
            insertLine(provider, saleIds.get(1), productTwo, "UNIT", 1, 24, "30.00");
            insertSale(provider, saleIds.get(2), end, sellerTwo, null);
            insertLine(provider, saleIds.get(2), productOne, "UNIT", 1, 24, "200.00");
            insertSale(provider, saleIds.get(3), start.minusNanos(1_000), sellerOne, null);
            insertLine(provider, saleIds.get(3), productOne, "UNIT", 1, 24, "700.00");
            insertSale(provider, saleIds.get(4), LocalDateTime.of(2030, 1, 12, 0, 0), sellerTwo, null);
            insertLine(provider, saleIds.get(4), productOne, "UNIT", 1, 24, "900.00");

            insertPayment(provider, saleIds.get(0), "100.00", start.plusHours(8), "RPT-PAY-A1-" + sellerOne);
            insertPayment(provider, saleIds.get(0), "20.00", start.plusDays(1).plusHours(8), "RPT-PAY-A2-" + sellerOne);
            insertPayment(provider, saleIds.get(1), "130.00", start.plusHours(14), "RPT-PAY-B1-" + sellerOne);
            insertPayment(provider, saleIds.get(2), "200.00", end, "RPT-PAY-C1-" + sellerTwo);
            insertPayment(provider, saleIds.get(3), "700.00", start.minusHours(1), "RPT-PAY-BEFORE-" + sellerOne);
            insertPayment(provider, saleIds.get(4), "900.00", LocalDateTime.of(2030, 1, 12, 0, 0), "RPT-PAY-AFTER-" + sellerTwo);

            insertCash(provider, cashKeys.get(0), saleIds.get(0), "SALE_INITIAL", "SALE_INITIAL_PAYMENT", "100.00", start.plusHours(8));
            insertCash(provider, cashKeys.get(1), saleIds.get(0) + ":fixture-a2", "SALE_INSTALLMENT", "SALE_INSTALLMENT", "20.00", start.plusDays(1).plusHours(8));
            insertCash(provider, cashKeys.get(2), saleIds.get(1), "SALE_INITIAL", "SALE_INITIAL_PAYMENT", "130.00", start.plusHours(14));
            insertCash(provider, cashKeys.get(3), saleIds.get(2), "SALE_INITIAL", "SALE_INITIAL_PAYMENT", "200.00", end);
            insertCash(provider, cashKeys.get(4), saleIds.get(3), "SALE_INITIAL", "SALE_INITIAL_PAYMENT", "700.00", start.minusHours(1));
            insertCash(provider, cashKeys.get(5), saleIds.get(4), "SALE_INITIAL", "SALE_INITIAL_PAYMENT", "900.00", LocalDateTime.of(2030, 1, 12, 0, 0));
        }

        private void cleanup(JdbcConnectionProvider provider, JdbcTransactionManager transactions) {
            transactions.inTransaction(() -> {
                delete(provider, "cash_movement", "idempotency_key", cashKeys);
                delete(provider, "sale_payment", "sale_id", saleIds);
                delete(provider, "sale_line", "sale_id", saleIds);
                delete(provider, "sale", "id", saleIds);
                delete(provider, "customer", "id", List.of(customerId));
                delete(provider, "beer_product", "id", List.of(productOne, productTwo));
                delete(provider, "seller", "id", List.of(sellerOne, sellerTwo));
                return null;
            });
        }

        private void insertLargeQuantitySale(JdbcConnectionProvider provider) {
            LocalDateTime createdAt = LocalDateTime.of(2030, 1, 10, 18, 0);
            insertSale(provider, saleIds.get(5), createdAt, sellerOne, null);
            insertLine(provider, saleIds.get(5), productOne, "FULL_BASKET", 100_000_000, 24, "1.00");
        }

        private static void insertSale(JdbcConnectionProvider provider, String id, LocalDateTime createdAt,
                                       String sellerId, String customerId) {
            execute(provider, "INSERT INTO sale (id,created_at,seller_id,customer_id) VALUES (?,?,?,?)",
                    id, createdAt, sellerId, customerId);
        }

        private static void insertLine(JdbcConnectionProvider provider, String saleId, String productId,
                                       String presentation, int quantity, int basketSnapshot, String price) {
            execute(provider, """
                    INSERT INTO sale_line (sale_id,product_id,presentation_code,quantity,
                                           units_per_basket_snapshot,unit_price)
                    VALUES (?,?,?,?,?,?)
                    """, saleId, productId, presentation, quantity, basketSnapshot, new BigDecimal(price));
        }

        private void insertPayment(JdbcConnectionProvider provider, String saleId, String amount,
                                   LocalDateTime occurredAt, String key) {
            execute(provider, "INSERT INTO sale_payment (sale_id,amount,occurred_at,idempotency_key) VALUES (?,?,?,?)",
                    saleId, new BigDecimal(amount), occurredAt, key);
        }

        private void insertCash(JdbcConnectionProvider provider, String key, String reference, String source,
                                String category, String amount, LocalDateTime occurredAt) {
            execute(provider, """
                    INSERT INTO cash_movement
                        (direction,category,amount,occurred_at,description,idempotency_key,request_fingerprint,
                         source_type,source_reference,payment_method)
                    VALUES ('INCOME',?,?,?,?,?,?,?,?,'EFECTIVO')
                    """, category, new BigDecimal(amount), occurredAt, "Recaudo ficticio de reporte", key,
                    FINGERPRINT, source, reference);
        }

        private static void assertAbsent(JdbcConnectionProvider provider, String table, String column,
                                         List<String> values) {
            int count = provider.withConnection(connection -> {
                String sql = "SELECT COUNT(*) FROM " + table + " WHERE " + column + " IN ("
                        + String.join(",", Collections.nCopies(values.size(), "?")) + ")";
                try (PreparedStatement statement = connection.prepareStatement(sql)) {
                    for (int index = 0; index < values.size(); index++) statement.setString(index + 1, values.get(index));
                    try (ResultSet rows = statement.executeQuery()) {
                        if (!rows.next()) throw new SQLException("No se obtuvo el conteo del fixture.");
                        return rows.getInt(1);
                    }
                }
            });
            assertEquals(0, count, "El fixture aleatorio ya existía; no se debe tocar un registro ajeno.");
        }

        private static void execute(JdbcConnectionProvider provider, String sql, Object... values) {
            provider.withConnection(connection -> {
                try (PreparedStatement statement = connection.prepareStatement(sql)) {
                    for (int index = 0; index < values.length; index++) statement.setObject(index + 1, values[index]);
                    statement.executeUpdate();
                }
                return null;
            });
        }

        private static void delete(JdbcConnectionProvider provider, String table, String column, List<String> values) {
            String sql = "DELETE FROM " + table + " WHERE " + column + " IN ("
                    + String.join(",", Collections.nCopies(values.size(), "?")) + ")";
            provider.withConnection(connection -> {
                try (PreparedStatement statement = connection.prepareStatement(sql)) {
                    for (int index = 0; index < values.size(); index++) statement.setString(index + 1, values.get(index));
                    statement.executeUpdate();
                }
                return null;
            });
        }
    }
}
