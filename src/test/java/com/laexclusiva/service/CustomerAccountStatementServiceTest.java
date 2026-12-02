package com.laexclusiva.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.laexclusiva.model.BeerProduct;
import com.laexclusiva.model.Customer;
import com.laexclusiva.model.CustomerAccountStatement.CreditSale;
import com.laexclusiva.model.CustomerAccountStatement.CreditSale.Status;
import com.laexclusiva.model.CustomerAccountStatement.CreditSaleLine;
import com.laexclusiva.model.InitialCatalog;
import com.laexclusiva.model.PaymentMethod;
import com.laexclusiva.model.Permission;
import com.laexclusiva.model.Sale;
import com.laexclusiva.model.SaleLine;
import com.laexclusiva.model.SalePayment;
import com.laexclusiva.model.SalePresentation;
import com.laexclusiva.model.Seller;
import com.laexclusiva.model.StockRequest;
import com.laexclusiva.repository.InMemoryProductRepository;
import com.laexclusiva.repository.InMemorySaleRepository;
import com.laexclusiva.ui.ApplicationServices;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;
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
        var expectedItem = new CreditSaleLine(product.getId(), product.getName(), 1, "UNIT", total, total);
        assertEquals(List.of(expectedItem), statement.creditSales().get(0).items());
        assertEquals(List.of(expectedItem), statement.creditSales().get(1).items());
        assertThrows(UnsupportedOperationException.class, () -> statement.creditSales().get(0).items().clear());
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

    @Test
    void projectsTheNamePriceAndPresentationCapturedBeforeCatalogChanges() {
        class RenamableCatalog extends InMemoryProductRepository {
            private BeerProduct renamed;

            @Override
            public Optional<BeerProduct> findById(String id) {
                return renamed != null && renamed.getId().equals(id)
                        ? Optional.of(renamed.copy()) : super.findById(id);
            }
        }
        var catalog = new RenamableCatalog();
        var product = InitialCatalog.create().get(0);
        catalog.save(product);
        var presentation = SalePresentation.HALF_BASKET;
        var originalPrice = product.priceFor(presentation);
        var line = new SaleLine(catalog.findById(product.getId()).orElseThrow(), presentation, 2);
        var seller = new Seller("seller", "Vendedor", "3000000112", "Calle");
        var customer = new Customer(CUSTOMER, "Cliente prueba", "3000000111", "Calle");
        var sale = Sale.reconstitute("credit", LocalDateTime.of(2026, 1, 1, 0, 0),
                seller, customer, List.of(line), List.of());

        var newPrice = originalPrice.add(money("1.00"));
        catalog.renamed = new BeerProduct(product.getId(), "Nombre nuevo", product.getVolumeMl(),
                product.getUnitsPerBasket(), product.getContainerType(), product.getContainerGroup());
        catalog.renamed.definePrice(presentation, newPrice);
        var current = catalog.findById(product.getId()).orElseThrow();
        assertEquals("Nombre nuevo", current.getName());
        assertEquals(newPrice, current.priceFor(presentation));

        var expected = new CreditSaleLine(product.getId(), product.getName(), 2, presentation.code(),
                originalPrice, originalPrice.multiply(BigDecimal.valueOf(2)));
        assertEquals(List.of(expected), CreditSale.from(sale).items());
    }

    @Test
    void classifiesReconstitutedLegacySalesByExactTimestampLikeJdbc() {
        var repository = new InMemorySaleRepository();
        var workflow = new InMemorySalesWorkflow(new SaleService(repository, app.products(), app.inventory(),
                app.customers(), app.sellers()), app.customers());
        var date = LocalDateTime.of(2026, 1, 1, 0, 0);
        var customer = new Customer(CUSTOMER, "Cliente prueba", "3000000111", "Calle");
        var seller = new Seller("seller", "Vendedor", "3000000112", "Calle");
        var product = InitialCatalog.create().get(0);
        var lines = List.of(SaleLine.reconstitute(product, SalePresentation.UNIT, 1, money("25.00"),
                product.getUnitsPerBasket()));
        repository.save(Sale.reconstitute("cash", date, seller, customer, lines,
                List.of(new SalePayment(money("25.00"), date))));
        repository.save(Sale.reconstitute("partial", date, seller, customer, lines,
                List.of(new SalePayment(money("10.00"), date))));
        repository.save(Sale.reconstitute("legacy-paid", date, seller, customer, lines,
                List.of(new SalePayment(money("25.00"), date.plusSeconds(1)))));

        var credit = workflow.findCreditSalesByCustomer(CUSTOMER);
        assertEquals(List.of("partial", "legacy-paid"), credit.stream().map(Sale::getId).toList());
        var legacyItem = CreditSale.from(credit.get(0)).items().get(0);
        assertEquals(product.getId(), legacyItem.productId());
        assertNull(legacyItem.historicalProductName());
        assertEquals(money("15.00"), credit.get(0).calculateBalance());
        assertEquals(money("0.00"), credit.get(1).calculateBalance());
        assertEquals(money("25.00"), credit.get(1).getPayments().get(0).getAmount());
    }

    private static BigDecimal money(String amount) {
        return new BigDecimal(amount);
    }
}
