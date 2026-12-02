package com.laexclusiva.service;

import com.laexclusiva.model.Customer;
import com.laexclusiva.model.CashCategory;
import com.laexclusiva.model.CashDirection;
import com.laexclusiva.model.CashMovement;
import com.laexclusiva.model.PaymentMethod;
import com.laexclusiva.model.MovementType;
import com.laexclusiva.model.Sale;
import com.laexclusiva.model.SaleLine;
import com.laexclusiva.model.SalePayment;
import com.laexclusiva.model.Seller;
import com.laexclusiva.model.StockMovement;
import com.laexclusiva.model.StockRequest;
import com.laexclusiva.persistence.jdbc.TransactionBoundary;
import com.laexclusiva.repository.CustomerBalanceAdjuster;
import com.laexclusiva.repository.CashMovementRepository;
import com.laexclusiva.repository.CustomerDebtQuery;
import com.laexclusiva.repository.CustomerRepositoryInterface;
import com.laexclusiva.repository.IdempotentSalePaymentAppender;
import com.laexclusiva.repository.IdempotentSaleRepository;
import com.laexclusiva.repository.InventoryStockAdjuster;
import com.laexclusiva.repository.ProductRepository;
import com.laexclusiva.repository.SaleRepository;
import com.laexclusiva.repository.SellerRepositoryInterface;
import com.laexclusiva.repository.StockMovementRepository;
import com.laexclusiva.time.BusinessTime;
import java.math.BigDecimal;
import java.time.Clock;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;

/** Coordina ventas y abonos JDBC dentro de una sola transacción compartida. */
public final class JdbcSalesWorkflow implements SalesWorkflow {
    private AuthorizationService saleAuthorization;

    /** Activa la exigencia de actor para la composición de la aplicación. */
    public JdbcSalesWorkflow requireAuthenticatedSales(AuthorizationService authorization) {
        java.util.Objects.requireNonNull(authorization).requireSessionAuthority();
        saleAuthorization = authorization;
        return this;
    }
    private final ProductRepository products;
    private final CustomerRepositoryInterface customers;
    private final SellerRepositoryInterface sellers;
    private final SaleRepository sales;
    private final IdempotentSaleRepository idempotentSales;
    private final IdempotentSalePaymentAppender payments;
    private final CustomerDebtQuery debtQuery;
    private final CustomerBalanceAdjuster customerBalances;
    private final InventoryStockAdjuster inventory;
    private final StockMovementRepository movements;
    private final TransactionBoundary transactions;
    private final CashMovementRepository cashMovements;
    private final Clock clock;

    /**
     * Crea el caso de uso con adaptadores que comparten proveedor y coordinador JDBC.
     */
    public JdbcSalesWorkflow(ProductRepository products, CustomerRepositoryInterface customers,
                             SellerRepositoryInterface sellers, SaleRepository sales,
                             IdempotentSalePaymentAppender payments, CustomerDebtQuery debtQuery,
                             CustomerBalanceAdjuster customerBalances, InventoryStockAdjuster inventory,
                             StockMovementRepository movements, TransactionBoundary transactions) {
        this(products, customers, sellers, sales, payments, debtQuery, customerBalances,
                inventory, movements, transactions, null, BusinessTime.systemClock());
    }

    /** Variante productiva que añade entradas de caja dentro de la misma transacción de venta y pago. */
    public JdbcSalesWorkflow(ProductRepository products, CustomerRepositoryInterface customers,
                             SellerRepositoryInterface sellers, SaleRepository sales,
                             IdempotentSalePaymentAppender payments, CustomerDebtQuery debtQuery,
                             CustomerBalanceAdjuster customerBalances, InventoryStockAdjuster inventory,
                             StockMovementRepository movements, TransactionBoundary transactions,
                             CashMovementRepository cashMovements) {
        this(products, customers, sellers, sales, payments, debtQuery, customerBalances, inventory,
                movements, transactions, cashMovements, BusinessTime.systemClock());
    }

