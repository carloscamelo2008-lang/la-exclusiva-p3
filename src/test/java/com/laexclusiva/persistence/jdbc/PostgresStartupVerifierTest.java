package com.laexclusiva.persistence.jdbc;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;

class PostgresStartupVerifierTest {
    static final Map<String, Set<String>> MINIMUM_GRANTS = Map.ofEntries(
            Map.entry("schema_migration", Set.of("SELECT")),
            Map.entry("customer_general_obligation", Set.of("SELECT", "INSERT", "UPDATE")),
            Map.entry("customer", Set.of("SELECT", "INSERT", "UPDATE", "DELETE")),
            Map.entry("user_account", Set.of("SELECT", "INSERT", "UPDATE")),
            Map.entry("seller", Set.of("SELECT", "INSERT", "UPDATE")),
            Map.entry("product_price", Set.of("SELECT", "INSERT", "UPDATE")),
            Map.entry("inventory_item", Set.of("SELECT", "INSERT", "UPDATE")),
            Map.entry("supplier", Set.of("SELECT", "INSERT", "UPDATE")),
            Map.entry("supplier_obligation", Set.of("SELECT", "INSERT", "UPDATE (paid_amount)")),
            Map.entry("supplier_obligation_payment", Set.of("SELECT", "INSERT")),
            Map.entry("purchase_order", Set.of("SELECT", "INSERT", "UPDATE")),
            Map.entry("purchase_order_line", Set.of("SELECT", "INSERT", "UPDATE")),
            Map.entry("customer_collection_profile", Set.of("SELECT", "INSERT", "UPDATE")),
            Map.entry("customer_collection_reminder", Set.of("SELECT", "INSERT", "UPDATE")),
            Map.entry("sale", Set.of("SELECT", "INSERT", "UPDATE (id)")),
            Map.entry("beer_product", Set.of("SELECT", "INSERT", "UPDATE (image_filename)")),
            Map.entry("sale_line", Set.of("SELECT", "INSERT")),
            Map.entry("sale_payment", Set.of("SELECT", "INSERT")),
            Map.entry("stock_movement", Set.of("SELECT", "INSERT")),
            Map.entry("cash_movement", Set.of("SELECT", "INSERT")),
            Map.entry("customer_general_debt_movement", Set.of("SELECT", "INSERT")),
            Map.entry("goods_receipt", Set.of("SELECT", "INSERT")),
            Map.entry("goods_receipt_line", Set.of("SELECT", "INSERT")),
            Map.entry("customer_collection_follow_up", Set.of("SELECT", "INSERT")),
            Map.entry("administrative_audit_event", Set.of("SELECT", "INSERT")));

    @Test
    void acceptsExactMinimumGrantsWithoutDeleteOnFinancialHistoryAndClosesConnection() {
        Fixture fixture = new Fixture();
        assertDoesNotThrow(fixture.verifier()::verify);
        assertTrue(fixture.closed.get());
    }

    @Test
    void rejectsEmptySchema() {
        Fixture fixture = new Fixture();
        fixture.columns.clear();
        assertFailure(fixture.verifier(), PostgresStartupVerifier.Failure.INCOMPATIBLE_SCHEMA);
    }

    @Test
    void rejectsSchemaWithoutMigrationHistory() {
        Fixture fixture = new Fixture();
        fixture.columns.remove("schema_migration");
        assertFailure(fixture.verifier(), PostgresStartupVerifier.Failure.INCOMPATIBLE_SCHEMA);
    }

    @Test
    void rejectsSchemaWithoutV113() {
        Fixture fixture = new Fixture();
        fixture.v113Applied = false;
        assertFailure(fixture.verifier(), PostgresStartupVerifier.Failure.INCOMPATIBLE_SCHEMA);
    }

    @Test
    void rejectsSchemaWithoutV114EvenIfV113IsApplied() {
        Fixture fixture = new Fixture();
        fixture.v114Applied = false;
        assertFailure(fixture.verifier(), PostgresStartupVerifier.Failure.INCOMPATIBLE_SCHEMA);
    }

    @Test
    void rejectsSchemaWithoutV115() {
        Fixture fixture = new Fixture();
        fixture.v115Applied = false;
        assertFailure(fixture.verifier(), PostgresStartupVerifier.Failure.INCOMPATIBLE_SCHEMA);
    }

    @Test
    void rejectsSchemaWithoutV116OrItsHistoricalNameColumn() {
        Fixture withoutVersion = new Fixture();
        withoutVersion.v116Applied = false;
        assertFailure(withoutVersion.verifier(), PostgresStartupVerifier.Failure.INCOMPATIBLE_SCHEMA);

        Fixture withoutColumn = new Fixture();
        withoutColumn.columns.get("sale_line").remove("historical_product_name");
        assertFailure(withoutColumn.verifier(), PostgresStartupVerifier.Failure.INCOMPATIBLE_SCHEMA);
    }

