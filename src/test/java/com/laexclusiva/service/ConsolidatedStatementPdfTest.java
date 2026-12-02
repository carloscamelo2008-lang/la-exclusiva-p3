package com.laexclusiva.service;

import com.laexclusiva.model.*;
import java.math.BigDecimal;
import java.time.*;
import java.util.*;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.text.PDFTextStripper;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

/** Verifica presentación de la instantánea consolidada sin consultas ni reglas financieras nuevas. */
class ConsolidatedStatementPdfTest {
    static CustomerAccountStatement fixture(int sales) {
        var old = AccountStatementPdfGeneratorTest.fixture("Ana Torres", "0", sales, false);
        var paid = new GeneralDebtMovement(1, "CLI-001", GeneralDebtMovementType.PAYMENT,
                new BigDecimal("25.00"), LocalDateTime.of(2026,12,1,10,0), "Abono", "Pago recibido", "fixture", null, null, 7L);
        return new CustomerAccountStatement("CLI-001", "Ana Torres", Instant.parse("2026-12-02T02:00:00Z"),
                old.pendingSales().stream().map(CustomerAccountStatement.CreditSale::from).toList(),
                new CustomerAccountStatement.HistoricalDebt(new BigDecimal("100.00"), List.of()),
                List.of(new CustomerAccountStatement.IndividualObligation(7,"Compra anterior",new BigDecimal("75.00"),
                        new BigDecimal("50.00"),GeneralObligation.Status.OPEN,List.of(paid))));
    }
    static StatementInformation information() { return new StatementInformation("CLI-001", LocalDate.of(2026,12,5), "fixture-verified-key"); }
    static byte[] pdf(CustomerAccountStatement data) { return new AccountStatementPdfGenerator().generate(data, information()); }
    static String text(CustomerAccountStatement data) throws Exception { try(var doc=Loader.loadPDF(pdf(data))){return new PDFTextStripper().getText(doc);} }

    @Test void consolidatedBalancesAndIndividualPaymentsAreNotCountedTwice() throws Exception {
        String t=text(fixture(1));
        assertTrue(t.contains("Total pendiente: COP $ 19.841,31"));
        assertTrue(t.contains("Deuda histórica: COP $ 100,00"));
        assertTrue(t.contains("Obligaciones individuales: COP $ 50,00"));
        assertTrue(t.contains("Obligación #7"));
        assertTrue(t.contains("Original: COP $ 75,00 | Pendiente: COP $ 50,00"));
        assertTrue(t.contains("Medio: No registrado"));
        assertTrue(t.contains("Generado: 2026-12-01"));
        assertFalse(t.contains("987654321"));
        assertFalse(t.contains("ADMIN-SECRET"));
    }
    @Test void itemAmountsComeFromHistoricalSnapshot() throws Exception {
        var b=fixture(1);var first=b.creditSales().get(0);
        var item=new CustomerAccountStatement.CreditSaleLine("P-OLD", "Nombre al vender",3,"HALF_BASKET",new BigDecimal("12.34"),new BigDecimal("37.02"));
        var sale=new CustomerAccountStatement.CreditSale(first.saleId(),first.createdAt(),first.totalAmount(),first.paidAmount(),first.pendingBalance(),first.status(),first.payments(),List.of(item));
        var snapshot=new CustomerAccountStatement(b.customerId(),b.customerName(),b.generatedAt(),List.of(sale),b.historicalDebt(),b.individualObligations());
        String t=text(snapshot);
        assertTrue(t.contains("Nombre al vender [P-OLD] | Media canasta x 3"));
        assertTrue(t.contains("Precio unitario: COP $ 12,34 | Subtotal: COP $ 37,02"));
    }
    @Test void unknownHistoricalNameIsNotReplacedWithCurrentCatalog() throws Exception {
        var b=fixture(1); var first=b.creditSales().get(0);
        var item=new CustomerAccountStatement.CreditSaleLine("P-OLD",null,1,"UNIT",new BigDecimal("10"),new BigDecimal("10"));
        var sale=new CustomerAccountStatement.CreditSale(first.saleId(),first.createdAt(),first.totalAmount(),first.paidAmount(),first.pendingBalance(),first.status(),first.payments(),List.of(item));
        assertTrue(text(new CustomerAccountStatement(b.customerId(),b.customerName(),b.generatedAt(),List.of(sale),b.historicalDebt(),b.individualObligations())).contains("Nombre histórico no registrado"));
    }
    @Test void differentCustomerMetadataIsRejected() {
        assertThrows(IllegalArgumentException.class, () -> new AccountStatementPdfGenerator().generate(fixture(1),new StatementInformation("OTHER",null,null)));
    }
    @Test void everyContinuationKeepsCustomerAndExactlyOneLegalNotice() throws Exception {
        try(var doc=Loader.loadPDF(pdf(fixture(24)))) {
            assertTrue(doc.getNumberOfPages()>2);
            boolean saleContinuation=false;
            for(int i=1;i<=doc.getNumberOfPages();i++) {
                var stripper=new PDFTextStripper();stripper.setStartPage(i);stripper.setEndPage(i);
                String t=stripper.getText(doc);
                assertTrue(t.contains("Cliente: Ana Torres (CLI-001)"));
                assertEquals(1,t.split("Documento informativo\\.",-1).length-1);
                assertFalse(t.contains("comprobante fiscal"));
                if(t.contains("/ Venta SALE-") && t.contains("(continuación)")) saleContinuation=true;
            }
            assertTrue(saleContinuation);
        }
    }
    @Test void refreshedSnapshotShowsPaymentWithoutSubtractingItAgain() throws Exception {
        var b=fixture(1);var first=b.creditSales().get(0);
        var sale=new CustomerAccountStatement.CreditSale(first.saleId(),first.createdAt(),first.totalAmount(),first.totalAmount(),BigDecimal.ZERO,CustomerAccountStatement.CreditSale.Status.PAID,first.payments(),first.items());
        var refreshed=new CustomerAccountStatement(b.customerId(),b.customerName(),b.generatedAt(),List.of(sale),b.historicalDebt(),b.individualObligations());
        assertTrue(text(refreshed).contains("Total pendiente: COP $ 150,00"));
        assertTrue(text(refreshed).contains("Pagada"));
    }
}
