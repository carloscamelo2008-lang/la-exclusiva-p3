package com.laexclusiva.repository;

import com.laexclusiva.model.CashCategory;
import com.laexclusiva.model.CashDirection;
import com.laexclusiva.model.CashMovement;
import com.laexclusiva.model.CommercialReportPeriod;
import com.laexclusiva.model.CommercialSalesReportFilter;
import com.laexclusiva.model.DailySalesReceiptsReportRow;
import com.laexclusiva.model.Sale;
import com.laexclusiva.model.SaleLine;
import com.laexclusiva.model.SalesBySellerProductReportRow;
import com.laexclusiva.service.CashWorkflow;
import com.laexclusiva.service.SalesWorkflow;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.stream.Collectors;

/** Implementación de lectura en memoria que conserva el mismo contrato de los reportes JDBC. */
public final class InMemoryCommercialReportQuery implements CommercialReportQuery {
    private final SalesWorkflow sales;
    private final CashWorkflow cash;

    /** @param sales flujo de ventas de la composición en memoria
     *  @param cash libro de caja de la misma composición
     *  @throws IllegalArgumentException si alguna dependencia es nula */
    public InMemoryCommercialReportQuery(SalesWorkflow sales, CashWorkflow cash) {
        if (sales == null || cash == null) throw new IllegalArgumentException("Ventas y caja son obligatorias.");
        this.sales = sales;
        this.cash = cash;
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
                Key key = new Key(sellerId, sale.getSeller().getName(), product.getId(), product.getName());
                Totals value = totals.computeIfAbsent(key, ignored -> new Totals());
                value.saleIds.add(sale.getId());
                value.unitsSold = Math.addExact(value.unitsSold, Math.multiplyExact((long) line.getQuantity(),
                        line.getPresentation().unitsToDiscount(line.getUnitsPerBasketSnapshot())));
                value.invoiced = value.invoiced.add(line.getSubtotal());
            }
        }
        Comparator<Key> order = Comparator.comparing(Key::sellerName).thenComparing(Key::sellerId)
                .thenComparing(Key::productName).thenComparing(Key::productId);
        return totals.entrySet().stream().sorted(Map.Entry.comparingByKey(order))
                .map(entry -> new SalesBySellerProductReportRow(entry.getKey().sellerId(), entry.getKey().sellerName(),
                        entry.getKey().productId(), entry.getKey().productName(), entry.getValue().saleIds.size(),
                        entry.getValue().unitsSold, entry.getValue().invoiced))
                .toList();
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

    private record Key(String sellerId, String sellerName, String productId, String productName) { }

    private static final class Totals {
        private final Set<String> saleIds = new HashSet<>();
        private long unitsSold;
        private long receiptCount;
        private BigDecimal invoiced = BigDecimal.ZERO;
    }
}
