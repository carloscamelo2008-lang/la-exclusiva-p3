package com.laexclusiva.service;

import com.laexclusiva.model.CustomerAccountStatement;
import com.laexclusiva.model.CustomerAccountStatement.CreditSale;
import com.laexclusiva.model.CustomerAccountStatement.HistoricalDebt;
import com.laexclusiva.model.CustomerAccountStatement.IndividualObligation;
import com.laexclusiva.model.CustomerDebtBreakdown;
import com.laexclusiva.model.Permission;
import com.laexclusiva.model.Sale;
import com.laexclusiva.model.UserSession;
import com.laexclusiva.persistence.jdbc.TransactionBoundary;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.function.Function;
import java.util.function.Supplier;

/** Consulta consolidada de Cartera con la autoridad y la instantánea de la composición activa. */
public final class CustomerAccountStatementService {
    private final CustomerService customers;
    private final Function<String, List<Sale>> creditSales;
    private final CustomerGeneralObligationService obligations;
    private final AuthorizationService authorization;
    private final TransactionBoundary transactions;
    private final Clock clock;

    public CustomerAccountStatementService(CustomerService customers, Function<String, List<Sale>> creditSales,
                                           CustomerGeneralObligationService obligations,
                                           AuthorizationService authorization, TransactionBoundary transactions,
                                           Clock clock) {
        this.customers = customers;
        this.creditSales = creditSales;
        this.obligations = obligations;
        this.authorization = authorization;
        this.transactions = transactions;
        this.clock = clock;
    }

    public static CustomerAccountStatementService inMemory(
            CustomerService customers, InMemorySalesWorkflow sales, InMemoryCustomerGeneralDebtWorkflow debt,
            CustomerGeneralObligationService obligations, AuthorizationService authorization, Clock clock) {
        TransactionBoundary snapshot = new TransactionBoundary() {
            @Override
            public <T> T inTransaction(Supplier<T> operation) {
                // Las escrituras de deuda consultan ventas en este mismo orden.
                synchronized (debt) {
                    synchronized (sales) {
                        return operation.get();
                    }
                }
            }
        };
        return new CustomerAccountStatementService(customers, sales::findCreditSalesByCustomer,
                obligations, authorization, snapshot, clock);
    }

    /**
     * Genera el estado con ventas que nacieron con saldo, incluidas las ya pagadas.
     * Para ventas históricas sin origen explícito, un pago único por el total, sin clave
     * de abono y con la misma marca de tiempo que la venta, se interpreta como contado.
     */
    public CustomerAccountStatement generateForCustomer(UserSession session, String customerId) {
        return authorization.execute(session, Permission.VIEW_PORTFOLIO, () -> generateForCustomer(customerId));
    }

    /** Se puede invocar dentro de una operación autorizada por esta misma composición. */
    public CustomerAccountStatement generateForCustomer(String customerId) {
        authorization.requireOperation(Permission.VIEW_PORTFOLIO);
        return transactions.inReadOnlyRepeatableRead(() -> load(customerId));
    }

    private CustomerAccountStatement load(String customerId) {
        Instant generatedAt = clock.instant();
        var customer = customers.getCustomerById(customerId);
        var sales = creditSales.apply(customer.getId()).stream().map(CreditSale::from).toList();
        BigDecimal salesPending = sales.stream().map(CreditSale::pendingBalance)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal aggregate = customer.getBalance();
        var debt = obligations.readSnapshot(customer.getId(),
                new CustomerDebtBreakdown(aggregate, salesPending, aggregate.subtract(salesPending)));
        var historical = new HistoricalDebt(debt.historical().pendingAmount(), debt.historical().movements());
        var individual = debt.individual().stream().map(item -> {
            var row = item.obligation();
            return new IndividualObligation(row.id(), row.concept(), row.originalAmount(),
                    row.pendingAmount(), row.status(), item.payments());
        }).toList();
        return new CustomerAccountStatement(customer.getId(), customer.getName(), generatedAt, sales,
                historical, individual);
    }
}
