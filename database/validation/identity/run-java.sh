#!/usr/bin/env bash
# No ejecutado durante preparación. Requiere autorización para las escrituras de las pruebas.
set -euo pipefail
case "${LAB_SOURCE_BRANCH:-}:${IDENTITY_LAB_AUTHORIZED:-}" in
  feature/daniel-identity-users:pr22|feature/identity-app-integration:pr24|feature/purchases-app-integration:purchases|feature/smart-reminders-security:collections|feature/jesus-customers-crud:pr29-customers|feature/jesus-db-deployment:pr30-deployment|feature/commercial-transformation:pr31-commercial|feature/commercial-reports:pr33-reports|feature/ui-individual-debts:pr36-portfolio|feature/jesus-general-obligations:pr37-obligations|feature/jesus-commercial-startup:pr39-startup|feature/jesus-consistent-account-statement:pr40-account-statement|feature/jesus-account-statement-line-items:pr41-line-items|feature/financial-acceptance-baseline:financial-acceptance|feature/sale-actor-persistence:pr45-sale-actor|feature/commercial-sales-integration-acceptance:pr46-sales-acceptance) ;;
  *) echo "Rama sin autorización para el laboratorio" >&2; exit 2 ;;
esac
if [[ "${LAB_SCENARIO:-identity}" == commercial &&
      "${IDENTITY_LAB_AUTHORIZED:-}" != pr30-deployment &&
      "${IDENTITY_LAB_AUTHORIZED:-}" != pr31-commercial &&
      "${IDENTITY_LAB_AUTHORIZED:-}" != pr37-obligations &&
      "${IDENTITY_LAB_AUTHORIZED:-}" != pr36-portfolio &&
      "${IDENTITY_LAB_AUTHORIZED:-}" != pr39-startup &&
      "${IDENTITY_LAB_AUTHORIZED:-}" != pr45-sale-actor ]]; then
  echo "Escenario comercial sin autorización" >&2
  exit 2
fi
if [[ "${LAB_SCENARIO:-identity}" == sales-acceptance &&
      "${IDENTITY_LAB_AUTHORIZED:-}" != pr46-sales-acceptance ]]; then
  echo "El escenario sales-acceptance requiere autorización exclusiva del PR 46" >&2
  exit 2
fi
if [[ "${IDENTITY_LAB_AUTHORIZED:-}" == pr36-portfolio ]] &&
   [[ "${LAB_PR_NUMBER:-}" != 36 ||
      "${LAB_REPOSITORY:-}" != carloscamelo2008-lang/la-exclusiva-p3 ||
      ! "${LAB_SOURCE_HEAD:-}" =~ ^[0-9a-f]{40}$ ||
      "${LAB_SOURCE_HEAD:-}" != "${LAB_VERIFIED_HEAD:-}" ||
      "${LAB_EVENT:-}" != pull_request ||
      -n "${LAEXCLUSIVA_DB_URL:-}" || -n "${LAEXCLUSIVA_DB_PASSWORD:-}" ]]; then
  echo "El laboratorio requiere el HEAD verificado del PR 36" >&2
  exit 2
fi
if [[ "${IDENTITY_LAB_AUTHORIZED:-}" == pr39-startup ]] &&
   [[ "${LAB_PR_NUMBER:-}" != 39 ||
      "${LAB_REPOSITORY:-}" != carloscamelo2008-lang/la-exclusiva-p3 ||
      ! "${LAB_SOURCE_HEAD:-}" =~ ^[0-9a-f]{40}$ ||
      "${LAB_SOURCE_HEAD:-}" != "${LAB_VERIFIED_HEAD:-}" ||
      -n "${LAEXCLUSIVA_DB_URL:-}" || -n "${LAEXCLUSIVA_DB_PASSWORD:-}" ||
      ( "${LAB_EVENT:-}" != pull_request && "${LAB_EVENT:-}" != workflow_dispatch ) ]]; then
  echo "El laboratorio requiere el HEAD verificado del PR 39" >&2
  exit 2
