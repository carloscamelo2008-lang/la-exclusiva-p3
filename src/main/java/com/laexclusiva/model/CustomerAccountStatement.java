package com.laexclusiva.model;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.List;

/** Estado de cuenta inmutable leído desde una sola instantánea financiera. */
public record CustomerAccountStatement(String customerId, String customerName, Instant generatedAt,
                                       List<CreditSale> creditSales, HistoricalDebt historicalDebt,
                                       List<IndividualObligation> individualObligations) {
    public CustomerAccountStatement {
        creditSales = List.copyOf(creditSales);
        individualObligations = List.copyOf(individualObligations);
    }

    public Summary summary() {
        BigDecimal sales = creditSales.stream().map(CreditSale::pendingBalance)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal historical = historicalDebt.pendingBalance();
        BigDecimal individual = individualObligations.stream().map(IndividualObligation::pendingAmount)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        return new Summary(sales, historical, individual, sales.add(historical).add(individual));
    }

    public record CreditSale(String saleId, LocalDateTime createdAt, BigDecimal totalAmount,
                             BigDecimal paidAmount, BigDecimal pendingBalance, Status status,
                             List<SalePayment> payments) {
        public enum Status { OPEN, PAID }

        public CreditSale {
            payments = List.copyOf(payments);
        }

        public static CreditSale from(Sale sale) {
            BigDecimal total = sale.calculateTotal();
            BigDecimal paid = sale.calculateTotalPaid();
            BigDecimal pending = total.subtract(paid);
            return new CreditSale(sale.getId(), sale.getCreatedAt(), total, paid, pending,
                    pending.signum() == 0 ? Status.PAID : Status.OPEN, sale.getPayments());
        }
    }

    public record HistoricalDebt(BigDecimal pendingBalance, List<GeneralDebtMovement> movements) {
        public HistoricalDebt {
            movements = List.copyOf(movements);
        }
    }

    public record IndividualObligation(long obligationId, String concept, BigDecimal originalAmount,
                                       BigDecimal pendingAmount, GeneralObligation.Status status,
                                       List<GeneralDebtMovement> payments) {
        public IndividualObligation {
            payments = List.copyOf(payments);
        }
    }

    public record Summary(BigDecimal creditSalesPendingTotal, BigDecimal historicalDebtPendingTotal,
                          BigDecimal individualObligationsPendingTotal, BigDecimal grandTotalPending) {
    }
}
