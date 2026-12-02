package com.laexclusiva.persistence.jdbc;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.laexclusiva.model.Customer;
import com.laexclusiva.repository.jdbc.CustomerRepositoryJdbc;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.postgresql.PGConnection;

class PostgresStartupVerifierIntegrationTest {
    @Test
    void authenticatesDirectlyAsNonOwnerAndPersistsCustomerAcrossConnections() throws SQLException {
        DatabaseConfig config = testConfig();
        String suffix = UUID.randomUUID().toString().replace("-", "");
        String role = "la_exclusiva_app_smoke_" + suffix;
        String customerId = "SMOKE-" + suffix;
        String imageProductId = "SMOKE-IMAGE-" + suffix;
        char[] password = (UUID.randomUUID().toString() + UUID.randomUUID()).toCharArray();
        try (Connection admin = new JdbcConnectionProvider(config).openConnection()) {
            assertTestDatabase(admin);
            assertInstalledMigrationHistory(admin);
            admin.setAutoCommit(false);
            try (var statement = admin.createStatement()) {
                try (var insert = admin.prepareStatement("""
                        INSERT INTO public.beer_product
                            (id, name, volume_ml, units_per_basket, container_type)
                        VALUES (?, 'Producto ficticio de smoke test', 330, 24, 'NON_RETURNABLE_CAN')
                        """)) {
                    insert.setString(1, imageProductId);
                    assertEquals(1, insert.executeUpdate());
                }
                statement.execute("CREATE ROLE " + role
                        + " LOGIN NOSUPERUSER NOINHERIT NOCREATEDB NOCREATEROLE NOREPLICATION NOBYPASSRLS");
                // pgJDBC envía un verificador SCRAM, sin interpolar la contraseña en SQL.
                try {
                    admin.unwrap(PGConnection.class).alterUserPassword(role, password.clone(), "scram-sha-256");
                } catch (SQLException failure) {
                    throw new SQLException("No se pudo configurar la credencial SCRAM del rol temporal.",
                            failure.getSQLState());
                }
                statement.execute("GRANT CONNECT ON DATABASE la_exclusiva_test TO " + role);
                grantApplicationPermissions(admin, role, null);
            }
            admin.commit();
            try {
                admin.setAutoCommit(true);
                var provider = new JdbcConnectionProvider(new DatabaseConfig(config.getUrl(), role, new String(password)));
                var incorrect = new JdbcConnectionProvider(new DatabaseConfig(config.getUrl(), role, UUID.randomUUID().toString()));
                var authenticationFailure = assertThrows(SQLException.class, () -> {
                    try (Connection ignored = incorrect.openConnection()) {
                        // Una configuración trust aceptaría esta conexión y haría fallar la prueba.
                    }
                });
                assertEquals("28P01", authenticationFailure.getSQLState());
                try (Connection application = provider.openConnection()) {
                    assertTestDatabase(application);
                    assertExactTableGrants(application);
                    try (var statement = application.createStatement();
                         var rows = statement.executeQuery("""
                                 SELECT session_user, current_user, r.rolsuper, r.rolcanlogin,
                                        (SELECT pg_get_userbyid(relowner) FROM pg_class
                                           WHERE oid = 'public.customer'::regclass)
                                 FROM pg_roles r WHERE r.rolname = current_user
                                 """)) {
                        assertTrue(rows.next());
                        assertEquals(role, rows.getString(1));
                        assertEquals(role, rows.getString(2));
                        assertFalse(rows.getBoolean(3));
                        assertTrue(rows.getBoolean(4));
                        assertFalse(role.equals(rows.getString(5)));
                    }
                    try (var statement = application.createStatement()) {
                        var denied = assertThrows(SQLException.class,
                                () -> statement.executeUpdate("DELETE FROM public.user_account WHERE false"));
                        assertEquals("42501", denied.getSQLState());
                        assertDeniedMutation(statement, "UPDATE public.stock_movement SET actor_user_id = actor_user_id WHERE false");
                        assertDeniedMutation(statement, "DELETE FROM public.stock_movement WHERE false");
                        assertDeniedMutation(statement, "UPDATE public.sale_payment SET amount = amount WHERE false");
                        assertDeniedMutation(statement, "DELETE FROM public.cash_movement WHERE false");
                        assertDeniedMutation(statement,
                                "UPDATE public.beer_product SET name = name WHERE id = '" + imageProductId + "'");
                        assertDeniedMutation(statement,
                                "UPDATE public.supplier_obligation SET original_amount = original_amount WHERE false");
                    }
                }
                new PostgresStartupVerifier(provider).verify();
                String imageReference = "a".repeat(64) + ".png";
                new ProductRepositoryJdbc(provider, new JdbcTransactionManager(provider))
                        .updateImageFilename(imageProductId, imageReference);
                try (Connection application = provider.openConnection();
                     var query = application.prepareStatement(
                             "SELECT image_filename FROM public.beer_product WHERE id = ?")) {
                    query.setString(1, imageProductId);
                    try (var rows = query.executeQuery()) {
                        assertTrue(rows.next());
                        assertEquals(imageReference, rows.getString(1),
                                "El rol aplicativo debe poder guardar y consultar la referencia de imagen.");
                    }
                }
                var customers = new CustomerRepositoryJdbc(provider);
                String phone = Long.toUnsignedString(UUID.randomUUID().getMostSignificantBits());
                customers.save(new Customer(customerId, "Cliente smoke PostgreSQL", phone, "Prueba aislada"));
                // Fuera de una transacción, cada operación del repositorio abre y cierra su conexión.
                var persisted = customers.findById(customerId);
                assertNotNull(persisted);
                assertEquals(customerId, persisted.getId());
                assertEquals(phone, persisted.getPhone());
            } finally {
                try (var statement = admin.createStatement()) {
                    try (var delete = admin.prepareStatement("DELETE FROM public.customer WHERE id = ?")) {
                        delete.setString(1, customerId);
                        delete.executeUpdate();
                    } finally {
                        try (var delete = admin.prepareStatement("DELETE FROM public.beer_product WHERE id = ?")) {
                            delete.setString(1, imageProductId);
                            delete.executeUpdate();
                        }
                        statement.execute("DROP OWNED BY " + role);
                        statement.execute("DROP ROLE IF EXISTS " + role);
                    }
                }
            }
        } finally {
            Arrays.fill(password, '\0');
        }
    }

