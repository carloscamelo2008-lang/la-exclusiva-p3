package com.laexclusiva.service;

import com.laexclusiva.model.Customer;
import com.laexclusiva.model.CustomerDebtBreakdown;
import com.laexclusiva.model.GeneralDebtMovement;
import com.laexclusiva.model.GeneralDebtMovementType;
import com.laexclusiva.model.GeneralObligation;
import com.laexclusiva.model.PaymentMethod;
import com.laexclusiva.persistence.jdbc.TransactionBoundary;
import com.laexclusiva.repository.CustomerBalanceAdjuster;
import com.laexclusiva.repository.CustomerGeneralDebtMovementRepository;
import com.laexclusiva.repository.CustomerGeneralDebtMovementRepository.RequestRecord;
import com.laexclusiva.repository.GeneralObligationRepository;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Supplier;

/** Implementación demostrativa de deuda general cuya bitácora dura mientras se ejecuta la aplicación. */
public final class InMemoryCustomerGeneralDebtWorkflow implements CustomerGeneralDebtWorkflow {
    private final CustomerService customers;
    private final SalesWorkflow sales;
    private final Map<String, RequestRecord> requests = new HashMap<>();
    private final List<GeneralDebtMovement> movements = new ArrayList<>();
    private volatile List<GeneralDebtMovement> committedMovements = List.of();
    private final Map<Long, GeneralObligation> obligations = new LinkedHashMap<>();
    private long nextId = 1;
    private long nextObligationId = 1;
    private final ObligationStorage obligationStorage = new ObligationStorage();

    ObligationStorage obligationStorage() {
        return obligationStorage;
    }

    /** Compone la lógica de deuda general existente con la consulta de cartera en memoria. */
    public InMemoryCustomerGeneralDebtWorkflow(CustomerService customers, SalesWorkflow sales) {
        if (customers == null || sales == null) throw new IllegalArgumentException("Los servicios son obligatorios.");
        this.customers = customers;
        this.sales = sales;
    }

    @Override
    public synchronized CustomerDebtBreakdown findBalance(String customerId) {
        Customer customer = customers.getCustomerById(requireCustomerId(customerId));
        BigDecimal salesBalance = sales.outstandingSalesDebt(customerId);
        return new CustomerDebtBreakdown(customer.getBalance(), salesBalance,
                customer.getBalance().subtract(salesBalance));
    }

    @Override
    public GeneralDebtMovement registerDebt(String customerId, BigDecimal amount, String category,
                                            String description, String key) {
        return register(GeneralDebtMovementType.DEBT_INCREASE, customerId, amount, category, description, key, null);
    }

    @Override
    public GeneralDebtMovement registerPayment(String customerId, BigDecimal amount, String category,
                                               String description, String key, PaymentMethod paymentMethod) {
        if (paymentMethod == null) throw new IllegalArgumentException("El medio de pago es obligatorio.");
        return register(GeneralDebtMovementType.PAYMENT, customerId, amount, category, description, key, paymentMethod);
    }

    private synchronized GeneralDebtMovement register(GeneralDebtMovementType type, String customerId,
                                                       BigDecimal amount, String category,
                                                       String description, String key, PaymentMethod paymentMethod) {
        String id = requireCustomerId(customerId);
        if (amount == null || amount.signum() <= 0 || category == null || category.isBlank()
                || description == null || description.isBlank() || key == null || key.isBlank()) {
            throw new IllegalArgumentException("Importe, categoría, descripción y clave son obligatorios.");
        }
        String fingerprint = FinancialRequestFingerprint.calculate(type.name(), id,
                amount.stripTrailingZeros().toPlainString(), category.trim(), description.trim());
        RequestRecord old = requests.get(key);
        if (old != null) {
            if (!old.fingerprint().equals(fingerprint) || old.movement().paymentMethod() != paymentMethod) {
                throw new IllegalArgumentException("La clave financiera ya se usó con datos diferentes.");
            }
            return old.movement();
        }
        CustomerDebtBreakdown current = findBalance(id);
        if (!current.isConsistent()) {
            throw new IllegalStateException("La cartera de ventas supera el saldo agregado del cliente.");
        }
        if (type == GeneralDebtMovementType.PAYMENT && amount.compareTo(
                CustomerGeneralDebtWorkflowJdbc.historicalPending(current, obligationStorage.individualPending(id))) > 0) {
            throw new IllegalArgumentException("El abono supera la deuda general disponible.");
        }
        if (type == GeneralDebtMovementType.DEBT_INCREASE) customers.addDebtToCustomer(id, amount);
        else customers.applyPaymentToCustomer(id, amount);
        GeneralDebtMovement movement = new GeneralDebtMovement(nextId++, id, type, amount,
                LocalDateTime.now(), category.trim(), description.trim(), key,
                type == GeneralDebtMovementType.PAYMENT ? AuthorizationService.operationUserId() : null,
                paymentMethod);
        movements.add(movement);
        requests.put(key, new RequestRecord(movement, fingerprint));
        committedMovements = List.copyOf(movements);
        return movement;
    }