fi
if [[ "${IDENTITY_LAB_AUTHORIZED:-}" == pr40-account-statement || "${IDENTITY_LAB_AUTHORIZED:-}" == pr41-line-items ]] &&
   [[ ( "${IDENTITY_LAB_AUTHORIZED:-}" == pr40-account-statement && "${LAB_PR_NUMBER:-}" != 40 ) ||
      ( "${IDENTITY_LAB_AUTHORIZED:-}" == pr41-line-items && "${LAB_PR_NUMBER:-}" != 41 ) ||
      "${LAB_REPOSITORY:-}" != carloscamelo2008-lang/la-exclusiva-p3 ||
      ! "${LAB_SOURCE_HEAD:-}" =~ ^[0-9a-f]{40}$ ||
      "${LAB_SOURCE_HEAD:-}" != "${LAB_VERIFIED_HEAD:-}" ||
      "${LAB_EVENT:-}" != pull_request || "${LAB_SCENARIO:-}" != application ||
      -n "${LAEXCLUSIVA_DB_URL:-}" || -n "${LAEXCLUSIVA_DB_PASSWORD:-}" ]]; then
  echo "El laboratorio requiere el HEAD verificado del PR correspondiente y el escenario application" >&2
  exit 2
fi
if [[ "${IDENTITY_LAB_AUTHORIZED:-}" == pr45-sale-actor ]] &&
   [[ "${LAB_PR_NUMBER:-}" != 45 || "${LAB_EVENT:-}" != pull_request ||
      ( "${LAB_SCENARIO:-}" != application && "${LAB_SCENARIO:-}" != commercial ) ||
      "${LAB_REPOSITORY:-}" != carloscamelo2008-lang/la-exclusiva-p3 ||
      ! "${LAB_SOURCE_HEAD:-}" =~ ^[0-9a-f]{40}$ ||
      "${LAB_SOURCE_HEAD:-}" != "${LAB_VERIFIED_HEAD:-}" ||
      -n "${LAEXCLUSIVA_DB_URL:-}" || -n "${LAEXCLUSIVA_DB_PASSWORD:-}" ]]; then
  echo "H1 requiere el HEAD verificado del PR 45 y un escenario autorizado" >&2
  exit 2
fi
if [[ "${IDENTITY_LAB_AUTHORIZED:-}" == pr46-sales-acceptance ]] &&
   [[ "${LAB_PR_NUMBER:-}" != 46 || "${LAB_EVENT:-}" != pull_request ||
      "${LAB_SCENARIO:-}" != sales-acceptance ||
      "${LAB_SOURCE_BRANCH:-}" != feature/commercial-sales-integration-acceptance ||
      "${LAB_REPOSITORY:-}" != carloscamelo2008-lang/la-exclusiva-p3 ||
      "${LAB_GITHUB_REF:-}" != refs/pull/46/merge ||
      ! "${LAB_SOURCE_HEAD:-}" =~ ^[0-9a-f]{40}$ ||
      "${LAB_SOURCE_HEAD:-}" != "${LAB_VERIFIED_HEAD:-}" ||
      -n "${LAEXCLUSIVA_DB_URL:-}" || -n "${LAEXCLUSIVA_DB_PASSWORD:-}" ||
      -n "${LAEXCLUSIVA_LAB_SECRET_FILE:-}" || -n "${PGHOST:-}" || -n "${PGPORT:-}" ||
      -n "${PGDATABASE:-}" || -n "${PGUSER:-}" || -n "${PGPASSWORD:-}" ||
      -n "${PGSERVICE:-}" || -n "${PGSERVICEFILE:-}" || -n "${PGPASSFILE:-}" ]]; then
  echo "El laboratorio requiere el HEAD verificado y el destino efímero exclusivo del PR 46" >&2
  exit 2
fi
if [[ "${LAEXCLUSIVA_TEST_DB_URL:-}" != "jdbc:postgresql://127.0.0.1:5432/la_exclusiva_test" ||
      "${LAEXCLUSIVA_DB_USER:-}" != "identity_validation_owner" ]]; then
  echo "Destino JDBC del laboratorio inválido" >&2
  exit 2
