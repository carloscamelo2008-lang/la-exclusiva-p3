package com.laexclusiva.persistence.jdbc;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import static org.junit.jupiter.api.Assertions.*;

/** Verifica barreras del plan preparado; no valida sintaxis SQL, Docker ni ejecución PostgreSQL. */
class IdentityValidationPlanTest {
    @ParameterizedTest
    @ValueSource(strings = {"none", "rollback", "close"})
    void rollbackFixtureNeverHidesDriverCleanupFailure(String failureAt) {
        int[] calls = new int[4]; // operación, rollback, cierre, commit
        java.sql.Connection driver = (java.sql.Connection) java.lang.reflect.Proxy.newProxyInstance(
                getClass().getClassLoader(), new Class<?>[]{java.sql.Connection.class}, (proxy, method, args) -> {
                    return switch (method.getName()) {
                        case "setAutoCommit" -> null;
                        case "rollback" -> {
                            calls[1]++;
                            if (failureAt.equals("rollback")) throw new java.sql.SQLException("Driver fixture detail must stay private");
                            yield null;
                        }
                        case "close" -> {
                            calls[2]++;
                            if (failureAt.equals("close")) throw new java.sql.SQLException("Driver fixture detail must stay private");
                            yield null;
                        }
                        case "commit" -> { calls[3]++; yield null; }
                        default -> throw new AssertionError("Operación JDBC inesperada: " + method.getName());
                    };
                });
        var config = new DatabaseConfig("jdbc:postgresql://localhost:5432/la_exclusiva_test", "fixture", "unused");
        var provider = new JdbcConnectionProvider(config, () -> driver);
        Runnable fixture = () -> AccountInstancePostgresIntegrationTest.runRollbackFixture(
                new JdbcTransactionManager(provider), () -> calls[0]++);
        if (!failureAt.equals("none")) {
            AssertionError error = assertThrows(AssertionError.class, fixture::run);
            assertFalse(error.getMessage().contains("Driver fixture detail"));
        } else {
            fixture.run();
        }
        assertArrayEquals(new int[]{1, 1, 1, 0}, calls);
    }

    private static String asset(String name) throws Exception {
        return Files.readString(Path.of("database/validation/identity", name)).replace("\r\n", "\n");
    }

    @Test
    void laboratoryHasNoPersistentDataVolumeOrExternalNetworkAndRequiresImageAndSecret() throws Exception {
        String compose = asset("compose.yaml");
        assertFalse(compose.contains("ports:"));
        assertTrue(compose.contains("listen_addresses=127.0.0.1"));
        assertTrue(compose.contains("network_mode: service:postgres"));
        assertTrue(compose.contains("internal: true")); assertTrue(compose.contains("read_only: true"));
        assertTrue(compose.contains("tmpfs:\n      - /var/lib/postgresql"));
        assertTrue(compose.contains("LAEXCLUSIVA_PG18_IMAGE:?")); assertTrue(compose.contains("pull_policy: never"));
        assertTrue(compose.contains("LAEXCLUSIVA_LAB_SECRET_FILE:?"));
        assertFalse(compose.contains("docker-entrypoint-initdb.d")); assertFalse(compose.contains("network_mode: host"));
        String runner = asset("run-java.sh");
        assertTrue(runner.contains("mvn -o")); assertFalse(runner.contains("\nset -x"));
        assertTrue(runner.contains("grep -q 'Temurin'"));
        assertTrue(asset(".gitattributes").contains("*.sh text eol=lf"));
    }

    @Test
    void mavenCacheIsCopiedIntoTheJobSeedAndTestsRemainOffline() throws Exception {
        String lab = asset("actions-lab.py");
        assertTrue(lab.contains("source = Path.home() / \".m2\" / \"repository\""));
        assertTrue(lab.contains("destination = BASE / \"m2\" / \"repository\""));
        assertTrue(lab.contains("if entry.is_symlink():"));
        assertTrue(lab.contains("shutil.copytree(resolved_source, destination)"));
        assertTrue(lab.indexOf("    seed_maven_repository()") < lab.indexOf("    for cycle in (\"first\", \"repeat\")"));
        assertTrue(asset("compose.yaml").contains("target: /seed-repository\n        read_only: true"));
        String runner = asset("run-java.sh");
        assertTrue(runner.contains("cp -a /seed-repository/. /root/.m2/repository/"));
        assertTrue(runner.contains("mvn -o"));
        assertTrue(lab.contains("executed == expected_suites"));
    }

