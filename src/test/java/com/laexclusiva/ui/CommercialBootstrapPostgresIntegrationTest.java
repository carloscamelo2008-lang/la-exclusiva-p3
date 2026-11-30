package com.laexclusiva.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.laexclusiva.model.AdministrativeAuditEvent;
import com.laexclusiva.model.UserRole;
import com.laexclusiva.persistence.jdbc.DatabaseConfig;
import com.laexclusiva.persistence.jdbc.JdbcConnectionProvider;
import com.laexclusiva.persistence.jdbc.JdbcTransactionManager;
import com.laexclusiva.persistence.jdbc.PostgresStartupVerifier;
import com.laexclusiva.repository.jdbc.AdministrativeAuditRepositoryJdbc;
import java.util.UUID;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

class CommercialBootstrapPostgresIntegrationTest {
    @Test
    void verifiedEmptyDatabaseBootstrapsAuditsAndAuthenticatesFirstAdministrator() throws Exception {
        assumeTrue(Boolean.getBoolean("laexclusiva.test.postgres.commercialDeployment"));
        assumeTrue(System.getenv(DatabaseConfig.TEST_URL_ENV) != null, "Configure la base aislada de pruebas.");
        var config = DatabaseConfig.fromTestEnvironment();
        var provider = new JdbcConnectionProvider(config);
        boolean testDatabase = provider.withConnection(connection -> {
            try (var statement = connection.createStatement();
                 var rows = statement.executeQuery("SELECT current_database() = 'la_exclusiva_test'")) {
                return rows.next() && rows.getBoolean(1);
            }
        });
        assumeTrue(testDatabase);
        new PostgresStartupVerifier(provider).verify();
        var audit = new AdministrativeAuditRepositoryJdbc(provider);
        var identity = IdentityServices.postgresForCommercial(provider, null, audit);
        assumeTrue(identity.needsInitialAdministrator(), "Use un clúster comercial desechable inicialmente vacío.");
        String username = "bootstrap-" + UUID.randomUUID();
        String otherUsername = username + "-other";
        String password = UUID.randomUUID().toString();
        var secondProvider = new JdbcConnectionProvider(config);
        var secondInstance = IdentityServices.postgresForCommercial(secondProvider, null,
                new AdministrativeAuditRepositoryJdbc(secondProvider));

        try {
            assertThrows(IllegalArgumentException.class, () -> identity.bootstrapInitialAdministrator(username, "corta"));
            assertTrue(identity.needsInitialAdministrator());
            boolean firstWon;
            var start = new CyclicBarrier(2);
            var executor = Executors.newFixedThreadPool(2);
            try {
                var first = executor.submit(() -> {
                    start.await(10, TimeUnit.SECONDS);
                    return identity.bootstrapInitialAdministrator(username, password);
                });
                var second = executor.submit(() -> {
                    start.await(10, TimeUnit.SECONDS);
                    return secondInstance.bootstrapInitialAdministrator(otherUsername, password);
                });
                firstWon = first.get(20, TimeUnit.SECONDS);
                assertEquals(!firstWon, second.get(20, TimeUnit.SECONDS));
            } finally {
                executor.shutdownNow();
                assertTrue(executor.awaitTermination(20, TimeUnit.SECONDS));
            }
            assertEquals(1, identity.users().findAll().size());
            assertFalse(secondInstance.needsInitialAdministrator());
            var session = secondInstance.authentication().createSession(
                    firstWon ? username : otherUsername, password).orElseThrow();
            assertEquals(UserRole.ADMINISTRATOR, secondInstance.authorization().currentPrincipal(session).role());
            long id = session.getAuthenticatedUserId();
            assertTrue(audit.find(null, null, 50).stream().anyMatch(event -> event.actorUserId() == id
                    && event.action() == AdministrativeAuditEvent.Action.USER_CREATED
                    && event.targetReference().equals(Long.toString(id))));
            var account = identity.users().findById(Long.toString(id)).orElseThrow();
            account.setActive(false);
            identity.users().update(account);
            assertFalse(secondInstance.needsInitialAdministrator(), "Las cuentas desactivadas impiden reabrir el alta.");
            assertFalse(secondInstance.bootstrapInitialAdministrator(firstWon ? otherUsername : username, password));
            assertEquals(1, identity.users().findAll().size());
        } finally {
            Stream.of(username, otherUsername).forEach(candidate -> identity.users().findByUsername(candidate).ifPresent(account ->
                    new JdbcTransactionManager(provider).inTransaction(() -> provider.withConnection(connection -> {
                        try (var statement = connection.prepareStatement(
                                "DELETE FROM public.administrative_audit_event WHERE actor_user_id = ?")) {
                            statement.setLong(1, account.getId());
                            statement.executeUpdate();
                        }
                        identity.users().delete(Long.toString(account.getId()));
                        return null;
                    }))));
        }
    }
}