    @Test
    void acceptsNonSuperuserWithExactMinimumGrantsThroughV118() throws SQLException {
        DatabaseConfig config = testConfig();
        try (Connection connection = new JdbcConnectionProvider(config).openConnection()) {
            useApplicationRole(connection, null);
            assertExactTableGrants(connection);
            try (var statement = connection.createStatement()) {
                // Comprueba que el permiso de columna basta para el bloqueo usado por el repositorio.
                statement.executeQuery("SELECT id FROM public.sale WHERE false FOR UPDATE").close();
            }
            assertDoesNotThrow(new PostgresStartupVerifier(
                    new JdbcConnectionProvider(config, () -> connection))::verify);
        }
    }

    @Test
    void rejectsNonSuperuserWithoutInsertOnPaymentOrAuditTable() throws SQLException {
        assertMissingInsert("sale_payment");
        assertMissingInsert("administrative_audit_event");
    }

    private void assertMissingInsert(String table) throws SQLException {
        DatabaseConfig config = testConfig();
        try (Connection connection = new JdbcConnectionProvider(config).openConnection()) {
            useApplicationRole(connection, table);
            var verifier = new PostgresStartupVerifier(new JdbcConnectionProvider(config, () -> connection));
            var failure = assertThrows(PostgresStartupVerifier.VerificationException.class, verifier::verify);
            assertEquals(PostgresStartupVerifier.Failure.INSUFFICIENT_PRIVILEGES, failure.getFailure());
            assertTrue(failure.getMessage().contains("INSERT sobre public." + table));
        }
    }

    private static DatabaseConfig testConfig() {
        assumeTrue(Boolean.getBoolean("laexclusiva.test.postgres.commercialDeployment"),
                "Esta verificación requiere una base aislada preparada con el instalador comercial.");
        String url = System.getenv(DatabaseConfig.TEST_URL_ENV);
        assumeTrue(url != null && !url.isBlank(), "Configure la base aislada la_exclusiva_test.");
        return DatabaseConfig.fromTestEnvironment();
    }

    private static void useApplicationRole(Connection connection, String tableWithoutInsert) throws SQLException {
        // CREATE ROLE, GRANT y SET LOCAL ROLE se revierten al cerrar sin confirmar.
        connection.setAutoCommit(false);
        assertTestDatabase(connection);
        String role = "startup_verifier_" + UUID.randomUUID().toString().replace("-", "");
        try (var statement = connection.createStatement()) {
            statement.execute("CREATE ROLE " + role + " NOLOGIN NOSUPERUSER NOINHERIT NOCREATEDB NOCREATEROLE");
            statement.execute("GRANT " + role + " TO CURRENT_USER");
            grantApplicationPermissions(connection, role, tableWithoutInsert);
            statement.execute("SET LOCAL ROLE " + role);
            try (var rows = statement.executeQuery(
                    "SELECT rolname, rolsuper FROM pg_catalog.pg_roles WHERE rolname = current_user")) {
                assertTrue(rows.next());
                assertEquals(role, rows.getString(1));
                assertFalse(rows.getBoolean(2));
            }
        }
    }

    private static void assertTestDatabase(Connection connection) throws SQLException {
        try (var statement = connection.createStatement();
             var rows = statement.executeQuery("SELECT current_database()")) {
            assertTrue(rows.next());
            assertEquals("la_exclusiva_test", rows.getString(1));
        }
    }