    /**
     * Variante con reloj inyectable; su instante se interpreta en la zona comercial.
     *
     * @param products catálogo JDBC
     * @param customers clientes JDBC
     * @param sellers vendedores JDBC
     * @param sales repositorio de ventas
     * @param payments registrador idempotente de pagos
     * @param debtQuery consulta de deuda de ventas
     * @param customerBalances ajustador atómico del saldo del cliente
     * @param inventory ajustador de existencias
     * @param movements repositorio de movimientos de inventario
     * @param transactions límite transaccional compartido
     * @param cashMovements repositorio de caja para pagos asociados
     * @param clock reloj cuyo instante se convertirá a {@code America/Bogota}
     * @throws IllegalArgumentException si una dependencia obligatoria es nula
     */
    public JdbcSalesWorkflow(ProductRepository products, CustomerRepositoryInterface customers,
                             SellerRepositoryInterface sellers, SaleRepository sales,
                             IdempotentSalePaymentAppender payments, CustomerDebtQuery debtQuery,
                             CustomerBalanceAdjuster customerBalances, InventoryStockAdjuster inventory,
                             StockMovementRepository movements, TransactionBoundary transactions,
                             CashMovementRepository cashMovements, Clock clock) {
        if (products == null || customers == null || sellers == null || sales == null || payments == null
                || debtQuery == null || customerBalances == null || inventory == null || movements == null
                || transactions == null || clock == null) {
            throw new IllegalArgumentException("Todas las dependencias del flujo JDBC son obligatorias.");
        }
        this.products = products;
        this.customers = customers;
        this.sellers = sellers;
        this.sales = sales;
        this.idempotentSales = sales instanceof IdempotentSaleRepository repository ? repository : null;
        this.payments = payments;
        this.debtQuery = debtQuery;
        this.customerBalances = customerBalances;
        this.inventory = inventory;
        this.movements = movements;
        this.transactions = transactions;
        this.cashMovements = cashMovements;
        this.clock = clock;
    }

    /**
     * Registra venta, salidas de inventario, movimientos, pago inicial y saldo del cliente
     * atómicamente. Primero bloquea la fila del cliente y después ajusta las filas de inventario
     * por ID ascendente; las demás operaciones financieras del cliente adquieren el mismo primer
     * bloqueo para evitar leer saldos de versiones distintas.
     */
    @Override
    public Sale registerSale(List<StockRequest> lines, String sellerId, String customerId,
                             BigDecimal initialPayment) {
        return registerSale(lines, sellerId, customerId, initialPayment, UUID.randomUUID().toString());
    }

    /** {@inheritDoc} */
    @Override
    public Sale registerSale(List<StockRequest> lines, String sellerId, String customerId,
                             BigDecimal initialPayment, String idempotencyKey) {
        return registerSale(lines, sellerId, customerId, initialPayment, idempotencyKey, PaymentMethod.OTRO);
    }

    /** Registra el pago inicial con el medio informado en el libro de caja. */
    @Override
    public Sale registerSale(List<StockRequest> lines, String sellerId, String customerId,
                             BigDecimal initialPayment, String idempotencyKey, PaymentMethod paymentMethod) {
        requirePaymentMethod(paymentMethod);
        Long actor = saleAuthorization == null ? AuthorizationService.saleRegistrationActor(sellerId)
                : Long.valueOf(saleAuthorization.requireSaleRegistration(sellerId));
        List<StockRequest> requests = validateRequests(lines);
        requireId(sellerId, "El vendedor es obligatorio.");
        requireId(idempotencyKey, "La clave idempotente de la venta es obligatoria.");
        if (idempotencyKey.length() > 64) {
            throw new IllegalArgumentException("La clave idempotente supera 64 caracteres.");
        }
        if (customerId != null && customerId.isBlank()) {
            throw new IllegalArgumentException("El ID del cliente no puede estar vacío.");
        }
        String fingerprint = SaleRequestFingerprint.calculate(requests, sellerId, customerId, initialPayment);
        return transactions.inTransaction(() -> registerSaleInTransaction(
                requests, sellerId, customerId, initialPayment, idempotencyKey, fingerprint, paymentMethod, actor));
    }

