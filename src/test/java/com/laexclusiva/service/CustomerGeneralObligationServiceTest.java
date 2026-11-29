package com.laexclusiva.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.laexclusiva.model.CashCategory;
import com.laexclusiva.model.GeneralObligation.Status;
import com.laexclusiva.model.PaymentMethod;
import com.laexclusiva.model.Permission;
import com.laexclusiva.model.UserAccount;
import com.laexclusiva.model.UserRole;
import com.laexclusiva.model.UserSession;
import com.laexclusiva.security.PasswordHasher;
import com.laexclusiva.ui.ApplicationServices;
import java.math.BigDecimal;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class CustomerGeneralObligationServiceTest {
    private static final String CUSTOMER = "TEST-OBL";
    private static final String PASSWORD = "only-a-test-password";
    private ApplicationServices app;
    private CustomerGeneralObligationService obligations;
    private UserSession admin;

    @BeforeEach
    void prepare() {
        app = ApplicationServices.create("memory", Map.of());
        obligations = app.generalObligations().orElseThrow();
        admin = login("admin", UserRole.ADMINISTRATOR);
        app.customers().registerCustomer(CUSTOMER, "Test cliente", "3000000010", "Test dirección");
    }

    @Test
    void missingSessionCannotReadCreateOrPay() {
        assertThrows(SecurityException.class, () -> obligations.findByCustomer(CUSTOMER));
        assertThrows(SecurityException.class, () -> obligations.findByCustomer(null, CUSTOMER));
        assertThrows(SecurityException.class, () -> obligations.create(CUSTOMER, "Envases", BigDecimal.ONE, "create",
                admin.getAuthenticatedUserId()));
        assertThrows(SecurityException.class, () -> obligations.pay(1, BigDecimal.ONE, PaymentMethod.EFECTIVO, "pay",
                admin.getAuthenticatedUserId()));
    }

    @Test
    void rejectsRevokedOrClosedSessionIncludingAnAlreadyEnteredAuthorizationScope() {
        var closed = login("closed", UserRole.ADMINISTRATOR);
        closed.invalidate();
        assertThrows(SecurityException.class, () -> obligations.findByCustomer(closed, CUSTOMER));
        app.authorization().execute(admin, Permission.VIEW_PORTFOLIO, () -> {
            app.identity().authentication().revoke(admin);
            assertThrows(SecurityException.class, () -> obligations.findByCustomer(CUSTOMER));
            assertThrows(SecurityException.class, () -> obligations.create(CUSTOMER, "Envases", BigDecimal.ONE, "create",
                    admin.getAuthenticatedUserId()));
        });
        assertThrows(SecurityException.class, () -> obligations.pay(admin, 1, BigDecimal.ONE, PaymentMethod.EFECTIVO, "pay"));
    }

    @Test
    void workerCanReadAndPayButCannotCreateEvenInsideAnotherPermission() {
        var worker = login("worker", UserRole.WORKER);
        var first = obligations.create(admin, CUSTOMER, "Envases", BigDecimal.TEN, "create");
        assertThrows(SecurityException.class, () -> obligations.create(worker, CUSTOMER, "Otro", BigDecimal.ONE, "worker"));
        app.authorization().execute(worker, Permission.VIEW_PORTFOLIO, () -> {
            assertEquals(1, obligations.findByCustomer(CUSTOMER).individual().size());
            assertThrows(SecurityException.class, () -> obligations.create(CUSTOMER, "Otro", BigDecimal.ONE, "worker",
                    worker.getAuthenticatedUserId()));
        });
        assertEquals(worker.getAuthenticatedUserId(), obligations.pay(worker, first.id(), BigDecimal.ONE,
                PaymentMethod.EFECTIVO, "worker-pay").receivedByUserId());
    }

    @Test
    void rejectsSpoofedAndInvalidActorWithoutChangingBalance() {
        long otherId = login("other", UserRole.ADMINISTRATOR).getAuthenticatedUserId();
        app.authorization().execute(admin, Permission.REGISTER_GENERAL_DEBT, () -> {
            assertThrows(SecurityException.class, () -> obligations.create(CUSTOMER, "Envases", BigDecimal.ONE, "spoof", otherId));
            assertThrows(SecurityException.class, () -> obligations.create(CUSTOMER, "Envases", BigDecimal.ONE, "invalid", 0));
        });
        var first = obligations.create(admin, CUSTOMER, "Envases", BigDecimal.TEN, "create");
        app.authorization().execute(admin, Permission.REGISTER_PAYMENT, () ->
                assertThrows(SecurityException.class, () -> obligations.pay(first.id(), BigDecimal.ONE,
                        PaymentMethod.EFECTIVO, "spoof-pay", otherId)));
        var result = obligations.findByCustomer(admin, CUSTOMER).individual().get(0);
        assertEquals(first, result.obligation());
        assertTrue(result.payments().isEmpty());
    }

    @Test
    void payingOneObligationLeavesOtherOpenAndSharesLedgerAndCash() {
        app.generalDebt().registerDebt(CUSTOMER, new BigDecimal("3.00"), "Histórico", "Saldo previo", "legacy");
        var first = obligations.create(admin, CUSTOMER, "Envases", new BigDecimal("10.00"), "first");
        var second = obligations.create(admin, CUSTOMER, "Flete", new BigDecimal("20.00"), "second");
        var payment = obligations.pay(admin, first.id(), new BigDecimal("10"), PaymentMethod.TRANSFERENCIA, "pay");
        assertEquals(payment, obligations.pay(admin, first.id(), new BigDecimal("10.00"), PaymentMethod.TRANSFERENCIA, "pay"));
        var portfolio = obligations.findByCustomer(admin, CUSTOMER);
        assertEquals(new BigDecimal("3.00"), portfolio.historical().pendingAmount());
        assertEquals(1, portfolio.historical().movements().size());
        assertEquals(Status.PAID, portfolio.individual().get(0).obligation().status());
        assertEquals(second, portfolio.individual().get(1).obligation());
        assertEquals(Status.OPEN, portfolio.individual().get(1).obligation().status());
        assertTrue(portfolio.individual().get(1).payments().isEmpty());
        assertThrows(IllegalArgumentException.class, () -> app.generalDebt().registerPayment(CUSTOMER,
                new BigDecimal("4.00"), "Histórico", "Abono", "legacy-overpay", PaymentMethod.EFECTIVO));
        var receipts = app.cash().listMovements(null, null, CashCategory.GENERAL_DEBT_PAYMENT);
        assertEquals(1, receipts.size());
        assertEquals(payment.amount(), receipts.get(0).amount());
        assertEquals(payment.receivedByUserId(), receipts.get(0).userId());
        assertEquals(PaymentMethod.TRANSFERENCIA, receipts.get(0).paymentMethod());
    }

    private UserSession login(String username, UserRole role) {
        app.identity().users().save(new UserAccount(null, username, PasswordHasher.hash(PASSWORD), role, null));
        return app.identity().authentication().createSession(username, PASSWORD).orElseThrow();
    }
}