    private static void assertInstalledMigrationHistory(Connection connection) throws SQLException {
        Map<String, String> expected = new LinkedHashMap<>();
        expected.put("V001", "V001__initial_schema.sql");
        expected.put("V004", "V004__purchase_orders.sql");
        expected.put("V002", "V002__payment_idempotency.sql");
        expected.put("V100", "V100__sale_creation_idempotency.sql");
        expected.put("V101", "V101__general_debt_ledger.sql");
        expected.put("V102", "V102__cash_ledger.sql");
        expected.put("V103", "V103__enforce_sale_request_identity_coherence.sql");
        expected.put("V104", "V104__user_security_version.sql");
        expected.put("V105", "V105__unique_active_user_seller.sql");
        expected.put("V106", "V106__user_account_instance_identity.sql");
        expected.put("V107", "V107__customer_collection_preferences.sql");
        expected.put("V108", "V108__administrative_audit.sql");
        expected.put("V109", "V109__reminder_review_and_delivery_reconciliation.sql");
        expected.put("V110", "V110__customer_phone_uniqueness.sql");
        expected.put("V111", "V111__customer_credit_limit.sql");
        expected.put("V112", "V112__audit_actors_and_payment_methods.sql");
        expected.put("V113", "V113__retire_customer_credit_limit.sql");
        expected.put("V114", "V114__product_image_reference.sql");
        expected.put("V115", "V115__individual_general_obligations.sql");
        expected.put("V116", "V116__sale_line_historical_product_name.sql");
        expected.put("V117", "V117__sale_registered_by_user_id.sql");
        expected.put("V118", "V118__supplier_obligations_and_payments.sql");
        Map<String, String> installed = new LinkedHashMap<>();
        try (var statement = connection.createStatement();
             var rows = statement.executeQuery("SELECT version, script_name FROM public.schema_migration")) {
            while (rows.next()) {
                String previous = installed.put(rows.getString(1), rows.getString(2));
                assertNull(previous, "El instalador registró una migración duplicada.");
            }
        }
        assertEquals(expected, installed, "El instalador debe registrar exactamente las 22 versiones.");
    }

    private static void assertDeniedMutation(java.sql.Statement statement, String sql) throws SQLException {
        SQLException denied = assertThrows(SQLException.class, () -> statement.executeUpdate(sql));
        assertEquals("42501", denied.getSQLState(), "La matriz mínima debe rechazar: " + sql);
    }

    private static void grantApplicationPermissions(Connection connection, String role, String tableWithoutInsert)
            throws SQLException {
        try (var statement = connection.createStatement()) {
            statement.execute("GRANT USAGE ON SCHEMA public TO " + role);
            for (var entry : PostgresStartupVerifierTest.MINIMUM_GRANTS.entrySet()) {
                List<String> tablePrivileges = entry.getValue().stream()
                        .filter(privilege -> !privilege.startsWith("UPDATE ("))
                        .filter(privilege -> !entry.getKey().equals(tableWithoutInsert)
                                || !privilege.equals("INSERT"))
                        .toList();
                if (!tablePrivileges.isEmpty()) {
                    statement.execute("GRANT " + String.join(", ", tablePrivileges)
                            + " ON public." + entry.getKey() + " TO " + role);
                }
                for (String privilege : entry.getValue()) {
                    if (privilege.startsWith("UPDATE (")) {
                        String column = privilege.substring("UPDATE (".length(), privilege.length() - 1);
                        statement.execute("GRANT UPDATE (" + column + ") ON public." + entry.getKey()
                                + " TO " + role);
                    }
                }
            }
        }
    }

    private static void assertExactTableGrants(Connection connection) throws SQLException {
        try (var statement = connection.prepareStatement(
                "SELECT has_table_privilege(current_user, ?, ?)")) {
            for (var entry : PostgresStartupVerifierTest.MINIMUM_GRANTS.entrySet()) {
                statement.setString(1, "public." + entry.getKey());
                for (String permission : List.of("SELECT", "INSERT", "UPDATE", "DELETE")) {
                    statement.setString(2, permission);
                    try (var rows = statement.executeQuery()) {
                        assertTrue(rows.next());
                        assertEquals(entry.getValue().contains(permission), rows.getBoolean(1),
                                permission + " sobre public." + entry.getKey());
                    }
                }
            }
        }
        assertColumnPrivilege(connection, "public.beer_product", "image_filename", "UPDATE", true);
        assertColumnPrivilege(connection, "public.beer_product", "name", "UPDATE", false);
        assertColumnPrivilege(connection, "public.sale", "id", "UPDATE", true);
        assertColumnPrivilege(connection, "public.sale", "customer_id", "UPDATE", false);
        assertColumnPrivilege(connection, "public.supplier_obligation", "paid_amount", "UPDATE", true);
        assertColumnPrivilege(connection, "public.supplier_obligation", "original_amount", "UPDATE", false);
    }

    private static void assertColumnPrivilege(Connection connection, String table, String column,
                                              String privilege, boolean expected) throws SQLException {
        try (var statement = connection.prepareStatement(
                "SELECT has_column_privilege(current_user, ?, ?, ?)")) {
            statement.setString(1, table);
            statement.setString(2, column);
            statement.setString(3, privilege);
            try (var rows = statement.executeQuery()) {
                assertTrue(rows.next());
                assertEquals(expected, rows.getBoolean(1), privilege + " sobre " + table + "." + column);
            }
        }
    }
}