    private Sale registerSaleInTransaction(List<StockRequest> requests, String sellerId,
                                           String customerId, BigDecimal initialPayment,
                                           String idempotencyKey, String fingerprint, PaymentMethod paymentMethod,
                                           Long actor) {
        Sale existing = findMatchingRequest(idempotencyKey, fingerprint);
        if (existing != null) {
            if (initialPayment.signum() > 0) verifyCashPaymentMethod("SALE-INITIAL:" + existing.getId(), paymentMethod);
            return existing;
        }

        Customer customer = customerId == null ? null : customers.findByIdForUpdate(customerId);
        if (customerId != null && customer == null) {
            throw new IllegalArgumentException("No existe el cliente " + customerId + ".");
        }
        // Otra transacción pudo terminar mientras esta esperaba el bloqueo del cliente.
        existing = findMatchingRequest(idempotencyKey, fingerprint);
        if (existing != null) {
            if (initialPayment.signum() > 0) verifyCashPaymentMethod("SALE-INITIAL:" + existing.getId(), paymentMethod);
            return existing;
        }

        Seller seller = sellers.findById(sellerId)
                .orElseThrow(() -> new IllegalArgumentException("No existe el vendedor " + sellerId + "."));

        if (!seller.isActive()) throw new IllegalArgumentException("El vendedor está inactivo.");

        Map<String, com.laexclusiva.model.BeerProduct> productById = new LinkedHashMap<>();
        List<SaleLine> saleLines = new ArrayList<>(requests.size());
        for (StockRequest request : requests) {
            com.laexclusiva.model.BeerProduct product = products.findById(request.productId())
                    .orElseThrow(() -> new IllegalArgumentException(
                            "No existe el producto " + request.productId() + "."));
            productById.put(product.getId(), product);
            saleLines.add(new SaleLine(product, request.presentation(), request.quantity()));
        }

        Sale sale = new Sale(BusinessTime.now(clock), seller, customer, saleLines, initialPayment,
                actor, null, actor);
        BigDecimal outstanding = sale.calculateBalance();
        if (customer != null) {
            requireConsistentCustomerBalance(customer);
        }
        if (outstanding.signum() > 0 && customer == null) {
            throw new IllegalArgumentException("Se requiere cliente para una venta con saldo pendiente.");
        }

        boolean inserted;
        if (idempotentSales == null) {
            sales.save(sale);
            inserted = true;
        } else {
            IdempotentSaleRepository.SaveResult saved =
                    idempotentSales.saveOnce(sale, idempotencyKey, fingerprint);
            if (!saved.inserted()) {
                verifyCashPaymentMethod("SALE-INITIAL:" + saved.sale().getId(), paymentMethod);
                return saved.sale();
            }
            inserted = true;
        }
        if (inserted) recordInitialCashReceipt(sale, paymentMethod);

        Map<String, Integer> unitsByProduct = requiredUnits(requests, productById);
        for (Map.Entry<String, Integer> entry : unitsByProduct.entrySet()) {
            inventory.decreaseStock(entry.getKey(), entry.getValue());
            movements.save(new StockMovement(entry.getKey(), MovementType.EXIT, entry.getValue(),
                    "Venta " + sale.getId(), BusinessTime.now(clock), null, null,
                    actor));
        }
        if (outstanding.signum() > 0) {
            customerBalances.increaseBalance(customerId, outstanding);
        }
        return sales.findById(sale.getId())
                .orElseThrow(() -> new IllegalStateException("PostgreSQL no devolvió la venta recién guardada."));
    }

    private Sale findMatchingRequest(String key, String fingerprint) {
        if (idempotentSales == null) return null;
        return idempotentSales.findByIdempotencyKey(key).map(record -> {
            if (!record.fingerprint().equals(fingerprint)) {
                throw new IllegalArgumentException("La clave de venta ya se usó con datos diferentes.");
            }
            return record.sale();
        }).orElse(null);
    }

    /**
     * Inserta un abono identificado y reduce el saldo agregado solo si PostgreSQL confirma que
     * la clave es nueva. La transacción bloquea primero la fila del cliente y después la venta,
     * el mismo orden que aplica una venta a crédito; así las lecturas de saldo y cartera pertenecen
     * a una única secuencia financiera hasta el commit.
     */
    @Override
    public Sale registerPayment(String saleId, BigDecimal amount, String idempotencyKey) {
        return registerPayment(saleId, amount, idempotencyKey, PaymentMethod.OTRO);
    }

    /** Registra el abono con el medio informado en el libro de caja. */
    @Override
    public Sale registerPayment(String saleId, BigDecimal amount, String idempotencyKey,
                                PaymentMethod paymentMethod) {
        requirePaymentMethod(paymentMethod);
        requireId(saleId, "La venta es obligatoria.");
        if (amount == null || amount.compareTo(BigDecimal.ZERO) <= 0) {
            throw new IllegalArgumentException("El importe del abono debe ser mayor que cero.");
        }
        if (idempotencyKey == null || idempotencyKey.isBlank() || idempotencyKey.length() > 64) {
            throw new IllegalArgumentException("La clave de idempotencia debe tener entre 1 y 64 caracteres.");
        }
        return transactions.inTransaction(() -> {
            String customerId = sales.findCustomerIdBySaleId(saleId);
            if (customerId == null) {
                throw new IllegalArgumentException("La venta no tiene un cliente asociado.");
            }
            Customer persistedCustomer = customers.findByIdForUpdate(customerId);
            if (persistedCustomer == null) {
                throw new IllegalStateException("No existe el cliente asociado a la venta.");
            }
            IdempotentSalePaymentAppender.AppendResult result =
                    payments.appendPaymentOnce(saleId, amount, idempotencyKey, AuthorizationService.operationUserId());
            if (result.inserted()) {
                BigDecimal salesDebtAfterPayment = debtQuery.findOutstandingSalesDebt(customerId);
                if (salesDebtAfterPayment.add(result.payment().getAmount())
                        .compareTo(persistedCustomer.getBalance()) > 0) {
                    throw new IllegalStateException(
                            "La cartera de ventas supera el saldo agregado del cliente; revise la inconsistencia.");
                }
                customerBalances.decreaseBalance(customerId, result.payment().getAmount());
                recordSaleInstallmentCash(saleId, result.payment(), idempotencyKey, paymentMethod);
            } else {
                verifyCashPaymentMethod("SALE-INSTALLMENT:" + saleId + ":" + idempotencyKey, paymentMethod);
            }
            return findById(saleId);
        });
    }