    @Test
    void rejectsSchemaWithoutSaleActorMigrationOrColumn() {
        Fixture withoutVersion = new Fixture();
        withoutVersion.v117Applied = false;
        assertFailure(withoutVersion.verifier(), PostgresStartupVerifier.Failure.INCOMPATIBLE_SCHEMA);

        Fixture withoutColumn = new Fixture();
        withoutColumn.columns.get("sale").remove("registered_by_user_id");
        assertFailure(withoutColumn.verifier(), PostgresStartupVerifier.Failure.INCOMPATIBLE_SCHEMA);
    }

    @Test
    void rejectsSchemaWithoutSupplierPayablesMigrationOrColumns() {
        Fixture withoutVersion = new Fixture();
        withoutVersion.v118Applied = false;
        assertFailure(withoutVersion.verifier(), PostgresStartupVerifier.Failure.INCOMPATIBLE_SCHEMA);

        Fixture withoutObligation = new Fixture();
        withoutObligation.columns.get("supplier_obligation").remove("paid_amount");
        assertFailure(withoutObligation.verifier(), PostgresStartupVerifier.Failure.INCOMPATIBLE_SCHEMA);

        Fixture withoutPaymentLink = new Fixture();
        withoutPaymentLink.columns.get("supplier_obligation_payment").remove("cash_movement_id");
        assertFailure(withoutPaymentLink.verifier(), PostgresStartupVerifier.Failure.INCOMPATIBLE_SCHEMA);
    }

    @Test
    void rejectsMissingCriticalColumn() {
        Fixture fixture = new Fixture();
        fixture.columns.get("customer").remove("legacy_credit_limit");
        assertFailure(fixture.verifier(), PostgresStartupVerifier.Failure.INCOMPATIBLE_SCHEMA);
    }

    @Test
    void rejectsLegacyCreditLimitColumnAfterV113() {
        Fixture fixture = new Fixture();
        fixture.columns.get("customer").add("credit_limit");
        var failure = assertFailure(fixture.verifier(), PostgresStartupVerifier.Failure.INCOMPATIBLE_SCHEMA);
        assertTrue(failure.getMessage().contains("customer.credit_limit"));
    }

    @Test
    void rejectsMissingProductImageColumnAfterV114() {
        Fixture fixture = new Fixture();
        fixture.columns.get("beer_product").remove("image_filename");
        assertFailure(fixture.verifier(), PostgresStartupVerifier.Failure.INCOMPATIBLE_SCHEMA);
    }

    @Test
    void rejectsMissingTablePrivileges() {
        Fixture fixture = new Fixture();
        fixture.grants.put("sale_payment", Set.of("SELECT"));
        var failure = assertFailure(fixture.verifier(), PostgresStartupVerifier.Failure.INSUFFICIENT_PRIVILEGES);
        assertTrue(failure.getMessage().contains("INSERT sobre public.sale_payment"));
    }

    @Test
    void rejectsMissingSaleRowLockPrivilege() {
        Fixture fixture = new Fixture();
        fixture.grants.put("sale", Set.of("SELECT", "INSERT"));
        var failure = assertFailure(fixture.verifier(), PostgresStartupVerifier.Failure.INSUFFICIENT_PRIVILEGES);
        assertTrue(failure.getMessage().contains("UPDATE (id) sobre public.sale"));
    }

    @Test
    void rejectsMissingProductImageColumnUpdatePrivilege() {
        Fixture fixture = new Fixture();
        fixture.grants.put("beer_product", Set.of("SELECT", "INSERT"));
        var failure = assertFailure(fixture.verifier(), PostgresStartupVerifier.Failure.INSUFFICIENT_PRIVILEGES);
        assertTrue(failure.getMessage().contains("UPDATE (image_filename) sobre public.beer_product"));
    }

    @Test
    void rejectsMissingSupplierObligationBalanceUpdatePrivilege() {
        Fixture fixture = new Fixture();
        fixture.grants.put("supplier_obligation", Set.of("SELECT", "INSERT"));
        var failure = assertFailure(fixture.verifier(), PostgresStartupVerifier.Failure.INSUFFICIENT_PRIVILEGES);
        assertTrue(failure.getMessage().contains("UPDATE (paid_amount) sobre public.supplier_obligation"));
    }

    @Test
    void rejectsUnreadableMigrationHistory() {
        Fixture fixture = new Fixture();
        fixture.historyReadable = false;
        assertFailure(fixture.verifier(), PostgresStartupVerifier.Failure.INSUFFICIENT_PRIVILEGES);
    }

    @Test
    void rejectsInvalidConnectionAndClosesIt() {
        Fixture fixture = new Fixture();
        fixture.valid = false;
        assertFailure(fixture.verifier(), PostgresStartupVerifier.Failure.CONNECTION_FAILED);
        assertTrue(fixture.closed.get());
    }

