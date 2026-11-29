package com.laexclusiva.repository;

import com.laexclusiva.model.BeerProduct;
import com.laexclusiva.model.CashCategory;
import com.laexclusiva.model.CashDirection;
import com.laexclusiva.model.CashMovement;
import com.laexclusiva.model.CommercialReportPeriod;
import com.laexclusiva.model.CommercialSalesReportFilter;
import com.laexclusiva.model.DailySalesReceiptsReportRow;
import com.laexclusiva.model.Sale;
import com.laexclusiva.model.SaleLine;
import com.laexclusiva.model.SalesBySellerProductReportRow;
import com.laexclusiva.model.Seller;
import com.laexclusiva.service.CashWorkflow;
import com.laexclusiva.service.SalesWorkflow;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/** Implementación de lectura en memoria que conserva el mismo contrato de los reportes JDBC. */
public final class InMemoryCommercialReportQuery implements CommercialReportQuery {
    private final SalesWorkflow sales;
    private final CashWorkflow cash;
    private final SellerRepositoryInterface sellers;
    private final ProductRepository products;

    /** @param sales flujo de ventas de la composición en memoria
     *  @param cash libro de caja de la misma composición
     *  @throws IllegalArgumentException si alguna dependencia es nula */
    public InMemoryCommercialReportQuery(SalesWorkflow sales, CashWorkflow cash) {
        this(sales, cash, null, null);
    }

    /** Crea el reporte con repositorios para presentar etiquetas actuales de entidades.
     *
     * @param sales flujo de ventas de la composición en memoria
     * @param cash libro de caja de la misma composición
     * @param sellers repositorio para resolver el nombre actual del vendedor, si existe
     * @param products repositorio para resolver el nombre actual del producto, si existe
     * @throws IllegalArgumentException si el flujo de ventas o caja es nulo
     */
    public InMemoryCommercialReportQuery(SalesWorkflow sales, CashWorkflow cash,
                                         SellerRepositoryInterface sellers, ProductRepository products) {
        if (sales == null || cash == null) throw new IllegalArgumentException("Ventas y caja son obligatorias.");
        this.sales = sales;
        this.cash = cash;
        this.sellers = sellers;
        this.products = products;
    }

    @Override
    public List<SalesBySellerProductReportRow> salesBySellerAndProduct(CommercialSalesReportFilter filter) {
        if (filter == null) throw new IllegalArgumentException("El filtro de ventas es obligatorio.");
        Map<Key, Totals> totals = new java.util.HashMap<>();
        for (Sale sale : sales.listAll()) {
            LocalDate date = sale.getCreatedAt().toLocalDate();
            if (date.isBefore(filter.period().fromInclusive()) || date.isAfter(filter.period().throughInclusive())) continue;
            String sellerId = sale.getSeller().getId();
            if (filter.sellerId() != null && !filter.sellerId().equals(sellerId)) continue;
            for (SaleLine line : sale.getLines()) {
                var product = line.getProduct();
                if (filter.productId() != null && !filter.productId().equals(product.getId())) continue;
                Key key = new Key(sellerId, product.getId());
                Totals value = totals.computeIfAbsent(key, ignored -> new Totals());
                value.saleIds.add(sale.getId());
                value.rememberNames(sale.getSeller().getName(), sale.getCreatedAt(), product.getName());
                value.unitsSold = Math.addExact(value.unitsSold, Math.multiplyExact((long) line.getQuantity(),
                        line.getPresentation().unitsToDiscount(line.getUnitsPerBasketSnapshot())));
                value.invoiced = value.invoiced.add(line.getSubtotal());
            }
        }
        return totals.entrySet().stream().map(entry -> {
                    String sellerName = currentSellerName(entry.getKey().sellerId(), entry.getValue().sellerName);
                    String productName = currentProductName(entry.getKey().productId(), entry.getValue().productName);
                    return new PresentedRow(entry.getKey(), entry.getValue(), sellerName, productName);
                })
                .sorted(Comparator.comparing(PresentedRow::sellerName).thenComparing(row -> row.key().sellerId())
                        .thenComparing(PresentedRow::productName).thenComparing(row -> row.key().productId()))
                .map(row -> new SalesBySellerProductReportRow(row.key().sellerId(), row.sellerName(),
                        row.key().productId(), row.productName(), row.totals().saleIds.size(),
                        row.totals().unitsSold, row.totals().invoiced))
                .toList();
    }

    private String currentSellerName(String sellerId, String historicalName) {
        return sellers == null ? historicalName : sellers.findById(sellerId)
                .map(Seller::getName).orElse(historicalName);
    }

    private String currentProductName(String productId, String historicalName) {
        return products == null ? historicalName : products.findById(productId)
                .map(BeerProduct::getName).orElse(historicalName);
    }

    @Override
    public List<DailySalesReceiptsReportRow> salesReceiptsByEffectiveDate(CommercialReportPeriod period) {
        if (period == null) throw new IllegalArgumentException("El período de recaudos es obligatorio.");
        Map<LocalDate, Totals> totals = new TreeMap<>();
        for (CashMovement movement : cash.listMovements(period.fromInclusive(), period.throughInclusive(), null)) {
            if (movement.direction() != CashDirection.INCOME
                    || !isSaleReceipt(movement)) continue;
            LocalDate date = movement.occurredAt().toLocalDate();
            Totals value = totals.computeIfAbsent(date, ignored -> new Totals());
            value.receiptCount++;
            value.invoiced = value.invoiced.add(movement.amount());
        }
        return totals.entrySet().stream()
                .map(entry -> new DailySalesReceiptsReportRow(entry.getKey(), entry.getValue().receiptCount,
                        entry.getValue().invoiced))
                .toList();
    }

    private static boolean isSaleReceipt(CashMovement movement) {
        return (movement.category() == CashCategory.SALE_INITIAL_PAYMENT
                && "SALE_INITIAL".equals(movement.sourceType()))
                || (movement.category() == CashCategory.SALE_INSTALLMENT
                && "SALE_INSTALLMENT".equals(movement.sourceType()));
    }

    private record Key(String sellerId, String productId) { }
    private record PresentedRow(Key key, Totals totals, String sellerName, String productName) { }

    private static final class Totals {
        private final Set<String> saleIds = new HashSet<>();
        private long unitsSold;
        private long receiptCount;
        private BigDecimal invoiced = BigDecimal.ZERO;
        private String sellerName;
        private String productName;
        private LocalDateTime latestSaleAt;

        private void rememberNames(String seller, LocalDateTime soldAt, String product) {
            if (latestSaleAt == null || soldAt.isAfter(latestSaleAt)) {
                latestSaleAt = soldAt;
                sellerName = seller;
                productName = product;
            } else if (soldAt.equals(latestSaleAt)) {
                sellerName = preferredName(sellerName, seller);
                productName = preferredName(productName, product);
            }
        }

        private static String preferredName(String current, String candidate) {
            if (current == null) return candidate;
            if (candidate == null) return current;
            return candidate.compareTo(current) < 0 ? candidate : current;
        }
    }
}
