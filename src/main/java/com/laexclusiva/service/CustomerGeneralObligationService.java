package com.laexclusiva.service;

import static com.laexclusiva.service.CustomerGeneralDebtWorkflowJdbc.requireCustomerId;
import static com.laexclusiva.service.CustomerGeneralDebtWorkflowJdbc.requireKey;
import static com.laexclusiva.service.CustomerGeneralDebtWorkflowJdbc.requireMoney;
import static com.laexclusiva.service.CustomerGeneralDebtWorkflowJdbc.requireText;

import com.laexclusiva.model.CustomerDebtBreakdown;
import com.laexclusiva.model.CustomerGeneralObligations;
import com.laexclusiva.model.GeneralDebtMovement;
import com.laexclusiva.model.GeneralDebtMovementType;
import com.laexclusiva.model.GeneralObligation;
import com.laexclusiva.model.PaymentMethod;
import com.laexclusiva.model.Permission;
import com.laexclusiva.model.UserSession;
import com.laexclusiva.persistence.jdbc.TransactionBoundary;
import com.laexclusiva.repository.CashMovementRepository;
import com.laexclusiva.repository.CustomerBalanceAdjuster;
import com.laexclusiva.repository.CustomerGeneralDebtMovementRepository;
import com.laexclusiva.repository.GeneralObligationRepository;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Objects;
import java.util.stream.Collectors;

/**
 * Contrato de Cartera con autorización vigente e idempotencia en ambas composiciones.
 */
public final class CustomerGeneralObligationService {
    private static final String CATEGORY = "Obligación individual";
    private final CustomerGeneralDebtWorkflow generalDebt;
    private final AuthorizationService authorization;
    private final GeneralObligationRepository obligations;
    private final CustomerGeneralDebtMovementRepository movements;
    private final CustomerBalanceAdjuster balances;
    private final CashMovementRepository cash;
    private final TransactionBoundary transactions;
    private final Clock clock;

    public CustomerGeneralObligationService(CustomerGeneralDebtWorkflowJdbc generalDebt,
            GeneralObligationRepository obligations, CustomerGeneralDebtMovementRepository movements,
            CustomerBalanceAdjuster balances, CashMovementRepository cash, TransactionBoundary transactions, Clock clock,
            AuthorizationService authorization) {
        this(generalDebt, obligations, movements, balances, transactions, clock, authorization, Objects.requireNonNull(cash));
    }

    public static CustomerGeneralObligationService inMemory(InMemoryCustomerGeneralDebtWorkflow ledger,
            Clock clock, AuthorizationService authorization) {
        // Caja en memoria proyecta los abonos del libro compartido, sin duplicar escrituras.
        var storage = ledger.obligationStorage();
        return new CustomerGeneralObligationService(ledger, storage, storage, storage, storage,
                clock, authorization, null);
    }

    private CustomerGeneralObligationService(CustomerGeneralDebtWorkflow generalDebt,
            GeneralObligationRepository obligations, CustomerGeneralDebtMovementRepository movements,
            CustomerBalanceAdjuster balances, TransactionBoundary transactions, Clock clock,
            AuthorizationService authorization, CashMovementRepository cash) {
        this.generalDebt = Objects.requireNonNull(generalDebt);
        this.obligations = Objects.requireNonNull(obligations);
        this.movements = Objects.requireNonNull(movements);
        this.balances = Objects.requireNonNull(balances);
        this.cash = cash;
        this.transactions = Objects.requireNonNull(transactions);
        this.clock = Objects.requireNonNull(clock);
        this.authorization = Objects.requireNonNull(authorization);
        authorization.requireSessionAuthority();
    }

    public GeneralObligation create(UserSession session, String customerId, String concept, BigDecimal amount, String key) {
        return authorization.execute(session, Permission.REGISTER_GENERAL_DEBT, () ->
                create(customerId, concept, amount, key, AuthorizationService.operationUserId()));
    }

    /** Crea una obligación y su cargo. Un reintento devuelve la obligación persistida. */
    public GeneralObligation create(String customerId, String concept, BigDecimal amount, String key, long actorUserId) {
        long actor = requireActor(Permission.REGISTER_GENERAL_DEBT, actorUserId);
        String customer = requireCustomerId(customerId);
        String description = requireText(concept, "El concepto es obligatorio.", 2000);
        BigDecimal total = requireMoney(amount);
        requireKey(key);
        String fingerprint = FinancialRequestFingerprint.calculate("OBLIGATION_CREATE", customer, description,
                total.toPlainString(), Long.toString(actor));
        return transactions.inTransaction(() -> {
            // Mismo orden de bloqueo que ventas y deuda histórica: primero el cliente.
            var balance = generalDebt.findBalance(customer);
            var existing = replay(key, fingerprint);
            if (existing != null) return findObligation(existing.obligationId());
            historicalPending(customer, balance);
            var now = LocalDateTime.now(clock);
            var obligation = obligations.insert(new GeneralObligation(0, customer, description, total, total,
                    GeneralObligation.Status.OPEN, now, actor, key)).orElse(null);
            if (obligation == null) {
                var concurrent = replay(key, fingerprint);
                if (concurrent != null) return findObligation(concurrent.obligationId());
                throw new IllegalStateException("La obligación registrada no tiene un cargo asociado.");
            }
            append(new GeneralDebtMovement(0, customer, GeneralDebtMovementType.DEBT_INCREASE, total,
                    obligation.createdAt(), CATEGORY, description, key, null, null, obligation.id()), fingerprint);
            balances.increaseBalance(customer, total);
            return obligation;
        });
    }

