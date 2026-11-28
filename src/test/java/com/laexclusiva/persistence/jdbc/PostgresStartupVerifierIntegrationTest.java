package com.laexclusiva.persistence.jdbc;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.laexclusiva.model.Customer;
import com.laexclusiva.repository.jdbc.CustomerRepositoryJdbc;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.Arrays;
import java.util.List;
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
        char[] password = (UUID.randomUUID().toString() + UUID.randomUUID()).toCharArray();
        try (Connection admin = new JdbcConnectionProvider(config).openConnection()) {
            assertTestDatabase(admin);
            admin.setAutoCommit(false);
            try (var statement = admin.createStatement()) {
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
                grantApplicationPermissions(admin, role, true);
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
                    }
                }
                new PostgresStartupVerifier(provider).verify();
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
    void acceptsNonSuperuserWithExactMinimumGrantsThroughV112() throws SQLException {
        DatabaseConfig config = testConfig();
        try (Connection connection = new JdbcConnectionProvider(config).openConnection()) {
            useApplicationRole(connection, true);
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
    void rejectsNonSuperuserWithoutInsertOnSalePayment() throws SQLException {
        DatabaseConfig config = testConfig();
        try (Connection connection = new JdbcConnectionProvider(config).openConnection()) {
            useApplicationRole(connection, false);
            var verifier = new PostgresStartupVerifier(new JdbcConnectionProvider(config, () -> connection));
            var failure = assertThrows(PostgresStartupVerifier.VerificationException.class, verifier::verify);
            assertEquals(PostgresStartupVerifier.Failure.INSUFFICIENT_PRIVILEGES, failure.getFailure());
            assertTrue(failure.getMessage().contains("INSERT sobre public.sale_payment"));
        }
    }

    private static DatabaseConfig testConfig() {
        assumeTrue(Boolean.getBoolean("laexclusiva.test.postgres.commercialDeployment"),
                "Esta verificación requiere una base aislada preparada con el instalador comercial.");
        String url = System.getenv(DatabaseConfig.TEST_URL_ENV);
        assumeTrue(url != null && !url.isBlank(), "Configure la base aislada la_exclusiva_test.");
        return DatabaseConfig.fromTestEnvironment();
    }

    private static void useApplicationRole(Connection connection, boolean grantPaymentInsert) throws SQLException {
        // CREATE ROLE, GRANT y SET LOCAL ROLE se revierten al cerrar sin confirmar.
        connection.setAutoCommit(false);
        assertTestDatabase(connection);
        String role = "startup_verifier_" + UUID.randomUUID().toString().replace("-", "");
        try (var statement = connection.createStatement()) {
            statement.execute("CREATE ROLE " + role + " NOLOGIN NOSUPERUSER NOINHERIT NOCREATEDB NOCREATEROLE");
            statement.execute("GRANT " + role + " TO CURRENT_USER");
            grantApplicationPermissions(connection, role, grantPaymentInsert);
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

    private static void grantApplicationPermissions(Connection connection, String role, boolean grantPaymentInsert)
            throws SQLException {
        try (var statement = connection.createStatement()) {
            statement.execute("GRANT USAGE ON SCHEMA public TO " + role);
            for (var entry : PostgresStartupVerifierTest.MINIMUM_GRANTS.entrySet()) {
                String grants = !grantPaymentInsert && entry.getKey().equals("sale_payment")
                        ? "SELECT" : String.join(", ", entry.getValue());
                statement.execute("GRANT " + grants + " ON public." + entry.getKey() + " TO " + role);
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
    }
}