    @Test
    void sanitizesFailureToOpenConnection() {
        var verifier = verifier(() -> {
            throw new SQLException("Mensaje interno del controlador", "08001");
        });
        assertFailure(verifier, PostgresStartupVerifier.Failure.CONNECTION_FAILED);
    }

    private static PostgresStartupVerifier.VerificationException assertFailure(
            PostgresStartupVerifier verifier, PostgresStartupVerifier.Failure expected) {
        var failure = assertThrows(PostgresStartupVerifier.VerificationException.class, verifier::verify);
        assertEquals(expected, failure.getFailure());
        assertNull(failure.getCause());
        return failure;
    }

    private static PostgresStartupVerifier verifier(JdbcConnectionProvider.ConnectionFactory connection) {
        var config = new DatabaseConfig("jdbc:postgresql://localhost/la_exclusiva_test", "test", "unused");
        return new PostgresStartupVerifier(new JdbcConnectionProvider(config, connection));
    }

    private static final class Fixture {
        private final Map<String, Set<String>> columns = new LinkedHashMap<>();
        private final Map<String, Set<String>> grants = new LinkedHashMap<>(MINIMUM_GRANTS);
        private final AtomicBoolean closed = new AtomicBoolean();
        private boolean valid = true;
        private boolean v113Applied = true;
        private boolean v114Applied = true;
        private boolean v115Applied = true;
        private boolean v116Applied = true;
        private boolean v117Applied = true;
        private boolean v118Applied = true;
        private boolean historyReadable = true;

        private Fixture() {
            for (String table : MINIMUM_GRANTS.keySet()) {
                columns.put(table, new LinkedHashSet<>(Set.of("id")));
            }
            columns.get("schema_migration").add("version");
            columns.get("sale").add("registered_by_user_id");
            columns.get("sale_line").add("historical_product_name");
            columns.get("customer_general_obligation").addAll(Set.of("pending_amount", "status"));
            columns.get("supplier_obligation").addAll(Set.of("original_amount", "paid_amount"));
            columns.get("supplier_obligation_payment").add("cash_movement_id");
            columns.get("customer_general_debt_movement").add("obligation_id");
            columns.get("seller").add("active");
            columns.get("customer").add("legacy_credit_limit");
            columns.get("beer_product").add("image_filename");
            columns.get("sale_payment").add("received_by_user_id");
            columns.get("customer_general_debt_movement").add("received_by_user_id");
            columns.get("stock_movement").add("actor_user_id");
        }

        private PostgresStartupVerifier verifier() {
            return PostgresStartupVerifierTest.verifier(() -> proxy(Connection.class, (ignored, method, args) ->
                    switch (method.getName()) {
                        case "isValid" -> {
                            assertEquals(5, args[0]);
                            yield valid;
                        }
                        case "createStatement" -> statement();
                        case "close" -> {
                            closed.set(true);
                            yield null;
                        }
                        default -> throw new AssertionError(method);
                    }));
        }

        private Statement statement() {
            return proxy(Statement.class, (ignored, method, args) -> switch (method.getName()) {
                case "close", "setQueryTimeout" -> null;
                case "executeQuery" -> {
                    String sql = (String) args[0];
                    if (sql.contains("FROM pg_catalog.pg_class")) {
                        List<Object[]> catalogRows = new ArrayList<>();
                        columns.forEach((table, tableColumns) -> tableColumns.forEach(column -> {
                            Set<String> permissions = grants.get(table);
                            catalogRows.add(new Object[]{table, column,
                                    permissions.contains("SELECT"), permissions.contains("INSERT"),
                                    permissions.contains("UPDATE"), permissions.contains("DELETE"),
                                    column.equals("id") && permissions.contains("UPDATE (id)"),
                                    column.equals("image_filename") && permissions.contains("UPDATE (image_filename)"),
                                    column.equals("paid_amount") && permissions.contains("UPDATE (paid_amount)")});
                        }));
                        yield rows(catalogRows.toArray(Object[][]::new));
                    }
                    if (!sql.contains("FROM public.schema_migration")) {
                        throw new AssertionError(sql);
                    }
                    if (!historyReadable) {
                        throw new SQLException("Detalle interno", "42501");
                    }
                    yield rows(new Object[][]{{v113Applied && v114Applied && v115Applied && v116Applied
                            && v117Applied && v118Applied}});
                }
                default -> throw new AssertionError(method);
            });
        }

        private ResultSet rows(Object[][] values) {
            return proxy(ResultSet.class, new InvocationHandler() {
                private int row = -1;

                @Override
                public Object invoke(Object ignored, java.lang.reflect.Method method, Object[] args) {
                    return switch (method.getName()) {
                        case "next" -> ++row < values.length;
                        case "getString", "getBoolean" -> values[row][(int) args[0] - 1];
                        case "close" -> null;
                        default -> throw new AssertionError(method);
                    };
                }
            });
        }
    }

    private static <T> T proxy(Class<T> type, InvocationHandler handler) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, handler));
    }
}
