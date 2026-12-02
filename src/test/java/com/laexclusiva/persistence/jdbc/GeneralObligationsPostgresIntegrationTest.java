package com.laexclusiva.persistence.jdbc;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.laexclusiva.model.BeerProduct;
import com.laexclusiva.model.ContainerType;
import com.laexclusiva.model.Customer;
import com.laexclusiva.model.Sale;
import com.laexclusiva.model.SaleLine;
import com.laexclusiva.model.SalePresentation;
import com.laexclusiva.model.Seller;
import com.laexclusiva.model.CustomerAccountStatement;
import com.laexclusiva.model.CustomerAccountStatement.CreditSaleLine;
import com.laexclusiva.model.GeneralDebtMovement;
import com.laexclusiva.model.GeneralDebtMovementType;
import com.laexclusiva.model.SalePayment;
import com.laexclusiva.model.GeneralObligation;
import com.laexclusiva.model.PaymentMethod;
import com.laexclusiva.model.UserSession;
import com.laexclusiva.repository.jdbc.CashMovementRepositoryJdbc;
import com.laexclusiva.repository.jdbc.CustomerBalanceAdjusterJdbc;
import com.laexclusiva.repository.jdbc.CustomerDebtQueryJdbc;
import com.laexclusiva.repository.jdbc.CustomerGeneralDebtMovementRepositoryJdbc;
import com.laexclusiva.repository.jdbc.CustomerRepositoryJdbc;
import com.laexclusiva.repository.jdbc.GeneralObligationRepositoryJdbc;
import com.laexclusiva.repository.jdbc.SaleRepositoryJdbc;
import com.laexclusiva.repository.jdbc.UserRepositoryJdbc;
import com.laexclusiva.security.PasswordHasher;
import com.laexclusiva.service.AuthenticationService;
import com.laexclusiva.service.AuthorizationService;
import com.laexclusiva.service.CustomerAccountStatementService;
import com.laexclusiva.service.CustomerGeneralDebtWorkflowJdbc;
import com.laexclusiva.service.CustomerService;
import com.laexclusiva.service.CustomerGeneralObligationService;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class GeneralObligationsPostgresIntegrationTest {
    private JdbcConnectionProvider provider;
    private JdbcTransactionManager transactions;
    private CustomerGeneralDebtWorkflowJdbc legacy;
    private CustomerGeneralObligationService service;
    private String customer;
    private String prefix;
    private long actor;
    private long workerActor;
    private UserSession session;
    private UserSession workerSession;
    private AuthorizationService authorization;
    private boolean saleFixtures;

    @BeforeEach
    void prepareOwnedFixtures() {
        String url = System.getenv(DatabaseConfig.TEST_URL_ENV);
        assumeTrue(url != null && !url.isBlank(), "Configure la base aislada la_exclusiva_test.");
        provider = new JdbcConnectionProvider(DatabaseConfig.fromTestEnvironment());
        assumeTrue(scalar("""
                SELECT CASE WHEN current_database() = 'la_exclusiva_test'
                    AND to_regclass('public.customer_general_obligation') IS NOT NULL
                    AND EXISTS (SELECT FROM information_schema.columns
                        WHERE table_schema = 'public' AND table_name = 'sale_line'
                          AND column_name = 'historical_product_name')
                    THEN 1 ELSE 0 END
                """).intValueExact() == 1, "La base de pruebas requiere V116.");
        transactions = new JdbcTransactionManager(provider);
        var customers = new CustomerRepositoryJdbc(provider);
        var balances = new CustomerBalanceAdjusterJdbc(provider);
        var movements = new CustomerGeneralDebtMovementRepositoryJdbc(provider, transactions);
        var cash = new CashMovementRepositoryJdbc(provider, transactions);
        var clock = Clock.fixed(Instant.parse("2026-01-01T17:00:00Z"), ZoneId.of("America/Bogota"));
        var authentication = new AuthenticationService(new UserRepositoryJdbc(provider));
        legacy = new CustomerGeneralDebtWorkflowJdbc(customers, new CustomerDebtQueryJdbc(provider), balances,
                movements, cash, transactions, clock);
        authorization = new AuthorizationService(authentication.sessions());
        service = new CustomerGeneralObligationService(legacy, new GeneralObligationRepositoryJdbc(provider, transactions),
                movements, balances, cash, transactions, clock, authorization);
        prefix = "ob-" + UUID.randomUUID().toString().replace("-", "");
        customer = prefix;
        String password = UUID.randomUUID().toString();
        String workerPassword = UUID.randomUUID().toString();
        transactions.inTransaction(() -> {
            customers.save(new Customer(customer, "Cliente de pruebas", Long.toUnsignedString(UUID.randomUUID()
                    .getMostSignificantBits()), "Dirección de pruebas"));
            actor = scalar("""
                    INSERT INTO public.user_account (username, password_hash, role, created_at)
                    VALUES (?, ?, 'ADMINISTRATOR', CURRENT_TIMESTAMP) RETURNING id
                    """, prefix, PasswordHasher.hash(password)).longValueExact();
            workerActor = scalar("""
                    INSERT INTO public.user_account (username, password_hash, role, created_at)
                    VALUES (?, ?, 'WORKER', CURRENT_TIMESTAMP) RETURNING id
                    """, prefix + "-worker", PasswordHasher.hash(workerPassword)).longValueExact();
            return null;
        });
        session = authentication.createSession(prefix, password).orElseThrow();
        workerSession = authentication.createSession(prefix + "-worker", workerPassword).orElseThrow();
    }

    @AfterEach
    void removeOnlyOwnedFixtures() {
        if (actor == 0) return;
        transactions.inTransaction(() -> {
            execute("DELETE FROM public.cash_movement WHERE idempotency_key LIKE ?", "GENERAL-DEBT-PAYMENT:" + prefix + "%");
            execute("DELETE FROM public.customer_general_debt_movement WHERE customer_id = ?", customer);
            execute("DELETE FROM public.customer_general_obligation WHERE customer_id = ?", customer);
            if (saleFixtures) {
                execute("DELETE FROM sale_payment WHERE sale_id IN (SELECT id FROM sale WHERE customer_id = ?)", customer);
                execute("DELETE FROM sale_line WHERE sale_id IN (SELECT id FROM sale WHERE customer_id = ?)", customer);
                execute("DELETE FROM sale WHERE customer_id = ?", customer);
                execute("DELETE FROM seller WHERE id = ?", sellerId());
                execute("DELETE FROM product_price WHERE product_id = ?", prefix);
                execute("DELETE FROM beer_product WHERE id = ?", prefix);
            }
            execute("DELETE FROM public.customer WHERE id = ?", customer);
            execute("DELETE FROM public.user_account WHERE id = ?", actor);
            execute("DELETE FROM public.user_account WHERE id = ?", workerActor);
            return null;
        });
    }

    @Test
    void separatesHistoryAndPaysIndividualObligationIdempotently() {
        legacy.registerDebt(customer, money("15.00"), "Envases", "Histórico", prefix + "-historical");
        assertThrows(IllegalArgumentException.class, () ->
                service.create(session, customer, "Envases", money("0.001"), prefix + "-invalid"));
        var obligation = service.create(session, customer, "Envases", money("40.00"), prefix + "-create");
        assertEquals(GeneralObligation.Status.OPEN, obligation.status());
        assertEquals(obligation, service.create(session, customer, "Envases", money("40"), prefix + "-create"));
        assertThrows(IllegalArgumentException.class, () ->
                service.create(session, customer, "Otro concepto", money("40"), prefix + "-create"));
        assertThrows(IllegalArgumentException.class, () ->
                legacy.registerPayment(customer, money("16"), "Envases", "Histórico", prefix + "-excess", PaymentMethod.OTRO));
        legacy.registerPayment(customer, money("5"), "Envases", "Histórico", prefix + "-legacy-pay", PaymentMethod.EFECTIVO);

        var partial = service.pay(session, obligation.id(), money("10"), PaymentMethod.TRANSFERENCIA, prefix + "-partial");
        assertEquals(partial, service.pay(session, obligation.id(), money("10.00"), PaymentMethod.TRANSFERENCIA,
                prefix + "-partial"));
        assertThrows(IllegalArgumentException.class, () ->
                service.pay(session, obligation.id(), money("10"), PaymentMethod.EFECTIVO, prefix + "-partial"));
        assertEquals(money("30.00"), service.findByCustomer(session, customer).individual().get(0).obligation().pendingAmount());
        assertThrows(IllegalArgumentException.class, () ->
                service.pay(session, obligation.id(), money("30.01"), PaymentMethod.OTRO, prefix + "-excess"));
        var paid = service.pay(session, obligation.id(), money("30"), PaymentMethod.EFECTIVO, prefix + "-paid");
        assertEquals(paid, service.pay(session, obligation.id(), money("30"), PaymentMethod.EFECTIVO, prefix + "-paid"));
        assertThrows(IllegalArgumentException.class, () ->
                service.pay(session, obligation.id(), money("1"), PaymentMethod.EFECTIVO, prefix + "-closed"));

        var report = service.findByCustomer(session, customer);
        assertEquals(money("10.00"), report.historical().pendingAmount());
        assertEquals(2, report.historical().movements().size());
        report.historical().movements().forEach(row -> assertNull(row.obligationId()));
        assertEquals(1, report.individual().size());
        var item = report.individual().get(0);
        assertEquals(GeneralObligation.Status.PAID, item.obligation().status());
        assertEquals(money("0.00"), item.obligation().pendingAmount());
        assertEquals(2, item.payments().size());
        assertEquals(actor, item.payments().get(0).receivedByUserId());
        assertEquals(PaymentMethod.TRANSFERENCIA, item.payments().get(0).paymentMethod());
        assertEquals(money("10.00"), legacy.findBalance(customer).generalDebt());
        assertEquals(3, receiptCount());
    }

    @Test
    void payingOneOpenObligationDoesNotTouchTheOther() {
        var first = service.create(session, customer, "Envases", money("40"), prefix + "-first");
        var second = service.create(session, customer, "Transporte", money("25"), prefix + "-second");
        service.pay(session, first.id(), money("15"), PaymentMethod.TRANSFERENCIA, prefix + "-partial");

        var items = service.findByCustomer(session, customer).individual();
        assertEquals(money("25.00"), items.get(0).obligation().pendingAmount());
        assertEquals(1, items.get(0).payments().size());
        assertEquals(second, items.get(1).obligation());
        assertEquals(GeneralObligation.Status.OPEN, items.get(1).obligation().status());
        assertEquals(0, items.get(1).payments().size());
        assertEquals(1, receiptCount());
    }

    @Test
    void workerCannotCreateAnObligationButCanReadAndPayWithOwnIdentity() {
        var obligation = service.create(session, customer, "Envases", money("40.00"), prefix + "-admin-create");

        assertEquals(1, service.findByCustomer(workerSession, customer).individual().size());
        assertThrows(SecurityException.class, () ->
                service.create(workerSession, customer, "Transporte", money("10.00"), prefix + "-worker-create"));
        var payment = service.pay(workerSession, obligation.id(), money("10.00"), PaymentMethod.EFECTIVO,
                prefix + "-worker-payment");

        assertEquals(workerActor, payment.receivedByUserId());
        assertEquals(money("30.00"), service.findByCustomer(session, customer)
                .individual().get(0).obligation().pendingAmount());
        assertEquals(1, receiptCount());
    }

    @Test
    void cashConflictRollsBackTheObligationAndItsPayment() {
        var obligation = service.create(session, customer, "Envases", money("40.00"), prefix + "-create");
        String key = prefix + "-conflict";
        execute("""
                INSERT INTO public.cash_movement
                    (direction, category, amount, occurred_at, description, idempotency_key,
                     request_fingerprint, source_type, source_reference)
                VALUES ('INCOME', 'OTHER_INCOME', 1.00, CURRENT_TIMESTAMP, 'Fixture de colisión',
                        ?, repeat('a', 64), 'MANUAL', ?)
                """, "GENERAL-DEBT-PAYMENT:" + key, key);
        assertThrows(IllegalArgumentException.class, () ->
                service.pay(session, obligation.id(), money("10"), PaymentMethod.EFECTIVO, key));
        var item = service.findByCustomer(session, customer).individual().get(0);
        assertEquals(money("40.00"), item.obligation().pendingAmount());
        assertEquals(0, item.payments().size());
        assertEquals(money("40.00"), legacy.findBalance(customer).generalDebt());
        assertEquals(1, receiptCount());
    }

    @Test
    void concurrentPaymentsCannotSpendTheSamePendingBalance() throws Exception {
        var obligation = service.create(session, customer, "Envases", money("40.00"), prefix + "-create");
        var start = new CountDownLatch(1);
        var pool = Executors.newFixedThreadPool(2);
        try {
            var first = pool.submit(() -> attempt(start, obligation.id(), prefix + "-a"));
            var second = pool.submit(() -> attempt(start, obligation.id(), prefix + "-b"));
            start.countDown();
            assertEquals(1, first.get(10, TimeUnit.SECONDS) + second.get(10, TimeUnit.SECONDS));
        } finally {
            pool.shutdownNow();
            pool.awaitTermination(10, TimeUnit.SECONDS);
        }
        var item = service.findByCustomer(session, customer).individual().get(0);
        assertEquals(money("10.00"), item.obligation().pendingAmount());
        assertEquals(1, item.payments().size());
        assertEquals(1, receiptCount());
    }

    @Test
    void accountStatementKeepsOneSnapshotWhileConcurrentPaymentsCommit() throws Exception {
        seedStatementSales();
        legacy.registerDebt(customer, money("15.00"), "Envases", "Cargo", prefix + "-historical");
        legacy.registerPayment(customer, money("5.00"), "Envases", "Abono", prefix + "-historical-pay", PaymentMethod.OTRO);
        var obligation = service.create(session, customer, "Envases", money("40.00"), prefix + "-create");
        service.pay(session, obligation.id(), money("10.00"), PaymentMethod.OTRO, prefix + "-initial-pay");

        var sales = new SaleRepositoryJdbc(provider, transactions);
        var snapshotStarted = new CountDownLatch(1);
        var paymentsCommitted = new CountDownLatch(1);
        var customers = new CustomerService(new CustomerRepositoryJdbc(provider));
        var reader = new CustomerAccountStatementService(customers, id -> {
            // La lectura del cliente ya fijó la instantánea, las demás tablas aún no se han leído.
            assertEquals(1, scalar("""
                    SELECT CASE WHEN current_setting('transaction_read_only') = 'on'
                         AND current_setting('transaction_isolation') = 'repeatable read' THEN 1 ELSE 0 END
                    """).intValueExact());
            snapshotStarted.countDown();
            await(paymentsCommitted);
            return sales.findCreditSalesByCustomer(id);
        }, service, authorization, transactions, Clock.systemUTC());

        var pool = Executors.newFixedThreadPool(2);
        try {
            var reading = pool.submit(() -> reader.generateForCustomer(session, customer));
            var writing = pool.submit(() -> {
                await(snapshotStarted);
                transactions.inTransaction(() -> {
                    var repository = new CustomerRepositoryJdbc(provider);
                    repository.findByIdForUpdate(customer);
                    sales.appendPaymentOnce(prefix, money("20.00"), prefix + "-credit-pay", actor);
                    new CustomerBalanceAdjusterJdbc(provider).decreaseBalance(customer, money("20.00"));
                    legacy.registerPayment(customer, money("3.00"), "Envases", "Abono", prefix + "-next-history",
                            PaymentMethod.OTRO);
                    service.pay(session, obligation.id(), money("7.00"), PaymentMethod.OTRO, prefix + "-next-individual");
                });
                paymentsCommitted.countDown();
            });
            writing.get(15, TimeUnit.SECONDS);
            assertStatement(reading.get(15, TimeUnit.SECONDS), "85.00", "10.00", "30.00", 2);
            assertStatement(reader.generateForCustomer(session, customer), "65.00", "7.00", "23.00", 3);
        } finally {
            pool.shutdownNow();
            pool.awaitTermination(15, TimeUnit.SECONDS);
        }
    }

    private void assertStatement(CustomerAccountStatement statement, String salesPending, String historicalPending,
                                 String individualPending, int salePaymentCount) {
        assertEquals(1, statement.creditSales().size());
        var sale = statement.creditSales().get(0);
        assertEquals(prefix, sale.saleId());
        assertEquals(money("100.00"), sale.totalAmount());
        assertEquals(expectedStatementItems(), sale.items());
        assertEquals(salePaymentCount, sale.payments().size());
        assertEquals(money(salesPending), sale.pendingBalance());
        assertEquals(money("100.00").subtract(money(salesPending)), sale.payments().stream()
                .map(SalePayment::getAmount).reduce(BigDecimal.ZERO, BigDecimal::add));
        assertEquals(money(historicalPending), statement.historicalDebt().pendingBalance());
        assertEquals(money(historicalPending), statement.historicalDebt().movements().stream().map(row -> {
            assertNull(row.obligationId());
            return row.type() == GeneralDebtMovementType.PAYMENT ? row.amount().negate() : row.amount();
        }).reduce(BigDecimal.ZERO, BigDecimal::add));
        assertEquals(1, statement.individualObligations().size());
        var item = statement.individualObligations().get(0);
        assertEquals(money(individualPending), item.pendingAmount());
        assertEquals(item.originalAmount().subtract(item.pendingAmount()), item.payments().stream()
                .map(GeneralDebtMovement::amount).reduce(BigDecimal.ZERO, BigDecimal::add));
        assertEquals(money(salesPending).add(money(historicalPending)).add(money(individualPending)),
                statement.summary().grandTotalPending());
    }

    @Test
    void accountStatementKeepsPaidCreditWithKeyOrLaterLegacyTimestamp() {
        seedStatementSales();
        transactions.inTransaction(() -> {
            for (String suffix : new String[]{"-keyed", "-legacy"}) {
                String id = prefix + suffix;
                execute("INSERT INTO sale (id, created_at, seller_id, customer_id) VALUES (?, TIMESTAMP '2026-01-01', ?, ?)",
                        id, sellerId(), customer);
                execute("""
                        INSERT INTO sale_line (sale_id, product_id, presentation_code, quantity,
                                               units_per_basket_snapshot, unit_price)
                        VALUES (?, ?, 'UNIT', 1, 24, 25.00)
                        """, id, prefix);
            }
            execute("""
                    INSERT INTO sale_payment (sale_id, amount, occurred_at, idempotency_key)
                    VALUES (?, 25.00, TIMESTAMP '2026-01-01', ?),
                           (?, 25.00, TIMESTAMP '2026-01-01 00:00:01', NULL)
                    """, prefix + "-keyed", prefix + "-keyed-payment", prefix + "-legacy");
        });
        var sales = new SaleRepositoryJdbc(provider, transactions);
        var reader = new CustomerAccountStatementService(new CustomerService(new CustomerRepositoryJdbc(provider)),
                sales::findCreditSalesByCustomer, service, authorization, transactions, Clock.systemUTC());
        var statement = reader.generateForCustomer(session, customer);
        assertEquals(java.util.List.of(prefix, prefix + "-keyed", prefix + "-legacy"),
                statement.creditSales().stream().map(CustomerAccountStatement.CreditSale::saleId).toList());
        var open = statement.creditSales().get(0);
        assertEquals(money("85.00"), open.pendingBalance());
        assertEquals(open.createdAt(), open.payments().get(0).getTimestamp());
        for (var paid : statement.creditSales().subList(1, 3)) {
            assertEquals(CustomerAccountStatement.CreditSale.Status.PAID, paid.status());
            assertEquals(money("0.00"), paid.pendingBalance());
            assertEquals(1, paid.payments().size());
            assertEquals(money("25.00"), paid.payments().get(0).getAmount());
        }
        assertEquals(money("85.00"), statement.summary().grandTotalPending());
    }

    @Test
    void accountStatementDoesNotReplacePersistedLineValuesWithCatalogEdits() {
        seedStatementSales();
        var sales = new SaleRepositoryJdbc(provider, transactions);
        var reader = new CustomerAccountStatementService(new CustomerService(new CustomerRepositoryJdbc(provider)),
                sales::findCreditSalesByCustomer, service, authorization, transactions, Clock.systemUTC());
        var product = new BeerProduct(prefix, "Producto prueba", 330, 24, ContainerType.NON_RETURNABLE_CAN, null);
        product.definePrice(SalePresentation.HALF_BASKET, money("20.00"));
        var newLine = new SaleLine(product, SalePresentation.HALF_BASKET, 2);
        var buyer = new CustomerRepositoryJdbc(provider).findById(customer);
        var newSale = new Sale(java.time.LocalDateTime.of(2026, 1, 3, 0, 0),
                new Seller(sellerId(), "Vendedor prueba", "3001", "Calle"), buyer,
                java.util.List.of(newLine), BigDecimal.ZERO);
        transactions.inTransaction(() -> {
            sales.save(newSale);
            new CustomerBalanceAdjusterJdbc(provider).increaseBalance(customer, newLine.getSubtotal());
        });
        var before = reader.generateForCustomer(session, customer).creditSales().get(0).items();
        assertEquals(expectedStatementItems(), before);

        transactions.inTransaction(() -> {
            execute("UPDATE beer_product SET name = 'Nuevo nombre', units_per_basket = 30 WHERE id = ?", prefix);
            execute("""
                    UPDATE product_price SET price = 999.00, presentation_code = 'FULL_BASKET'
                    WHERE product_id = ? AND presentation_code = 'HALF_BASKET'
                    """, prefix);
        });

        var afterSales = reader.generateForCustomer(session, customer).creditSales();
        var fresh = afterSales.stream().filter(sale -> sale.saleId().equals(newSale.getId())).findFirst().orElseThrow();
        assertEquals(java.util.List.of(new CreditSaleLine(prefix, "Producto prueba", 2, "HALF_BASKET",
                money("20.00"), money("40.00"))), fresh.items());
        var after = afterSales.get(0);
        assertEquals(before, after.items());
        assertEquals(2, after.payments().size());
        assertEquals(money("85.00"), after.pendingBalance());
    }

    private java.util.List<CreditSaleLine> expectedStatementItems() {
        return java.util.List.of(
                new CreditSaleLine(prefix, null, 2, "HALF_BASKET", money("20.00"), money("40.00")),
                new CreditSaleLine(prefix, null, 1, "UNIT", money("60.00"), money("60.00")));
    }

    private void seedStatementSales() {
        transactions.inTransaction(() -> {
            execute("INSERT INTO seller (id, name, phone, address) VALUES (?, 'Vendedor prueba', '3001', 'Calle')",
                    sellerId());
            execute("""
                    INSERT INTO beer_product (id, name, volume_ml, units_per_basket, container_type)
                    VALUES (?, 'Producto prueba', 330, 24, 'NON_RETURNABLE_CAN')
                    """, prefix);
            execute("""
                    INSERT INTO product_price (product_id, presentation_code, price)
                    VALUES (?, 'HALF_BASKET', 20.00)
                    """, prefix);
            execute("INSERT INTO sale (id, created_at, seller_id, customer_id) VALUES (?, TIMESTAMP '2026-01-01', ?, ?)",
                    prefix, sellerId(), customer);
            execute("INSERT INTO sale (id, created_at, seller_id, customer_id) VALUES (?, TIMESTAMP '2026-01-01', ?, ?)",
                    prefix + "-cash", sellerId(), customer);
            execute("""
                    INSERT INTO sale_line (sale_id, product_id, presentation_code, quantity, units_per_basket_snapshot, unit_price)
                    VALUES (?, ?, 'HALF_BASKET', 2, 24, 20.00), (?, ?, 'UNIT', 1, 24, 60.00), (?, ?, 'UNIT', 1, 24, 25.00)
                    """, prefix, prefix, prefix, prefix, prefix + "-cash", prefix);
            execute("""
                    INSERT INTO sale_payment (sale_id, amount, occurred_at, idempotency_key)
                    VALUES (?, 10.00, TIMESTAMP '2026-01-01', NULL),
                           (?, 5.00, TIMESTAMP '2026-01-02', ?),
                           (?, 25.00, TIMESTAMP '2026-01-01', NULL)
                    """, prefix, prefix, prefix + "-first-credit-pay", prefix + "-cash");
            new CustomerBalanceAdjusterJdbc(provider).increaseBalance(customer, money("85.00"));
        });
        saleFixtures = true;
    }

    private String sellerId() {
        return prefix.substring(0, 32);
    }

    private static void await(CountDownLatch latch) {
        try {
            if (!latch.await(12, TimeUnit.SECONDS)) throw new AssertionError("Tiempo de espera agotado");
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new AssertionError(interrupted);
        }
    }

    private int attempt(CountDownLatch start, long obligationId, String key) throws InterruptedException {
        start.await();
        try {
            service.pay(session, obligationId, money("30"), PaymentMethod.EFECTIVO, key);
            return 1;
        } catch (IllegalArgumentException excessive) {
            return 0;
        }
    }

    private int receiptCount() {
        return scalar("SELECT count(*) FROM public.cash_movement WHERE idempotency_key LIKE ?",
                "GENERAL-DEBT-PAYMENT:" + prefix + "%").intValueExact();
    }

    private static BigDecimal money(String amount) {
        return new BigDecimal(amount);
    }

    private BigDecimal scalar(String sql, Object... args) {
        return provider.withConnection(connection -> {
            try (var statement = connection.prepareStatement(sql)) {
                for (int i = 0; i < args.length; i++) statement.setObject(i + 1, args[i]);
                try (var rows = statement.executeQuery()) {
                    rows.next();
                    return rows.getBigDecimal(1);
                }
            }
        });
    }

    private void execute(String sql, Object... parameters) {
        provider.withConnection(connection -> {
            try (var statement = connection.prepareStatement(sql)) {
                for (int i = 0; i < parameters.length; i++) statement.setObject(i + 1, parameters[i]);
                statement.executeUpdate();
                return null;
            }
        });
    }
}
