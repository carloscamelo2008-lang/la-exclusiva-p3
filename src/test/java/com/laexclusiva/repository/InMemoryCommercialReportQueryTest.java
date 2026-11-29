package com.laexclusiva.repository;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.laexclusiva.model.BeerProduct;
import com.laexclusiva.model.CashCategory;
import com.laexclusiva.model.CashDirection;
import com.laexclusiva.model.CashMovement;
import com.laexclusiva.model.CashSummary;
import com.laexclusiva.model.CommercialReportPeriod;
import com.laexclusiva.model.CommercialSalesReportFilter;
import com.laexclusiva.model.ContainerType;
import com.laexclusiva.model.DailySalesReceiptsReportRow;
import com.laexclusiva.model.Sale;
import com.laexclusiva.model.SaleLine;
import com.laexclusiva.model.SalePresentation;
import com.laexclusiva.model.SalePayment;
import com.laexclusiva.model.SalesBySellerProductReportRow;
import com.laexclusiva.model.Seller;
import com.laexclusiva.model.StockRequest;
import com.laexclusiva.repository.InMemoryProductRepository;
import com.laexclusiva.repository.SellerRepository;
import com.laexclusiva.service.CashWorkflow;
import com.laexclusiva.service.SalesWorkflow;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import org.junit.jupiter.api.Test;

class InMemoryCommercialReportQueryTest {
    @Test
    void groupsHistoricSalesSeparatelyFromOnlySaleReceipts() {
        LocalDate date = LocalDate.of(2026, 11, 29);
        Seller seller = new Seller("SELLER-1", "Vendedora", "3000000000", "Dirección ficticia");
        BeerProduct product = new BeerProduct("PRODUCT-1", "Producto", 330, 24,
                ContainerType.NON_RETURNABLE_CAN, null);
        Sale sale = Sale.reconstitute("SALE-1", date.atTime(12, 0), seller, null,
                List.of(SaleLine.reconstitute(product, SalePresentation.HALF_BASKET, 2,
                        new BigDecimal("50.00"), 24)),
                List.of(new SalePayment(new BigDecimal("100.00"), date.atTime(12, 0))));
        CashMovement initial = movement(CashCategory.SALE_INITIAL_PAYMENT, "20.00", date.atTime(12, 1), "initial");
        CashMovement installment = movement(CashCategory.SALE_INSTALLMENT, "10.00", date.atTime(15, 0), "installment");
        CashMovement generalDebt = movement(CashCategory.GENERAL_DEBT_PAYMENT, "99.00", date.atTime(16, 0), "general");
        CommercialReportQuery query = new InMemoryCommercialReportQuery(
                sales(List.of(sale)), cash(List.of(initial, installment, generalDebt)));
        CommercialReportPeriod period = new CommercialReportPeriod(date, date);

        List<SalesBySellerProductReportRow> sales = query.salesBySellerAndProduct(
                new CommercialSalesReportFilter(period, null, null));
        assertEquals(1, sales.size());
        assertEquals(1, sales.get(0).saleCount());
        assertEquals(24, sales.get(0).unitsSold());
        assertEquals(0, new BigDecimal("100.00").compareTo(sales.get(0).invoicedTotal()));

        List<DailySalesReceiptsReportRow> receipts = query.salesReceiptsByEffectiveDate(period);
        assertEquals(1, receipts.size());
        assertEquals(2, receipts.get(0).receiptCount());
        assertEquals(0, new BigDecimal("30.00").compareTo(receipts.get(0).amount()));
    }

    @Test
    void receiptReportRequiresCategoryAndMatchingSaleSource() {
        LocalDate date = LocalDate.of(2026, 11, 29);
        CashMovement initial = movement(CashCategory.SALE_INITIAL_PAYMENT, "20.00", date.atTime(10, 0),
                "initial", "SALE_INITIAL");
        CashMovement installment = movement(CashCategory.SALE_INSTALLMENT, "10.00", date.atTime(11, 0),
                "installment", "SALE_INSTALLMENT");
        CashMovement initialWithManualSource = movement(CashCategory.SALE_INITIAL_PAYMENT, "70.00",
                date.atTime(12, 0), "initial-manual", "MANUAL");
        CashMovement installmentWithInitialSource = movement(CashCategory.SALE_INSTALLMENT, "90.00",
                date.atTime(13, 0), "installment-initial", "SALE_INITIAL");

        CommercialReportQuery query = new InMemoryCommercialReportQuery(sales(List.of()),
                cash(List.of(initial, installment, initialWithManualSource, installmentWithInitialSource)));

        List<DailySalesReceiptsReportRow> receipts = query.salesReceiptsByEffectiveDate(
                new CommercialReportPeriod(date, date));

        assertEquals(1, receipts.size());
        assertEquals(date, receipts.get(0).effectiveDate());
        assertEquals(2, receipts.get(0).receiptCount());
        assertEquals(0, new BigDecimal("30.00").compareTo(receipts.get(0).amount()));
    }