fi
java -version 2>&1 | grep -q 'version "17\.'
java -version 2>&1 | grep -q 'Temurin'
cp /source/pom.xml /workspace/
cp -a /source/src /source/database /source/docs /workspace/
mkdir -p /root/.m2/repository
cp -a /seed-repository/. /root/.m2/repository/
export LAEXCLUSIVA_DB_PASSWORD
LAEXCLUSIVA_DB_PASSWORD="$(cat /run/secrets/lab_password)"
# Sin set -x, contraseñas por argumentos, settings del host ni red para descargar dependencias.
mvn -version
if [[ -d /evidence ]]; then
  trap 'cp -a /workspace/target/surefire-reports /evidence/ 2>/dev/null && chmod -R a+rwX /evidence/surefire-reports || true' EXIT
fi
case "${LAB_SCENARIO:-identity}" in
  identity)
    mvn -o \
      '-Dtest=UserRepositoryJdbcPostgresIntegrationTest,UserSecurityVersionPostgresIntegrationTest,AccountInstancePostgresIntegrationTest,ActiveSellerConcurrencyPostgresIntegrationTest' \
      -Dlaexclusiva.test.postgres.users=true \
      -Dlaexclusiva.test.postgres.userSecurityVersion=true \
      -Dlaexclusiva.test.postgres.accountInstance=true test
    ;;
  application)
    mvn -o \
      '-Dtest=IdentityApplicationPostgresIntegrationTest,PurchaseWorkflowPostgresIntegrationTest,UserRepositoryJdbcPostgresIntegrationTest,UserSecurityVersionPostgresIntegrationTest,AccountInstancePostgresIntegrationTest,ActiveSellerConcurrencyPostgresIntegrationTest,CustomerDebtQueryJdbcPostgresIntegrationTest,CustomerSellerJdbcPostgresIntegrationTest,CustomerCollectionPostgresIntegrationTest,FinancialOperationsPostgresIntegrationTest,GeneralObligationsPostgresIntegrationTest,InventoryRepositoryJdbcPostgresIntegrationTest,JdbcSalesWorkflowPostgresIntegrationTest,ProductRepositoryJdbcPostgresIntegrationTest,SaleRepositoryJdbcPostgresIntegrationTest,SaleRequestIdentityPostgresIntegrationTest,StockMovementRepositoryJdbcPostgresIntegrationTest,CustomerCrudPostgresIntegrationTest,CustomerDuplicatePostgresIntegrationTest,CommercialReportQueryJdbcPostgresIntegrationTest' \
      -Dlaexclusiva.test.postgres.applicationServices=true \
      -Dlaexclusiva.test.postgres.users=true \
      -Dlaexclusiva.test.postgres.userSecurityVersion=true \
      -Dlaexclusiva.test.postgres.accountInstance=true \
      -Dlaexclusiva.test.postgres.collections=true \
      -Dlaexclusiva.test.postgres.commercialReports=true \
      test
    ;;
  financial)
    mvn -o \
      '-Dtest=FinancialOperationsPostgresIntegrationTest,GeneralObligationsPostgresIntegrationTest,JdbcSalesWorkflowPostgresIntegrationTest,CommercialReportQueryJdbcPostgresIntegrationTest,SaleRepositoryJdbcPostgresIntegrationTest,CustomerDebtQueryJdbcPostgresIntegrationTest' \
      -Dlaexclusiva.test.postgres.applicationServices=true \
      -Dlaexclusiva.test.postgres.commercialReports=true test
    ;;
  sales-acceptance)
    mvn -o \
      '-Dtest=JdbcSalesWorkflowPostgresIntegrationTest#concurrentSalesPersistDistinctActorsAndRetriesKeepHistoricalIdentity' \
      test
    ;;
  incomplete)
    mvn -o \
      '-Dtest=IncompleteIdentitySchemaPostgresIntegrationTest' \
      -Dlaexclusiva.test.postgres.incompleteIdentitySchema=true test
    ;;
  commercial)
    mvn -o \
      '-Dtest=PostgresStartupVerifierIntegrationTest,CommercialBootstrapPostgresIntegrationTest' \
      -Dlaexclusiva.test.postgres.commercialDeployment=true test
    ;;
  *)
    echo "Escenario de laboratorio inválido" >&2
    exit 2
    ;;
esac