    public GeneralDebtMovement pay(UserSession session, long obligationId, BigDecimal amount, PaymentMethod method, String key) {
        return authorization.execute(session, Permission.REGISTER_PAYMENT, () ->
                pay(obligationId, amount, method, key, AuthorizationService.operationUserId()));
    }

    /** Aplica un abono dirigido y devuelve su movimiento persistido, también en reintentos. */
    public GeneralDebtMovement pay(long obligationId, BigDecimal amount, PaymentMethod method, String key,
                                   long actorUserId) {
        long actor = requireActor(Permission.REGISTER_PAYMENT, actorUserId);
        if (obligationId <= 0 || method == null) {
            throw new IllegalArgumentException("La obligación y el medio de pago son obligatorios.");
        }
        BigDecimal payment = requireMoney(amount);
        requireKey(key);
        String fingerprint = FinancialRequestFingerprint.calculate("OBLIGATION_PAYMENT", Long.toString(obligationId),
                payment.toPlainString(), method.name(), Long.toString(actor));
        return transactions.inTransaction(() -> {
            var existing = replay(key, fingerprint);
            if (existing != null) return existing;
            String customer = findObligation(obligationId).customerId();
            var balance = generalDebt.findBalance(customer);
            existing = replay(key, fingerprint);
            if (existing != null) return existing;
            var obligation = obligations.lock(obligationId).orElseThrow(CustomerGeneralObligationService::missing);
            historicalPending(customer, balance);
            obligations.updatePending(obligation.applyPayment(payment));
            var movement = append(new GeneralDebtMovement(0, customer, GeneralDebtMovementType.PAYMENT, payment,
                    LocalDateTime.now(clock), CATEGORY, obligation.concept(), key, actor, method,
                    obligationId), fingerprint);
            balances.decreaseBalance(customer, payment);
            if (cash != null) CustomerGeneralDebtWorkflowJdbc.recordCashReceipt(cash, movement, method);
            return movement;
        });
    }

    public CustomerGeneralObligations findByCustomer(UserSession session, String customerId) {
        return authorization.execute(session, Permission.VIEW_PORTFOLIO, () -> findByCustomer(customerId));
    }

    /** Consulta coherente de historial agregado, obligaciones individuales y abonos vinculados. */
    public CustomerGeneralObligations findByCustomer(String customerId) {
        authorization.requireOperation(Permission.VIEW_PORTFOLIO);
        String customer = requireCustomerId(customerId);
        return transactions.inTransaction(() -> readSnapshot(customer, generalDebt.findBalance(customer)));
    }

    /** Proyecta el libro dentro de la instantánea ya abierta por la consulta consolidada. */
    CustomerGeneralObligations readSnapshot(String customer, CustomerDebtBreakdown balance) {
        var history = movements.find(customer, null, null, null);
        var payments = history.stream()
                .filter(row -> row.obligationId() != null && row.type() == GeneralDebtMovementType.PAYMENT)
                .collect(Collectors.groupingBy(GeneralDebtMovement::obligationId));
        var individual = obligations.findByCustomer(customer).stream()
                .map(row -> new CustomerGeneralObligations.Individual(row, payments.getOrDefault(row.id(), List.of())))
                .toList();
        var individualPending = individual.stream().map(item -> item.obligation().pendingAmount())
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        var historical = new CustomerGeneralObligations.Historical(
                CustomerGeneralDebtWorkflowJdbc.historicalPending(balance, individualPending),
                history.stream().filter(row -> row.obligationId() == null).toList());
        return new CustomerGeneralObligations(historical, individual);
    }

    private GeneralObligation findObligation(long id) {
        return obligations.find(id).orElseThrow(CustomerGeneralObligationService::missing);
    }

    private GeneralDebtMovement replay(String key, String fingerprint) {
        var existing = movements.findByIdempotencyKey(key).orElse(null);
        if (existing == null) return null;
        if (!fingerprint.equals(existing.fingerprint()) || existing.movement().obligationId() == null) {
            throw new IllegalArgumentException("La clave de deuda general ya se usó con datos diferentes.");
        }
        return existing.movement();
    }

    private GeneralDebtMovement append(GeneralDebtMovement movement, String fingerprint) {
        var saved = movements.saveOnce(movement, fingerprint);
        if (!saved.inserted()) throw new IllegalStateException("El movimiento ya fue registrado.");
        return saved.movement();
    }

    private long requireActor(Permission permission, long actorUserId) {
        long authenticatedActor = authorization.requireOperation(permission);
        if (actorUserId <= 0 || authenticatedActor != actorUserId) {
            throw new SecurityException("El actor de cartera no coincide con la sesión autorizada.");
        }
        return authenticatedActor;
    }

    private BigDecimal historicalPending(String customer, com.laexclusiva.model.CustomerDebtBreakdown balance) {
        return CustomerGeneralDebtWorkflowJdbc.historicalPending(balance, movements.individualPending(customer));
    }

    private static IllegalArgumentException missing() {
        return new IllegalArgumentException("No existe la obligación general indicada.");
    }
}