    @Test
    void customerPrRunsBothJdbcSuitesAndAppliesItsMigrationsInOrder() throws Exception {
        String runner = asset("run-java.sh");
        assertTrue(runner.contains("CustomerCrudPostgresIntegrationTest,CustomerDuplicatePostgresIntegrationTest"));
        String lab = asset("actions-lab.py");
        assertTrue(lab.contains("\"feature/jesus-customers-crud\": \"pr29-customers\""));
        String sql = asset("application.psql");
        int phone = sql.indexOf("\\ir ../../migrations/V110");
        int credit = sql.indexOf("\\ir ../../migrations/V111");
        int actors = sql.indexOf("\\ir ../../migrations/V112");
        int archivedCredit = sql.indexOf("\\ir ../../migrations/V113");
        int productImages = sql.indexOf("\\ir ../../migrations/V114");
        assertTrue(phone >= 0 && phone < credit && credit < actors && actors < archivedCredit
                && archivedCredit < productImages);
    }

    @Test
    void commercialSchemaVerifierCoversPostV113AndV114Contracts() throws Exception {
        String application = asset("application.psql");
        String validation = asset("validate.psql");
        assertTrue(application.contains("legacy_credit_limit=5000.00"));
        assertTrue(application.contains("V113 dejó visible el nombre retirado credit_limit"));
        assertTrue(application.contains("V114 no conservó la fila histórica sin fotografía"));
        assertTrue(validation.contains("\\ir ../../migrations/V113__retire_customer_credit_limit.sql"));
        assertTrue(validation.contains("\\ir ../../migrations/V114__product_image_reference.sql"));
        assertTrue(validation.contains("ck_beer_product_image_filename"));
        assertTrue(validation.contains("repeat('c', 64) || '.gif'"));
    }

    @Test
    void commercialInstallerAppliesAndRegistersTheTwentyTwoMigrationsThroughV118() throws Exception {
        String installer = Files.readString(Path.of("database/deployment/install.psql")).replace("\r\n", "\n");
        List<String> expected = List.of(
                "V001|V001__initial_schema.sql", "V004|V004__purchase_orders.sql",
                "V002|V002__payment_idempotency.sql", "V100|V100__sale_creation_idempotency.sql",
                "V101|V101__general_debt_ledger.sql", "V102|V102__cash_ledger.sql",
                "V103|V103__enforce_sale_request_identity_coherence.sql", "V104|V104__user_security_version.sql",
                "V105|V105__unique_active_user_seller.sql", "V106|V106__user_account_instance_identity.sql",
                "V107|V107__customer_collection_preferences.sql", "V108|V108__administrative_audit.sql",
                "V109|V109__reminder_review_and_delivery_reconciliation.sql",
                "V110|V110__customer_phone_uniqueness.sql", "V111|V111__customer_credit_limit.sql",
                "V112|V112__audit_actors_and_payment_methods.sql",
                "V113|V113__retire_customer_credit_limit.sql", "V114|V114__product_image_reference.sql",
                "V115|V115__individual_general_obligations.sql", "V116|V116__sale_line_historical_product_name.sql",
                "V117|V117__sale_registered_by_user_id.sql",
                "V118|V118__supplier_obligations_and_payments.sql");
        Matcher apply = Pattern.compile("^\\\\ir ../migrations/(V[^\\s]+\\.sql)$", Pattern.MULTILINE)
                .matcher(installer);
        List<String> applied = applyResults(apply);
        Matcher register = Pattern.compile("\\('([^']+)', '([^']+)'\\)").matcher(installer);
        List<String> registered = new java.util.ArrayList<>();
        while (register.find()) {
            registered.add(register.group(1) + "|" + register.group(2));
        }
        assertTrue(installer.contains("\\set ON_ERROR_STOP on"));
        assertTrue(installer.contains("esquema public vacío"));
        List<String> expectedApplied = expected.stream()
                .map(entry -> entry.substring(entry.indexOf('|') + 1))
                .toList();
        assertEquals(expectedApplied, applied);
        assertEquals(expected, registered);
    }