    private static void requirePaymentMethod(PaymentMethod method) {
        if (method == null) throw new IllegalArgumentException("El medio de pago es obligatorio.");
    }

    private void verifyCashPaymentMethod(String key, PaymentMethod requested) {
        if (cashMovements == null) return;
        cashMovements.findByIdempotencyKey(key).ifPresent(record -> {
            PaymentMethod recorded = record.movement().paymentMethod();
            if (requested != (recorded == null ? PaymentMethod.OTRO : recorded)) {
                throw new IllegalArgumentException("La clave de pago ya se usó con otro medio.");
            }
        });
    }

    private void recordInitialCashReceipt(Sale sale, PaymentMethod paymentMethod) {
        if (cashMovements == null || sale.getPayments().isEmpty()) return;
        com.laexclusiva.model.SalePayment payment = sale.getPayments().get(0);
        String source = sale.getId();
        CashMovement entry = new CashMovement(0, CashDirection.INCOME, CashCategory.SALE_INITIAL_PAYMENT,
                payment.getAmount(), payment.getTimestamp(), "Pago inicial de venta " + sale.getId(),
                "SALE-INITIAL:" + source, "SALE_INITIAL", source, payment.getReceivedByUserId(), paymentMethod);
        cashMovements.saveOnce(entry, CashWorkflowJdbc.cashFingerprint(entry));
    }

    private void recordSaleInstallmentCash(String saleId, SalePayment payment, String paymentKey,
                                           PaymentMethod paymentMethod) {
        if (cashMovements == null) return;
        String source = saleId + ":" + paymentKey;
        CashMovement entry = new CashMovement(0, CashDirection.INCOME, CashCategory.SALE_INSTALLMENT,
                payment.getAmount(), payment.getTimestamp(), "Abono a venta " + saleId,
                "SALE-INSTALLMENT:" + source, "SALE_INSTALLMENT", source, payment.getReceivedByUserId(), paymentMethod);
        cashMovements.saveOnce(entry, CashWorkflowJdbc.cashFingerprint(entry));
    }

    @Override
    public Sale findById(String saleId) {
        requireId(saleId, "La venta es obligatoria.");
        return sales.findById(saleId)
                .orElseThrow(() -> new IllegalArgumentException("No existe la venta " + saleId + "."));
    }

    @Override
    public List<Sale> listAll() {
        return sales.findAll();
    }

    @Override
    public BigDecimal outstandingSalesDebt(String customerId) {
        requireId(customerId, "El cliente es obligatorio.");
        return debtQuery.findOutstandingSalesDebt(customerId);
    }

    @Override
    public boolean supportsDurableIdempotency() {
        return true;
    }

    private void requireConsistentCustomerBalance(Customer customer) {
        BigDecimal salesDebt = debtQuery.findOutstandingSalesDebt(customer.getId());
        if (salesDebt.compareTo(customer.getBalance()) > 0) {
            throw new IllegalStateException(
                    "La cartera de ventas supera el saldo agregado del cliente; revise la inconsistencia.");
        }
    }

    private static Map<String, Integer> requiredUnits(List<StockRequest> requests,
                                                       Map<String, com.laexclusiva.model.BeerProduct> products) {
        Map<String, Integer> totals = new TreeMap<>(Comparator.naturalOrder());
        for (StockRequest request : requests) {
            int perPresentation = products.get(request.productId()).unitsFor(request.presentation());
            try {
                int units = Math.multiplyExact(perPresentation, request.quantity());
                totals.merge(request.productId(), units, Math::addExact);
            } catch (ArithmeticException overflow) {
                throw new IllegalArgumentException("La cantidad supera el máximo de unidades permitido.", overflow);
            }
        }
        return totals;
    }

    private static List<StockRequest> validateRequests(List<StockRequest> lines) {
        if (lines == null || lines.isEmpty() || lines.stream().anyMatch(line -> line == null)) {
            throw new IllegalArgumentException("La venta debe contener líneas válidas.");
        }
        return List.copyOf(lines);
    }

    private static void requireId(String id, String message) {
        if (id == null || id.isBlank()) {
            throw new IllegalArgumentException(message);
        }
    }
}
