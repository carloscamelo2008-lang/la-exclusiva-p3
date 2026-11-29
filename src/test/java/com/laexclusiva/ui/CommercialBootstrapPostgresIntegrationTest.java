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
import org.junit.jupiter.api.Test;

class CommercialBootstrapPostgresIntegrationTest {
    @Test
    void verifiedEmptyDatabaseBootstrapsAuditsAndAuthenticatesFirstAdministrator() {
        assumeTrue(Boolean.getBoolean("laexclusiva.test.postgres.commercialDeployment"));
        assumeTrue(System.getenv(DatabaseConfig.TEST_URL_ENV) != null, "Configure la base aislada de pruebas.");
        var provider = new JdbcConnectionProvider(DatabaseConfig.fromTestEnvironment());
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
        String password = UUID.randomUUID().toString();

        try {
            assertThrows(IllegalArgumentException.class, () -> identity.bootstrapInitialAdministrator(username, "corta"));
            assertTrue(identity.needsInitialAdministrator());
            assertTrue(identity.bootstrapInitialAdministrator(username, password));
            var secondInstance = IdentityServices.postgresForCommercial(provider, null, audit);
            assertFalse(secondInstance.needsInitialAdministrator());
            assertFalse(secondInstance.bootstrapInitialAdministrator(username + "-other", password));
            var session = secondInstance.authentication().createSession(username, password).orElseThrow();
            assertEquals(UserRole.ADMINISTRATOR, secondInstance.authorization().currentPrincipal(session).role());
            long id = session.getAuthenticatedUserId();
            assertTrue(audit.find(null, null, 50).stream().anyMatch(event -> event.actorUserId() == id
                    && event.action() == AdministrativeAuditEvent.Action.USER_CREATED
                    && event.targetReference().equals(Long.toString(id))));
            var account = identity.users().findById(Long.toString(id)).orElseThrow();
            account.setActive(false);
            identity.users().update(account);
            assertFalse(secondInstance.needsInitialAdministrator(), "Las cuentas desactivadas impiden reabrir el alta.");
        } finally {
            identity.users().findByUsername(username).ifPresent(account ->
                    new JdbcTransactionManager(provider).inTransaction(() -> provider.withConnection(connection -> {
                        try (var statement = connection.prepareStatement(
                                "DELETE FROM public.administrative_audit_event WHERE actor_user_id = ?")) {
                            statement.setLong(1, account.getId());
                            statement.executeUpdate();
                        }
                        identity.users().delete(Long.toString(account.getId()));
                        return null;
                    })));
        }
    }
}