    @Test
    void saleActorLabRequiresPullRequest45AndVerifiedHead() throws Exception {
        String workflow = Files.readString(Path.of(".github/workflows/identity-postgres.yml"));
        String lab = asset("actions-lab.py");
        String runner = asset("run-java.sh");
        assertTrue(workflow.contains("github.event.pull_request.head.ref == 'feature/sale-actor-persistence'"));
        assertTrue(workflow.contains("github.event.pull_request.base.repo.full_name == github.repository) && 'pr45-sale-actor'"));
        assertTrue(lab.contains("\"feature/sale-actor-persistence\": \"pr45-sale-actor\""));
        assertTrue(lab.contains("checked_out != source_head"));
        assertTrue(workflow.contains("github.event.pull_request.number == 45 && github.ref == 'refs/pull/45/merge'"));
        assertTrue(lab.contains("payload.get(\"number\") != 45 or pr.get(\"number\") != 45"));
        assertTrue(lab.contains("LAB_PR_NUMBER=\"45\""));
        assertTrue(lab.contains("concurrentSalesPersistDistinctActorsAndRetriesKeepHistoricalIdentity"));
        assertTrue(runner.contains("IdentityApplicationPostgresIntegrationTest"));
        assertTrue(runner.contains("PostgresStartupVerifierIntegrationTest"));
        assertTrue(runner.contains("-Dlaexclusiva.test.postgres.commercialDeployment=true"));
        assertTrue(runner.contains("feature/sale-actor-persistence:pr45-sale-actor"));
        assertTrue(runner.contains("JdbcSalesWorkflowPostgresIntegrationTest"));
    }

    private static List<String> applyResults(Matcher matcher) {
        List<String> migrations = new java.util.ArrayList<>();
        while (matcher.find()) {
            migrations.add(matcher.group(1));
        }
        return migrations;
    }

    @Test
    void commercialPostgresLabAuthorizationIsScopedToItsPullRequestAndRunsV115Scenario() throws Exception {
        String lab = asset("actions-lab.py");
        String runner = asset("run-java.sh");
        String workflow = Files.readString(Path.of(".github/workflows/identity-postgres.yml"));
        assertTrue(lab.contains("cp -a /source/src /source/database /source/docs /source/.github ."),
                "La preparación del laboratorio debe incluir el workflow inspeccionado por esta prueba.");
        assertTrue(lab.contains("\"feature/commercial-transformation\": \"pr31-commercial\""));
        assertTrue(lab.contains("payload[\"number\"] != 31"));
        assertTrue(lab.contains("\"feature/commercial-reports\": \"pr33-reports\""));
        assertTrue(lab.contains("payload[\"number\"] != 33"));
        assertTrue(lab.contains("\"feature/jesus-commercial-startup\": \"pr39-startup\""));
        assertTrue(lab.contains("payload[\"number\"] != 39"));
        assertTrue(lab.contains("checked_out != source_head"));
        assertTrue(lab.contains("expected_authorization in (\"pr30-deployment\", \"pr31-commercial\", \"pr37-obligations\", \"pr39-startup\")"));
        assertTrue(runner.contains("feature/commercial-transformation:pr31-commercial"));
        assertTrue(runner.contains("feature/commercial-reports:pr33-reports"));
        assertTrue(runner.contains("feature/jesus-commercial-startup:pr39-startup"));
        assertTrue(runner.contains("PostgresStartupVerifierIntegrationTest,CommercialBootstrapPostgresIntegrationTest"));
        assertTrue(runner.contains("-Dlaexclusiva.test.postgres.commercialDeployment=true"));
        assertTrue(runner.contains("== commercial &&"));
        assertTrue(workflow.contains("github.event.pull_request.number == 31"));
        assertTrue(workflow.contains("github.event.pull_request.number == 33"));
        assertTrue(workflow.contains("github.event.pull_request.number == 39"));
        assertTrue(workflow.contains(".head.sha == $sha"));
        assertTrue(workflow.contains("refs/heads/feature/commercial-transformation"));
        assertTrue(workflow.contains("refs/heads/feature/commercial-reports"));
    }

    @Test
    void accountStatementLabRequiresExactPullRequestAndConcurrencyEvidence() throws Exception {
        String lab = asset("actions-lab.py");
        String runner = asset("run-java.sh");
        String workflow = Files.readString(Path.of(".github/workflows/identity-postgres.yml"));
        String branch = "feature/jesus-consistent-account-statement";
        String gate = "github.event.pull_request.number == 40 && github.event.pull_request.head.ref == '" + branch + "'";
        assertTrue(workflow.contains(gate));
        assertTrue(workflow.contains("(github.event_name == 'pull_request' && " + gate + ") && 'pr40-account-statement'"));
        assertFalse(workflow.contains("refs/heads/" + branch));
        assertTrue(lab.contains("\"" + branch + "\": \"pr40-account-statement\""));
        assertTrue(lab.contains("\"pr40-account-statement\": 40"));
        assertTrue(lab.contains("payload[\"number\"] != STATEMENT_PRS[expected_authorization]"));
        assertTrue(lab.contains("event != \"pull_request\" or ENV.get(\"LAEXCLUSIVA_DB_URL\")"));
        assertTrue(lab.contains("checked_out != source_head"));
        assertTrue(lab.contains("unix:///var/run/docker.sock"));
        assertTrue(lab.contains("accountStatementKeepsOneSnapshotWhileConcurrentPaymentsCommit"));
        assertTrue(lab.contains("(\"failures\", \"errors\", \"skipped\")"));
        assertTrue(runner.contains(branch + ":pr40-account-statement"));
        assertTrue(runner.contains("\"${LAB_PR_NUMBER:-}\" != 40"));
        assertTrue(runner.contains("\"${LAB_SOURCE_HEAD:-}\" != \"${LAB_VERIFIED_HEAD:-}\""));
        assertTrue(runner.contains("\"${LAB_SCENARIO:-}\" != application"));
        assertTrue(runner.contains("GeneralObligationsPostgresIntegrationTest"));
    }