    @Override
    // El guard de clientes consulta la bitacora con el repositorio bloqueado.
    public List<GeneralDebtMovement> listMovements(String customerId, LocalDate from,
                                                                LocalDate through, String category) {
        if (from != null && through != null && from.isAfter(through)) {
            throw new IllegalArgumentException("La fecha inicial no puede ser posterior a la final.");
        }
        return committedMovements.stream()
                .filter(movement -> customerId == null || movement.customerId().equals(customerId))
                .filter(movement -> from == null || !movement.occurredAt().toLocalDate().isBefore(from))
                .filter(movement -> through == null || !movement.occurredAt().toLocalDate().isAfter(through))
                .filter(movement -> category == null || category.isBlank()
                        || movement.category().equals(category.trim()))
                .toList();
    }

    @Override public boolean supportsDurableIdempotency() { return false; }

    /** Adaptador interno. Las operaciones de obligaciones comparten el monitor del libro histórico. */
    final class ObligationStorage implements CustomerGeneralDebtMovementRepository, GeneralObligationRepository,
            CustomerBalanceAdjuster, TransactionBoundary {

        @Override
        public <T> T inTransaction(Supplier<T> operation) {
            synchronized (InMemoryCustomerGeneralDebtWorkflow.this) {
                return executeLocked(operation);
            }
        }

        private <T> T executeLocked(Supplier<T> operation) {
            var previousObligations = new LinkedHashMap<>(obligations);
            int previousMovementCount = movements.size();
            try {
                T result = operation.get();
                if (movements.size() != previousMovementCount) committedMovements = List.copyOf(movements);
                return result;
            } catch (RuntimeException failure) {
                obligations.clear();
                obligations.putAll(previousObligations);
                while (movements.size() > previousMovementCount) {
                    requests.remove(movements.remove(movements.size() - 1).idempotencyKey());
                }
                throw failure;
            }
        }

        @Override
        public Optional<RequestRecord> findByIdempotencyKey(String key) {
            return Optional.ofNullable(requests.get(key));
        }

        @Override
        public SaveResult saveOnce(GeneralDebtMovement movement, String fingerprint) {
            RequestRecord prior = requests.get(movement.idempotencyKey());
            if (prior != null) {
                if (!prior.fingerprint().equals(fingerprint)) {
                    throw new IllegalArgumentException("La clave financiera ya se usó con datos diferentes.");
                }
                return new SaveResult(prior.movement(), false);
            }
            var saved = new GeneralDebtMovement(nextId++, movement.customerId(), movement.type(), movement.amount(),
                    movement.occurredAt(), movement.category(), movement.description(), movement.idempotencyKey(),
                    movement.receivedByUserId(), movement.paymentMethod(), movement.obligationId());
            movements.add(saved);
            requests.put(saved.idempotencyKey(), new RequestRecord(saved, fingerprint));
            return new SaveResult(saved, true);
        }

        @Override
        public List<GeneralDebtMovement> find(String customerId, LocalDate from, LocalDate through, String category) {
            return listMovements(customerId, from, through, category);
        }

        @Override
        public BigDecimal individualPending(String customerId) {
            return findByCustomer(customerId).stream().map(GeneralObligation::pendingAmount)
                    .reduce(BigDecimal.ZERO, BigDecimal::add);
        }

        @Override
        public Optional<GeneralObligation> insert(GeneralObligation obligation) {
            var saved = new GeneralObligation(nextObligationId++, obligation.customerId(), obligation.concept(),
                    obligation.originalAmount(), obligation.pendingAmount(), obligation.status(), obligation.createdAt(),
                    obligation.createdByUserId(), obligation.idempotencyKey());
            obligations.put(saved.id(), saved);
            return Optional.of(saved);
        }

        @Override
        public Optional<GeneralObligation> find(long id) {
            return Optional.ofNullable(obligations.get(id));
        }

        @Override
        public Optional<GeneralObligation> lock(long id) {
            return find(id);
        }

        @Override
        public void updatePending(GeneralObligation obligation) {
            obligations.put(obligation.id(), obligation);
        }

        @Override
        public List<GeneralObligation> findByCustomer(String customerId) {
            return obligations.values().stream().filter(row -> row.customerId().equals(customerId)).toList();
        }

        @Override
        public BigDecimal increaseBalance(String customerId, BigDecimal amount) {
            BigDecimal result = customers.getCustomerById(customerId).getBalance().add(amount);
            customers.addDebtToCustomer(customerId, amount);
            return result;
        }

        @Override
        public BigDecimal decreaseBalance(String customerId, BigDecimal amount) {
            BigDecimal result = customers.getCustomerById(customerId).getBalance().subtract(amount);
            customers.applyPaymentToCustomer(customerId, amount);
            return result;
        }
    }

    private static String requireCustomerId(String id) {
        if (id == null || id.isBlank()) throw new IllegalArgumentException("El cliente es obligatorio.");
        return id;
    }

}
