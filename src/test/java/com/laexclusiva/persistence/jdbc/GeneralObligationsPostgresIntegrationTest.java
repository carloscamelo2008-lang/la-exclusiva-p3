package com.laexclusiva.persistence.jdbc;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.laexclusiva.model.Customer;
import com.laexclusiva.model.GeneralObligation;
import com.laexclusiva.model.PaymentMethod;
import com.laexclusiva.model.UserSession;
import com.laexclusiva.repository.jdbc.CashMovementRepositoryJdbc;
import com.laexclusiva.repository.jdbc.CustomerBalanceAdjusterJdbc;
import com.laexclusiva.repository.jdbc.CustomerDebtQueryJdbc;
import com.laexclusiva.repository.jdbc.CustomerGeneralDebtMovementRepositoryJdbc;
import com.laexclusiva.repository.jdbc.CustomerRepositoryJdbc;
import com.laexclusiva.repository.jdbc.GeneralObligationRepositoryJdbc;
import com.laexclusiva.repository.jdbc.UserRepositoryJdbc;
import com.laexclusiva.security.PasswordHasher;
import com.laexclusiva.service.AuthenticationService;
import com.laexclusiva.service.AuthorizationService;
import com.laexclusiva.service.CustomerGeneralDebtWorkflowJdbc;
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
    private UserSession session;

    @BeforeEach
    void prepareOwnedFixtures() {
        String url = System.getenv(DatabaseConfig.TEST_URL_ENV);
        assumeTrue(url != null && !url.isBlank(), "Configure la base aislada la_exclusiva_test.");
        provider = new JdbcConnectionProvider(DatabaseConfig.fromTestEnvironment());
        assumeTrue(scalar("""
                SELECT CASE WHEN current_database() = 'la_exclusiva_test'
                    AND to_regclass('public.customer_general_obligation') IS NOT NULL THEN 1 ELSE 0 END
                """).intValueExact() == 1, "La base de pruebas requiere V115.");
        transactions = new JdbcTransactionManager(provider);
        var customers = new CustomerRepositoryJdbc(provider);
        var balances = new CustomerBalanceAdjusterJdbc(provider);
        var movements = new CustomerGeneralDebtMovementRepositoryJdbc(provider, transactions);
        var cash = new CashMovementRepositoryJdbc(provider, transactions);
        var clock = Clock.fixed(Instant.parse("2026-01-01T17:00:00Z"), ZoneId.of("America/Bogota"));
        var authentication = new AuthenticationService(new UserRepositoryJdbc(provider));
        legacy = new CustomerGeneralDebtWorkflowJdbc(customers, new CustomerDebtQueryJdbc(provider), balances,
                movements, cash, transactions, clock);
        service = new CustomerGeneralObligationService(legacy, new GeneralObligationRepositoryJdbc(provider, transactions),
                movements, balances, cash, transactions, clock, new AuthorizationService(authentication.sessions()));
        prefix = "ob-" + UUID.randomUUID().toString().replace("-", "");
        customer = prefix;
        String password = UUID.randomUUID().toString();
        transactions.inTransaction(() -> {
            customers.save(new Customer(customer, "Cliente de pruebas", Long.toUnsignedString(UUID.randomUUID()
                    .getMostSignificantBits()), "Dirección de pruebas"));
            actor = scalar("""
                    INSERT INTO public.user_account (username, password_hash, role, created_at)
                    VALUES (?, ?, 'ADMINISTRATOR', CURRENT_TIMESTAMP) RETURNING id
                    """, prefix, PasswordHasher.hash(password)).longValueExact();
            return null;
        });
        session = authentication.createSession(prefix, password).orElseThrow();
    }

    @AfterEach
    void removeOnlyOwnedFixtures() {
        if (actor == 0) return;
        transactions.inTransaction(() -> {
            execute("DELETE FROM public.cash_movement WHERE idempotency_key LIKE ?", "GENERAL-DEBT-PAYMENT:" + prefix + "%");
            execute("DELETE FROM public.customer_general_debt_movement WHERE customer_id = ?", customer);
            execute("DELETE FROM public.customer_general_obligation WHERE customer_id = ?", customer);
            execute("DELETE FROM public.customer WHERE id = ?", customer);
            execute("DELETE FROM public.user_account WHERE id = ?", actor);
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