    @Test
    void lineItemsLabRequiresPr41AndBothStatementTestCases() throws Exception {
        String lab = asset("actions-lab.py");
        String runner = asset("run-java.sh");
        String workflow = Files.readString(Path.of(".github/workflows/identity-postgres.yml"));
        String branch = "feature/jesus-account-statement-line-items";
        String gate = "github.event.pull_request.number == 41 && github.event.pull_request.head.ref == '" + branch + "'";
        assertTrue(workflow.contains(gate));
        assertTrue(workflow.contains("(github.event_name == 'pull_request' && " + gate + ") && 'pr41-line-items'"));
        assertFalse(workflow.contains("refs/heads/" + branch));
        assertTrue(lab.contains("\"" + branch + "\": \"pr41-line-items\""));
        assertTrue(lab.contains("\"pr41-line-items\": 41"));
        assertTrue(lab.contains("accountStatementDoesNotReplacePersistedLineValuesWithCatalogEdits"));
        assertTrue(lab.contains("accountStatementKeepsOneSnapshotWhileConcurrentPaymentsCommit"));
        assertTrue(lab.contains("assert all(totals[key] == 0 for key in (\"failures\", \"errors\", \"skipped\"))"));
        assertTrue(runner.contains(branch + ":pr41-line-items"));
        assertTrue(runner.contains("== pr41-line-items && \"${LAB_PR_NUMBER:-}\" != 41"));
        assertTrue(runner.contains("\"${LAB_SCENARIO:-}\" != application"));
    }

    @Test
    void customerCreditRetirementPreservesValuesWithoutDeletingRows() throws Exception {
        String migration = Files.readString(Path.of(
                "database/migrations/V113__retire_customer_credit_limit.sql"));
        assertTrue(migration.contains("RENAME COLUMN credit_limit TO legacy_credit_limit"));
        assertTrue(migration.contains("RENAME CONSTRAINT ck_customer_credit_limit TO ck_customer_legacy_credit_limit"));
        assertTrue(migration.contains("COMMENT ON COLUMN customer.legacy_credit_limit"));
        assertFalse(migration.toUpperCase(java.util.Locale.ROOT).contains("DROP "));
        assertFalse(migration.toUpperCase(java.util.Locale.ROOT).contains("DELETE "));
        assertFalse(migration.toUpperCase(java.util.Locale.ROOT).contains("TRUNCATE"));
    }

    @Test
    void productImageMigrationAddsOnlyAnOptionalValidatedReference() throws Exception {
        String migration = Files.readString(Path.of("database/migrations/V114__product_image_reference.sql"));
        assertTrue(migration.indexOf("BEGIN;") < migration.indexOf("ALTER TABLE beer_product"));
        assertTrue(migration.contains("ADD COLUMN image_filename VARCHAR(68)"));
        assertTrue(migration.contains("image_filename IS NULL OR image_filename ~"));
        assertTrue(migration.indexOf("COMMENT ON COLUMN beer_product.image_filename") < migration.lastIndexOf("COMMIT;"));
        assertFalse(migration.toUpperCase(java.util.Locale.ROOT).contains("DROP "));
        assertFalse(migration.toUpperCase(java.util.Locale.ROOT).contains("DELETE "));
        assertFalse(migration.toUpperCase(java.util.Locale.ROOT).contains("TRUNCATE"));
    }

    @Test
    void guardPrecedesEveryMigrationAndHistoricalAccountsPrecedeBackfill() throws Exception {
        String sql = asset("validate.psql");
        assertTrue(sql.indexOf("\\ir guard.psql") < sql.indexOf("\\ir ../../migrations/"));
        assertTrue(sql.contains("Se requiere public vacío"));
        int base = sql.indexOf("\\ir ../../migrations/V001");
        int fixture = sql.indexOf("INSERT INTO public.user_account");
        int version = sql.indexOf("\\ir ../../migrations/V104");
        int seller = sql.indexOf("\\ir ../../migrations/V105");
        int instance = sql.indexOf("\\ir ../../migrations/V106");
        assertTrue(base < fixture && fixture < version && version < seller && seller < instance);
        assertFalse(sql.contains("TRUNCATE")); assertFalse(sql.contains("DROP DATABASE"));
    }