    @Test
    void groupsRenamedSellerByStableIdsAndUsesCurrentNames() {
        LocalDate date = LocalDate.of(2026, 11, 29);
        Seller beforeRename = new Seller("SELLER-RENAMED", "Nombre anterior", "3000000001", "Dirección");
        Seller afterRename = new Seller("SELLER-RENAMED", "Nombre intermedio", "3000000001", "Dirección");
        BeerProduct oldProductSnapshot = new BeerProduct("PRODUCT-STABLE", "Nombre histórico", 330, 24,
                ContainerType.NON_RETURNABLE_CAN, null);
        BeerProduct currentProduct = new BeerProduct("PRODUCT-STABLE", "Nombre vigente", 330, 24,
                ContainerType.NON_RETURNABLE_CAN, null);
        currentProduct.definePrice(SalePresentation.UNIT, BigDecimal.ONE);
        currentProduct.definePrice(SalePresentation.HALF_BASKET, BigDecimal.ONE);
        currentProduct.definePrice(SalePresentation.FULL_BASKET, BigDecimal.ONE);
        InMemoryProductRepository productRepository = new InMemoryProductRepository();
        productRepository.save(currentProduct);
        SellerRepository sellerRepository = new SellerRepository();
        sellerRepository.save(new Seller("SELLER-RENAMED", "Nombre vigente", "3000000001", "Dirección"));

        Sale earlier = Sale.reconstitute("SALE-BEFORE-RENAME", date.atTime(9, 0), beforeRename, null,
                List.of(SaleLine.reconstitute(oldProductSnapshot, SalePresentation.UNIT, 1,
                        new BigDecimal("5.00"), 24)),
                List.of(new SalePayment(new BigDecimal("5.00"), date.atTime(9, 0))));
        Sale later = Sale.reconstitute("SALE-AFTER-RENAME", date.atTime(10, 0), afterRename, null,
                List.of(SaleLine.reconstitute(currentProduct, SalePresentation.UNIT, 1,
                        new BigDecimal("5.00"), 24)),
                List.of(new SalePayment(new BigDecimal("5.00"), date.atTime(10, 0))));
        CommercialReportQuery query = new InMemoryCommercialReportQuery(sales(List.of(earlier, later)),
                cash(List.of()), sellerRepository, productRepository);

        List<SalesBySellerProductReportRow> rows = query.salesBySellerAndProduct(
                new CommercialSalesReportFilter(new CommercialReportPeriod(date, date), null, null));

        assertEquals(1, rows.size());
        assertEquals("SELLER-RENAMED", rows.get(0).sellerId());
        assertEquals("Nombre vigente", rows.get(0).sellerName());
        assertEquals("PRODUCT-STABLE", rows.get(0).productId());
        assertEquals("Nombre vigente", rows.get(0).productName());
        assertEquals(2, rows.get(0).saleCount());
        assertEquals(2, rows.get(0).unitsSold());
        assertEquals(0, new BigDecimal("10.00").compareTo(rows.get(0).invoicedTotal()));
    }

    private static SalesWorkflow sales(List<Sale> items) {
        return new SalesWorkflow() {
            @Override public com.laexclusiva.model.Sale registerSale(List<StockRequest> lines, String sellerId,
                    String customerId, BigDecimal initialPayment) { throw new UnsupportedOperationException(); }
            @Override public com.laexclusiva.model.Sale registerSale(List<StockRequest> lines, String sellerId,
                    String customerId, BigDecimal initialPayment, String key,
                    com.laexclusiva.model.PaymentMethod method) { throw new UnsupportedOperationException(); }
            @Override public com.laexclusiva.model.Sale registerPayment(String saleId, BigDecimal amount,
                    String key, com.laexclusiva.model.PaymentMethod method) { throw new UnsupportedOperationException(); }
            @Override public com.laexclusiva.model.Sale findById(String saleId) { throw new UnsupportedOperationException(); }
            @Override public List<Sale> listAll() { return items; }
            @Override public BigDecimal outstandingSalesDebt(String customerId) { throw new UnsupportedOperationException(); }
            @Override public boolean supportsDurableIdempotency() { return false; }
        };
    }

    private static CashWorkflow cash(List<CashMovement> items) {
        return new CashWorkflow() {
            @Override public CashMovement registerMovement(CashDirection direction, CashCategory category,
                    BigDecimal amount, LocalDateTime occurredAt, String description, String key) {
                throw new UnsupportedOperationException();
            }
            @Override public List<CashMovement> listMovements(LocalDate from, LocalDate through, CashCategory category) {
                return items.stream().filter(item -> (from == null || !item.occurredAt().toLocalDate().isBefore(from))
                        && (through == null || !item.occurredAt().toLocalDate().isAfter(through))
                        && (category == null || category == item.category())).toList();
            }
            @Override public CashSummary summarize(LocalDate from, LocalDate through) { throw new UnsupportedOperationException(); }
            @Override public boolean supportsDurableIdempotency() { return false; }
        };
    }

    private static CashMovement movement(CashCategory category, String amount, LocalDateTime at, String id) {
        String sourceType = switch (category) {
            case SALE_INITIAL_PAYMENT -> "SALE_INITIAL";
            case SALE_INSTALLMENT -> "SALE_INSTALLMENT";
            case GENERAL_DEBT_PAYMENT -> "GENERAL_DEBT_PAYMENT";
            default -> "MANUAL";
        };
        return movement(category, amount, at, id, sourceType);
    }

    private static CashMovement movement(CashCategory category, String amount, LocalDateTime at, String id,
                                         String sourceType) {
        return new CashMovement(0, CashDirection.INCOME, category, new BigDecimal(amount), at,
                "Fixture", id, sourceType, id);
    }
}
