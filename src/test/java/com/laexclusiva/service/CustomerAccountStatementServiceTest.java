package com.laexclusiva.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.laexclusiva.model.CustomerAccountStatement.CreditSale.Status;
import com.laexclusiva.model.InitialCatalog;
import com.laexclusiva.model.PaymentMethod;
import com.laexclusiva.model.Permission;
import com.laexclusiva.model.SalePresentation;
import com.laexclusiva.model.StockRequest;
import com.laexclusiva.ui.ApplicationServices;
import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class CustomerAccountStatementServiceTest {
    private static final String CUSTOMER = "statement-customer";
    private static final String PASSWORD = "Statement-Test-Only-2026";
    private final ApplicationServices app = ApplicationServices.create(ApplicationServices.MEMORY_MODE, Map.of());

    @Test
    void requiresCurrentSessionAndPortfolioPermission() {
        assertTrue(app.identity().bootstrapInitialAdministrator("statement-admin", PASSWORD));
        var auth = app.identity().authentication();
        var admin = auth.createSession("statement-admin", PASSWORD).orElseThrow();
        assertThrows(SecurityException.class, () -> app.accountStatements().generateForCustomer(CUSTOMER));
        assertThrows(SecurityException.class, () -> app.accountStatements().generateForCustomer(null, CUSTOMER));
        auth.revoke(admin);
        assertThrows(SecurityException.class, () -> app.accountStatements().generateForCustomer(admin, CUSTOMER));

        // Ambos roles vigentes tienen VIEW_PORTFOLIO. Este autorizador simula su denegación.
        var denied = new AuthorizationService() {
            @Override
            long requireOperation(Permission permission) {
                assertEquals(Permission.VIEW_PORTFOLIO, permission);
                throw new SecurityException("Permiso denegado");
            }
        };
        var service = new CustomerAccountStatementService(app.customers(), id -> {
            throw new AssertionError("La consulta no debe comenzar si se deniega el permiso");
        }, app.generalObligations().orElseThrow(), denied, null, null);
        assertThrows(SecurityException.class, () -> service.generateForCustomer(CUSTOMER));
    }

    @Test
    void separatesCashSalesAndReconcilesCreditSalesHistoryAndIndividualDebt() {
        assertTrue(app.identity().bootstrapInitialAdministrator("statement-admin", PASSWORD));
        var admin = app.identity().authentication().createSession("statement-admin", PASSWORD).orElseThrow();
        app.customers().registerCustomer(CUSTOMER, "Cliente prueba", "3000000111", "Calle");
        app.products().registerAll(InitialCatalog.create());
        var seller = app.sellers().registerSeller("Vendedor prueba", "3000000112", "Calle");
        var product = app.products().listAll().get(0);
        BigDecimal total = product.priceFor(SalePresentation.UNIT);
        app.inventory().addStock(product.getId(), 0, 5, "Prueba");
        var lines = List.of(new StockRequest(product.getId(), SalePresentation.UNIT, 1));
        var open = app.authorization().execute(admin, Permission.REGISTER_SALE, () ->
                app.sales().registerSale(lines, seller.getId(), CUSTOMER, money("10.00"), "credit-open"));
        var paid = app.authorization().execute(admin, Permission.REGISTER_SALE, () ->
                app.sales().registerSale(lines, seller.getId(), CUSTOMER, BigDecimal.ZERO, "credit-paid"));
        app.authorization().execute(admin, Permission.REGISTER_SALE, () ->
                app.sales().registerSale(lines, seller.getId(), CUSTOMER, total));
        app.authorization().execute(admin, Permission.REGISTER_PAYMENT, () ->
                app.sales().registerPayment(paid.getId(), total, "pay-all", PaymentMethod.EFECTIVO));
        app.generalDebt().registerDebt(CUSTOMER, money("15.00"), "General", "Cargo", "historical");
        app.generalDebt().registerPayment(CUSTOMER, money("5.00"), "General", "Abono", "historical-payment");
        var obligations = app.generalObligations().orElseThrow();
        var obligation = obligations.create(admin, CUSTOMER, "Envases", money("40.00"), "individual");
        obligations.pay(admin, obligation.id(), money("10.00"), PaymentMethod.OTRO, "individual-payment");

        var statement = app.accountStatements().generateForCustomer(admin, CUSTOMER);
        assertEquals("Cliente prueba", statement.customerName());
        assertEquals(2, statement.creditSales().size());
        assertEquals(open.getId(), statement.creditSales().get(0).saleId());
        assertEquals(Status.PAID, statement.creditSales().get(1).status());
        assertEquals(2, statement.historicalDebt().movements().size());
        assertEquals(1, statement.individualObligations().get(0).payments().size());
        assertEquals(total.subtract(money("10.00")), statement.summary().creditSalesPendingTotal());
        assertEquals(money("10.00"), statement.summary().historicalDebtPendingTotal());
        assertEquals(money("30.00"), statement.summary().individualObligationsPendingTotal());
        assertEquals(total.add(money("30.00")), statement.summary().grandTotalPending());
        assertThrows(UnsupportedOperationException.class, () -> statement.creditSales().clear());
        assertThrows(UnsupportedOperationException.class, () -> statement.creditSales().get(0).payments().clear());
    }

    private static BigDecimal money(String amount) {
        return new BigDecimal(amount);
    }
}