    @Test
    void sqlGuardRequiresDedicatedClusterDatabaseUserAndPostgresVersion() throws Exception {
        String guard = asset("guard.psql");
        assertTrue(guard.contains("\\set ON_ERROR_STOP on"));
        assertTrue(guard.contains("current_database() <> 'la_exclusiva_test'"));
        assertTrue(guard.contains("current_user <> 'identity_validation_owner'"));
        assertTrue(guard.contains("current_setting('cluster_name') <> 'laexclusiva-identity-validation'"));
        assertTrue(guard.contains("/ 10000 <> 18")); assertTrue(guard.contains("'origin'"));
    }

    @Test
    void preparedAssertionsCoverBackfillRollbackAndTargetedUniquenessFailure() throws Exception {
        String sql = asset("validate.psql");
        assertTrue(sql.contains("count(DISTINCT account_instance_id)"));
        assertTrue(sql.contains("ROLLBACK;")); assertTrue(sql.contains("EXCEPTION WHEN check_violation"));
        assertTrue(sql.contains("GET STACKED DIAGNOSTICS index_name=CONSTRAINT_NAME"));
        assertTrue(sql.contains("index_name <> 'uq_user_account_active_seller'"));
        assertTrue(sql.contains("i.account_instance_id IS DISTINCT FROM a.account_instance_id"));
    }

    @Test
    void conservativeIndexPredicateAcceptsOnlyExpectedStructure() {
        assertTrue(AccountInstancePostgresIntegrationTest.expectedSellerPredicate("((active = true) AND (seller_id IS NOT NULL))"));
        assertFalse(AccountInstancePostgresIntegrationTest.expectedSellerPredicate(null));
        assertFalse(AccountInstancePostgresIntegrationTest.expectedSellerPredicate("true"));
        assertFalse(AccountInstancePostgresIntegrationTest.expectedSellerPredicate("active = true OR seller_id IS NOT NULL"));
        assertFalse(AccountInstancePostgresIntegrationTest.expectedSellerPredicate("active = true AND seller_id IS NOT NULL OR true"));
    }
    @Test
    void portfolioLaboratoryIsLimitedToPr36AndKeepsFinancialAndStartupSuites() throws Exception {
        String workflow = Files.readString(Path.of(".github/workflows/identity-postgres.yml"));
        String lab = asset("actions-lab.py");
        String runner = asset("run-java.sh");
        assertTrue(workflow.contains("github.event.pull_request.number == 36 &&"));
        assertTrue(workflow.contains("github.ref == 'refs/pull/36/merge'"));
        assertFalse(workflow.substring(workflow.indexOf("  push:"), workflow.indexOf("  pull_request:")).contains("ui-individual-debts"));
        assertFalse(workflow.contains("pull_request_target"));
        assertTrue(workflow.contains("persist-credentials: false"));
        assertTrue(workflow.contains("test-pr36-authorization.py"));
        assertTrue(workflow.contains("if: always()"));
        assertTrue(lab.contains("payload.get(\"number\") != 36"));
        assertTrue(lab.contains("pr.get(\"state\") != \"open\""));
        assertTrue(lab.contains("ENV.get(\"GITHUB_REF\") != \"refs/pull/36/merge\""));
        assertTrue(lab.contains("El checkout no coincide con el HEAD autorizado del PR 36."));
        assertTrue(lab.contains("endpoint != \"unix:///var/run/docker.sock\""));
        assertTrue(lab.contains("LAB_PR_NUMBER=\"36\", LAB_VERIFIED_HEAD=checked_out"));
        assertTrue(runner.contains("feature/ui-individual-debts:pr36-portfolio"));
        assertTrue(runner.contains("El laboratorio requiere el HEAD verificado del PR 36"));
        assertTrue(runner.contains("FinancialOperationsPostgresIntegrationTest"));
        assertTrue(runner.contains("GeneralObligationsPostgresIntegrationTest"));
        assertTrue(runner.contains("JdbcSalesWorkflowPostgresIntegrationTest"));
        assertTrue(runner.contains("PostgresStartupVerifierIntegrationTest,CommercialBootstrapPostgresIntegrationTest"));
        assertTrue(lab.contains("executed == expected_suites"));
        assertTrue(lab.contains("all(totals[key] == 0 for key in (\"failures\", \"errors\", \"skipped\"))"));
    }
}
