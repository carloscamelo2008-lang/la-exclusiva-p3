package com.laexclusiva.service;

import com.laexclusiva.model.*;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.text.PDFTextStripper;
import org.apache.pdfbox.text.TextPosition;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class AccountStatementPdfGeneratorTest {
    static AccountStatementData fixture(String name, String general, int saleCount, boolean longText) {
        Customer customer = new Customer("CLI-001", name, "3000000000", "Dirección reservada ADMIN-SECRET");
        Seller seller = new Seller("V-001", "VENDEDOR-RESTRINGIDO", "3000000001", "Dirección reservada");
        BeerProduct product = new BeerProduct("P-001", longText ? "Descripción " + "presentación especial ".repeat(25) : "Bebida ámbar",
                330, 24, ContainerType.NON_RETURNABLE_CAN, null);
        List<Sale> sales = new ArrayList<>();
        var date = LocalDate.of(2026, 11, 30);
        for (int index = 0; index < saleCount; index++) {
            var line = SaleLine.reconstitute(product, SalePresentation.UNIT, 2, new BigDecimal("12345.67"), 24);
            sales.add(Sale.reconstitute("SALE-" + (index + 1), date.minusDays(2).atTime(10, 0), seller, customer,
                    List.of(line), List.of(new SalePayment(new BigDecimal("4000.01"), date.minusDays(2).atTime(10, 0), 987654321L),
                    new SalePayment(new BigDecimal("1000.02"), date.atTime(12, 15), 987654321L, PaymentMethod.TRANSFERENCIA))));
        }
        BigDecimal debt = new BigDecimal(general);
        BigDecimal total = sales.stream().map(Sale::calculateBalance).reduce(debt, BigDecimal::add);
        return new AccountStatementData("La Exclusiva", customer, date, sales, debt, total, null, null);
    }

    private String text(AccountStatementData data) throws Exception {
        try (var document = Loader.loadPDF(new AccountStatementPdfGenerator().generate(data))) {
            return new PDFTextStripper().getText(document);
        }
    }

    @Test void customerWithoutDebt() throws Exception {
        String text = text(fixture("Ana Torres", "0", 0, false));
        assertTrue(text.contains("Saldo total actualizado: COP $ 0,00"));
        assertTrue(text.contains("No hay ventas pendientes"));
        assertTrue(text.contains("Documento informativo. No equivale a factura electrónica."));
    }
    @Test void creditSalesKeepExactTotals() throws Exception {
        String text = text(fixture("Ana Torres", "0", 1, false));
        assertTrue(text.contains("Total: COP $ 24.691,34 | Pagado: COP $ 5.000,03 | saldo: COP $ 19.691,31"));
        assertTrue(text.contains("Deuda de ventas: COP $ 19.691,31"));
        assertTrue(text.contains("Bebida ámbar 330 ml | Unidad x 2 | COP $ 24.691,34"));
    }
    @Test void generalDebtStaysAggregated() throws Exception {
        String text = text(fixture("Ana Torres", "7654.32", 0, false));
        assertTrue(text.contains("Deuda general (no asociada a ventas): COP $ 7.654,32"));
        assertTrue(text.contains("sin desglose de obligaciones"));
        assertTrue(text.contains("Saldo total actualizado: COP $ 7.654,32"));
    }
    @Test void mixedBalancesAreNotAddedTwice() throws Exception {
        String text = text(fixture("Ana Torres", "7654.32", 1, false));
        assertEquals(1, text.split("Saldo total actualizado: COP \\$ 27.345,63", -1).length - 1);
        assertTrue(text.contains("Deuda de ventas: COP $ 19.691,31"));
    }
    @Test void recentPaymentsAppearOnceWithoutSubtractingAgain() throws Exception {
        String text = text(fixture("Ana Torres", "0", 1, false));
        assertEquals(1, text.split("Abono 2026-11-30 12:15: COP \\$ 1.000,02", -1).length - 1);
        assertTrue(text.contains("Saldo total actualizado: COP $ 19.691,31"));
    }
    @Test void unknownMethodsAreNotInvented() throws Exception {
        String text = text(fixture("Ana Torres", "0", 1, false));
        assertTrue(text.contains("Medio: No registrado"));
        assertTrue(text.contains("Medio: Transferencia"));
        assertFalse(text.contains("Medio: Efectivo"));
    }
    @Test void administrativeDetailsAreNotRendered() throws Exception {
        String text = text(fixture("Ana Torres", "0", 1, false));
        assertFalse(text.contains("ADMIN-SECRET"));
        assertFalse(text.contains("VENDEDOR-RESTRINGIDO"));
        assertFalse(text.contains("987654321"));
        assertFalse(text.contains("receivedByUserId"));
    }
    @Test void longNamesDescriptionsAndTokensWrapInsideMargins() throws Exception {
        var data = fixture("W".repeat(180), "0", 1, true);
        try (var document = Loader.loadPDF(new AccountStatementPdfGenerator().generate(data))) {
            var stripper = new PDFTextStripper() {
                @Override protected void processTextPosition(TextPosition position) {
                    assertTrue(position.getXDirAdj() >= 47);
                    assertTrue(position.getXDirAdj() + position.getWidthDirAdj() <= 548);
                    assertTrue(position.getYDirAdj() < 800);
                    super.processTextPosition(position);
                }
            };
            String text = stripper.getText(document);
            assertTrue(text.replaceAll("\\s", "").contains("W".repeat(180)));
            assertEquals(25, text.split("especial", -1).length - 1);
        }
    }
    @Test void multiplePagesRepeatHeadersFootersAndKeepEverySale() throws Exception {
        var data = fixture("Ana Torres", "500", 24, false);
        try (var document = Loader.loadPDF(new AccountStatementPdfGenerator().generate(data))) {
            assertTrue(document.getNumberOfPages() > 2);
            for (int page = 1; page <= document.getNumberOfPages(); page++) {
                var stripper = new PDFTextStripper();
                stripper.setStartPage(page);
                stripper.setEndPage(page);
                String text = stripper.getText(document);
                assertTrue(text.contains("LA EXCLUSIVA"));
                assertTrue(text.contains("Estado de cuenta"));
                assertTrue(text.contains("Generado: 2026-11-30"));
                assertTrue(text.contains("Página " + page + " de " + document.getNumberOfPages()));
                assertTrue(text.contains("No equivale a factura electrónica"));
            }
            String text = new PDFTextStripper().getText(document);
            for (int sale = 1; sale <= 24; sale++) assertTrue(text.contains("Venta SALE-" + sale + " | fecha"));
            assertTrue(text.contains("Saldo total actualizado: COP $ 473.091,44"));
        }
    }
    @Test void informationalSectionsAreSeparateAndNeverChangeFinancialTotals() throws Exception {
        var base = fixture("Ana Torres", "7654.32", 1, false);
        var data = new AccountStatementData(base.businessName(), base.customer(), base.generatedDate(),
                base.pendingSales(), base.generalDebt(), base.totalBalance(), LocalDate.of(2026, 12, 12), "fixture-verified-business-key");
        String text = text(data);
        assertTrue(text.indexOf("RESUMEN FINANCIERO") < text.indexOf("COMPROMISO DE PAGO (INFORMATIVO)"));
        assertTrue(text.indexOf("COMPROMISO DE PAGO (INFORMATIVO)") < text.indexOf("LLAVE DEL NEGOCIO (INFORMATIVA)"));
        assertTrue(text.contains("Compromiso de pago: 2026-12-12"));
        assertTrue(text.contains("Llave de pago configurada: fixture-verified-business-key"));
        assertTrue(text.contains("Saldo total actualizado: COP $ 27.345,63"));
        assertTrue(text.contains("Medio: No registrado"));
        assertEquals(new BigDecimal("27345.63"), data.totalBalance());
    }
    @Test void unavailableKeyIsNotMisrepresentedAsAnUnregisteredBusinessKey() throws Exception {
        String text = text(fixture("Ana Torres", "7654.32", 1, false));
        assertTrue(text.contains("Compromiso de pago: No registrado"));
        assertTrue(text.contains("Llave de pago: No disponible para este documento."));
        assertFalse(text.contains("Llave de pago configurada:"));
        assertTrue(text.contains("Saldo total actualizado: COP $ 27.345,63"));
    }

    @Test void officialLogoIsEmbeddedOnceAndReusedOnEveryPage() throws Exception {
        try (var document = Loader.loadPDF(new AccountStatementPdfGenerator().generate(
                fixture("Ana Torres", "500", 24, false)))) {
            assertTrue(document.getNumberOfPages() > 1);
            org.apache.pdfbox.cos.COSStream shared = null;
            for (var page : document.getPages()) {
                int images = 0;
                for (var name : page.getResources().getXObjectNames()) {
                    var object = page.getResources().getXObject(name);
                    if (object instanceof org.apache.pdfbox.pdmodel.graphics.image.PDImageXObject image) {
                        images++;
                        assertEquals(1254, image.getWidth());
                        assertEquals(1254, image.getHeight());
                        if (shared == null) shared = image.getCOSObject();
                        else assertSame(shared, image.getCOSObject());
                    }
                }
                assertEquals(1, images);
            }
        }
    }
}
