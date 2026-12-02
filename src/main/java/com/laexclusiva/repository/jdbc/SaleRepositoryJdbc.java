package com.laexclusiva.repository.jdbc;

import com.laexclusiva.model.BeerProduct;
import com.laexclusiva.model.ContainerType;
import com.laexclusiva.model.Customer;
import com.laexclusiva.model.Sale;
import com.laexclusiva.model.SaleLine;
import com.laexclusiva.model.SalePayment;
import com.laexclusiva.model.PaymentMethod;
import com.laexclusiva.model.SalePresentation;
import com.laexclusiva.model.Seller;
import com.laexclusiva.persistence.jdbc.JdbcConnectionProvider;
import com.laexclusiva.persistence.jdbc.JdbcPersistenceException;
import com.laexclusiva.persistence.jdbc.JdbcTransactionManager;
import com.laexclusiva.repository.IdempotentSalePaymentAppender;
import com.laexclusiva.repository.IdempotentSaleRepository;
import com.laexclusiva.repository.SaleRepository;
import com.laexclusiva.time.BusinessTime;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Implementación JDBC del historial de ventas.
 *
 * <p>Las inserciones de cabecera, líneas y pago inicial se confirman en una sola transacción.
 * Los abonos nuevos requieren una clave idempotente y bloquean primero la fila del cliente asociado
 * y luego la venta; las actualizaciones por instantánea se rechazan. Las consultas cargan relaciones
 * por lotes y conservan los snapshots SQL.</p>
 */
public final class SaleRepositoryJdbc implements SaleRepository, IdempotentSalePaymentAppender,
        IdempotentSaleRepository {

    private static final String SALE_SELECT = """
            SELECT s.id AS sale_id, s.created_at, s.registered_by_user_id, se.id AS seller_id, se.name AS seller_name,
                   se.phone AS seller_phone, se.address AS seller_address, se.active AS seller_active,
                   c.id AS customer_id, c.name AS customer_name, c.phone AS customer_phone,
                   c.address AS customer_address, c.balance AS customer_balance
            FROM sale s
            JOIN seller se ON se.id = s.seller_id
            LEFT JOIN customer c ON c.id = s.customer_id
            """;

    private final JdbcConnectionProvider connectionProvider;
    private final JdbcTransactionManager transactionManager;
    private final Clock clock;

    /**
     * Crea el adaptador con el proveedor compartido y el coordinador transaccional de JDBC.
     *
     * @param connectionProvider proveedor de conexiones PostgreSQL
     * @param transactionManager coordinador que comparte conexión y controla commit/rollback
     * @throws IllegalArgumentException si alguna dependencia es nula
     */
    public SaleRepositoryJdbc(JdbcConnectionProvider connectionProvider,
                              JdbcTransactionManager transactionManager) {
        this(connectionProvider, transactionManager, BusinessTime.systemClock());
    }

    /**
     * Crea el adaptador con una fuente temporal controlable para pruebas deterministas.
     *
     * @param connectionProvider proveedor JDBC compartido
     * @param transactionManager coordinador de transacciones
     * @param clock reloj usado para fechar abonos nuevos
     * @throws IllegalArgumentException si alguna dependencia es nula
     */
    public SaleRepositoryJdbc(JdbcConnectionProvider connectionProvider,
                              JdbcTransactionManager transactionManager, Clock clock) {
        if (connectionProvider == null || transactionManager == null || clock == null) {
            throw new IllegalArgumentException("El proveedor JDBC, el coordinador y el reloj son obligatorios.");
        }
        this.connectionProvider = connectionProvider;
        this.transactionManager = transactionManager;
        this.clock = clock;
    }

    /**
     * Guarda una venta nueva, sus snapshots de líneas y el pago inicial positivo en una transacción.
     *
     * @param sale venta completa que se desea insertar
     * @throws IllegalArgumentException si la venta o sus importes no cumplen el contrato del esquema,
     *                                  o si ya existe el ID
     * @throws JdbcPersistenceException si falla una sentencia SQL; la transacción completa se revierte
     */
    @Override
    public void save(Sale sale) {
        validateSale(sale);
        transactionManager.inTransaction(() -> connectionProvider.withConnection(connection -> {
            insertSale(connection, sale, null, null);
            for (SaleLine line : sale.getLines()) {
                insertLine(connection, sale.getId(), line);
            }
            for (SalePayment payment : sale.getPayments()) {
                insertPayment(connection, sale.getId(), payment, null);
            }
            return null;
        }));
    }

    /** {@inheritDoc} */
    @Override
    public Optional<RequestRecord> findByIdempotencyKey(String idempotencyKey) {
        requireSaleKey(idempotencyKey);
        return connectionProvider.withConnection(connection -> {
            String sql = "SELECT id, request_fingerprint FROM sale WHERE idempotency_key = ?";
            String saleId;
            String fingerprint;
            try (PreparedStatement statement = connection.prepareStatement(sql)) {
                statement.setString(1, idempotencyKey);
                try (ResultSet resultSet = statement.executeQuery()) {
                    if (!resultSet.next()) return Optional.empty();
                    saleId = resultSet.getString("id");
                    fingerprint = resultSet.getString("request_fingerprint").trim();
                }
            }
            Sale sale = findById(saleId).orElseThrow(() -> new JdbcPersistenceException(
                    "La clave de venta apunta a una cabecera que no puede reconstruirse."));
            return Optional.of(new RequestRecord(sale, fingerprint));
        });
    }

    /** {@inheritDoc} */
    @Override
    public SaveResult saveOnce(Sale sale, String idempotencyKey, String fingerprint) {
        validateSale(sale);
        requireSaleKey(idempotencyKey);
        requireFingerprint(fingerprint);
        return transactionManager.inTransaction(() -> connectionProvider.withConnection(connection -> {
            String sql = """
                    INSERT INTO sale (id, created_at, seller_id, customer_id, idempotency_key, request_fingerprint,
                        registered_by_user_id)
                    VALUES (?, ?, ?, ?, ?, ?, ?)
                    ON CONFLICT (idempotency_key) DO NOTHING
                    """;
            int inserted;
            try (PreparedStatement statement = connection.prepareStatement(sql)) {
                statement.setString(1, sale.getId());
                statement.setObject(2, normalize(sale.getCreatedAt()));
                statement.setString(3, sale.getSeller().getId());
                if (sale.getCustomer() == null) statement.setNull(4, java.sql.Types.VARCHAR);
                else statement.setString(4, sale.getCustomer().getId());
                statement.setString(5, idempotencyKey);
                statement.setString(6, fingerprint);
                statement.setObject(7, sale.getRegisteredByUserId(), java.sql.Types.BIGINT);
                inserted = statement.executeUpdate();
            }
            if (inserted == 0) {
                RequestRecord existing = findRequestRecord(connection, idempotencyKey);
                if (existing == null) {
                    throw new JdbcPersistenceException("PostgreSQL no devolvió la venta asociada a la clave usada.");
                }
                if (!existing.fingerprint().equals(fingerprint)) {
                    throw new IllegalArgumentException("La clave de venta ya se usó con datos diferentes.");
                }
                Sale persisted = findById(existing.sale().getId()).orElseThrow(() ->
                        new JdbcPersistenceException("No se pudo reconstruir la venta idempotente."));
                return new SaveResult(persisted, false);
            }
            for (SaleLine line : sale.getLines()) insertLine(connection, sale.getId(), line);
            for (SalePayment payment : sale.getPayments()) insertPayment(connection, sale.getId(), payment, null);
            return new SaveResult(sale, true);
        }));
    }

    /**
     * Rechaza las actualizaciones por instantánea, que no incluyen una clave de pago persistente.
     *
     * @param sale estado recibido; no se inspecciona ni se persiste
     * @throws UnsupportedOperationException siempre; use {@link #appendPayment(String, BigDecimal, String)}
     */
    @Override
    public void update(Sale sale) {
        throw new UnsupportedOperationException(
                "La actualización por instantánea no es segura; registre abonos mediante appendPayment.");
    }

    /** {@inheritDoc} */
    @Override
    public SalePayment appendPayment(String saleId, BigDecimal amount, String idempotencyKey) {
        return appendPaymentOnce(saleId, amount, idempotencyKey).payment();
    }

    /** {@inheritDoc} */
    @Override
    public AppendResult appendPaymentOnce(String saleId, BigDecimal amount, String idempotencyKey) {
        return appendPaymentOnce(saleId, amount, idempotencyKey, null);
    }

    @Override
    public AppendResult appendPaymentOnce(String saleId, BigDecimal amount, String idempotencyKey, Long receiverId) {
        requireId(saleId, "El identificador de venta es obligatorio.");
        if (saleId.length() > 48) throw new IllegalArgumentException("El identificador supera el límite SQL.");
        BigDecimal normalizedAmount = requireMoney(amount, "importe del abono");
        if (idempotencyKey == null || idempotencyKey.isBlank() || idempotencyKey.length() > 64) {
            throw new IllegalArgumentException("La clave de idempotencia debe tener entre 1 y 64 caracteres.");
        }
        return transactionManager.inTransaction(() -> connectionProvider.withConnection(connection -> {
            String customerId = findCustomerId(connection, saleId);
            if (customerId != null) {
                lockCustomerForPayment(connection, customerId);
            }
            findHeader(connection, saleId, true).orElseThrow(() ->
                    new IllegalArgumentException("No existe una venta con el ID: " + saleId));
            SalePayment existing = findPaymentByKey(connection, saleId, idempotencyKey);
            if (existing != null) {
                if (existing.getAmount().compareTo(normalizedAmount) != 0) {
                    throw new IllegalArgumentException("La clave de idempotencia ya se registró con otro importe.");
                }
                return new AppendResult(existing, false);
            }
            BigDecimal[] totals = findSaleTotals(connection, saleId);
            BigDecimal balance = totals[0].subtract(totals[1]);
            if (normalizedAmount.compareTo(balance) > 0) {
                throw new IllegalArgumentException("El abono supera el saldo pendiente de la venta.");
            }
            SalePayment payment = new SalePayment(normalizedAmount, normalize(BusinessTime.now(clock)), receiverId);
            insertPayment(connection, saleId, payment, idempotencyKey);
            return new AppendResult(payment, true);
        }));
    }

    /**
     * Rechaza el borrado físico para conservar la historia comercial y financiera.
     *
     * @param id identificador de venta (no se ejecuta SQL para ningún ID)
     * @throws UnsupportedOperationException siempre; las ventas no se eliminan desde el adaptador JDBC
     */
    @Override
    public void deleteById(String id) {
        throw new UnsupportedOperationException(
                "El historial de ventas JDBC no admite borrado físico; use rollback dentro de la transacción.");
    }

    /**
     * Recupera cabecera, líneas y pagos sin generar una identidad nueva ni consultar precios actuales.
     *
     * @param id identificador de venta
     * @return venta íntegra o vacío cuando no existe
     * @throws IllegalArgumentException si el identificador es nulo o está en blanco
     * @throws JdbcPersistenceException si falla la consulta o los datos almacenados violan el modelo
     */
    @Override
    public Optional<Sale> findById(String id) {
        requireId(id, "El identificador de venta es obligatorio.");
        return connectionProvider.withConnection(connection -> {
            Optional<Header> header = findHeader(connection, id, false);
            if (header.isEmpty()) {
                return Optional.empty();
            }
            return Optional.of(loadSale(connection, header.orElseThrow()));
        });
    }

    /**
     * Recupera solo la clave foránea del cliente, sin leer saldos, líneas ni pagos antes del bloqueo.
     *
     * @param saleId identificador de la venta
     * @return identificador de cliente o {@code null} cuando la venta no tiene cliente
     * @throws IllegalArgumentException si el ID es inválido o la venta no existe
     * @throws JdbcPersistenceException si PostgreSQL no puede ejecutar la consulta
     */
    @Override
    public String findCustomerIdBySaleId(String saleId) {
        requireId(saleId, "El identificador de venta es obligatorio.");
        return connectionProvider.withConnection(connection -> findCustomerId(connection, saleId));
    }

    /**
     * Lista ventas por fecha e ID, cargando líneas y pagos en dos consultas agrupadas.
     *
     * @return ventas completas en orden determinista
     * @throws JdbcPersistenceException si falla SQL o hay datos persistidos inconsistentes
     */
    @Override
    public List<Sale> findAll() {
        return findSales(null);
    }

    /**
     * Conserva las ventas a crédito incluso si ya se saldaron. Excluye como contado el pago
     * sin clave que cubre el total y tiene exactamente la marca de tiempo de la venta. Una
     * clave de abono o una marca posterior identifica un pago posterior, incluso el mismo día.
     * Para los registros legados sin clave, un único pago total con la misma marca es
     * indistinguible del pago inicial y se clasifica como contado.
     */
    public List<Sale> findCreditSalesByCustomer(String customerId) {
        if (customerId == null || customerId.isBlank()) {
            throw new IllegalArgumentException("El cliente es obligatorio.");
        }
        return findSales(customerId);
    }

    private List<Sale> findSales(String customerId) {
        return connectionProvider.withConnection(connection -> {
            List<Header> headers = findHeaders(connection, customerId);
            if (headers.isEmpty()) {
                return List.of();
            }
            List<String> ids = headers.stream().map(Header::id).toList();
            Map<String, List<SaleLine>> linesBySale = findLines(connection, ids);
            Map<String, List<SalePayment>> paymentsBySale = findPayments(connection, ids);
            List<Sale> sales = new ArrayList<>(headers.size());
            for (Header header : headers) {
                sales.add(reconstitute(header,
                        linesBySale.getOrDefault(header.id(), List.of()),
                        paymentsBySale.getOrDefault(header.id(), List.of())));
            }
            return List.copyOf(sales);
        });
    }

    private static void insertSale(Connection connection, Sale sale, String idempotencyKey,
                                   String fingerprint) throws SQLException {
        String sql = """
                INSERT INTO sale (id, created_at, seller_id, customer_id, idempotency_key, request_fingerprint,
                        registered_by_user_id)
                VALUES (?, ?, ?, ?, ?, ?, ?)
                """;
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setString(1, sale.getId());
            statement.setObject(2, normalize(sale.getCreatedAt()));
            statement.setString(3, sale.getSeller().getId());
            Customer customer = sale.getCustomer();
            if (customer == null) {
                statement.setNull(4, java.sql.Types.VARCHAR);
            } else {
                statement.setString(4, customer.getId());
            }
            statement.setString(5, idempotencyKey);
            statement.setString(6, fingerprint);
            statement.setObject(7, sale.getRegisteredByUserId(), java.sql.Types.BIGINT);
            try {
                requireOneRow(statement.executeUpdate(), "No se insertó la cabecera de la venta.");
            } catch (SQLException failure) {
                if ("23505".equals(failure.getSQLState())) {
                    throw new IllegalArgumentException("Ya existe una venta con el ID: " + sale.getId(), failure);
                }
                throw failure;
            }
        }
    }

    private RequestRecord findRequestRecord(Connection connection, String key) throws SQLException {
        String sql = "SELECT id, request_fingerprint FROM sale WHERE idempotency_key = ?";
        String saleId;
        String fingerprint;
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setString(1, key);
            try (ResultSet resultSet = statement.executeQuery()) {
                if (!resultSet.next()) return null;
                saleId = resultSet.getString("id");
                fingerprint = resultSet.getString("request_fingerprint").trim();
            }
        }
        Sale sale = findById(saleId).orElseThrow(() ->
                new JdbcPersistenceException("La venta asociada a la clave no puede reconstruirse."));
        return new RequestRecord(sale, fingerprint);
    }

    private static void requireSaleKey(String key) {
        if (key == null || key.isBlank() || key.length() > 64) {
            throw new IllegalArgumentException("La clave idempotente de la venta debe tener entre 1 y 64 caracteres.");
        }
    }

    private static void requireFingerprint(String fingerprint) {
        if (fingerprint == null || !fingerprint.matches("[0-9a-f]{64}")) {
            throw new IllegalArgumentException("La huella de la solicitud de venta no es válida.");
        }
    }

    private static void insertLine(Connection connection, String saleId, SaleLine line) throws SQLException {
        String sql = """
                INSERT INTO sale_line
                    (sale_id, product_id, presentation_code, quantity,
                     units_per_basket_snapshot, unit_price, historical_product_name)
                VALUES (?, ?, ?, ?, ?, ?, ?)
                """;
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setString(1, saleId);
            statement.setString(2, line.getProductId());
            statement.setString(3, line.getPresentation().code());
            statement.setInt(4, line.getQuantity());
            statement.setInt(5, line.getUnitsPerBasketSnapshot());
            statement.setBigDecimal(6, requireMoney(line.getUnitPrice(), "precio histórico de línea"));
            statement.setString(7, line.getHistoricalProductName());
            requireOneRow(statement.executeUpdate(), "No se insertó una línea de venta.");
        }
    }

    private static void insertPayment(Connection connection, String saleId, SalePayment payment,
                                      String idempotencyKey)
            throws SQLException {
        String sql = "INSERT INTO sale_payment (sale_id, amount, occurred_at, idempotency_key, received_by_user_id) VALUES (?, ?, ?, ?, ?)";
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setString(1, saleId);
            statement.setBigDecimal(2, requireMoney(payment.getAmount(), "importe del pago"));
            statement.setObject(3, normalize(payment.getTimestamp()));
            statement.setString(4, idempotencyKey);
            statement.setObject(5, payment.getReceivedByUserId(), java.sql.Types.BIGINT);
            requireOneRow(statement.executeUpdate(), "No se insertó un pago de la venta.");
        }
    }

    private static SalePayment findPaymentByKey(Connection connection, String saleId, String key)
            throws SQLException {
        String sql = "SELECT p.amount, p.occurred_at, p.received_by_user_id, " + verifiedPaymentMethodSql()
                + " AS payment_method FROM sale_payment p WHERE p.sale_id = ? AND p.idempotency_key = ?";
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setString(1, saleId);
            statement.setString(2, key);
            try (ResultSet resultSet = statement.executeQuery()) {
                if (!resultSet.next()) return null;
                return new SalePayment(resultSet.getBigDecimal("amount"),
                        resultSet.getObject("occurred_at", LocalDateTime.class),
                                resultSet.getObject("received_by_user_id", Long.class), readPaymentMethod(resultSet));
            }
        }
    }

    private static BigDecimal[] findSaleTotals(Connection connection, String saleId) throws SQLException {
        String sql = """
                SELECT COALESCE((SELECT SUM(quantity * unit_price) FROM sale_line WHERE sale_id = ?), 0) AS total,
                       COALESCE((SELECT SUM(amount) FROM sale_payment WHERE sale_id = ?), 0) AS paid
                """;
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setString(1, saleId);
            statement.setString(2, saleId);
            try (ResultSet resultSet = statement.executeQuery()) {
                if (!resultSet.next()) throw new SQLException("No se pudieron calcular los totales de venta.");
                return new BigDecimal[]{resultSet.getBigDecimal("total"), resultSet.getBigDecimal("paid")};
            }
        }
    }

    private static List<Header> findHeaders(Connection connection, String customerId) throws SQLException {
        // El pago inicial se guarda con la fecha de la venta y sin clave de abono.
        String creditFilter = """
                WHERE s.customer_id = ?
                  AND NOT EXISTS (
                      SELECT 1 FROM sale_payment initial
                      WHERE initial.sale_id = s.id AND initial.idempotency_key IS NULL
                        AND initial.occurred_at = s.created_at
                        AND initial.amount = (
                            SELECT SUM(l.quantity * l.unit_price) FROM sale_line l WHERE l.sale_id = s.id
                        )
                  )
                """;
        String sql = SALE_SELECT + (customerId == null ? "" : creditFilter) + " ORDER BY s.created_at ASC, s.id ASC";
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            if (customerId != null) statement.setString(1, customerId);
            try (ResultSet resultSet = statement.executeQuery()) {
                List<Header> headers = new ArrayList<>();
                while (resultSet.next()) {
                    headers.add(mapHeader(resultSet));
                }
                return headers;
            }
        }
    }

    private static Optional<Header> findHeader(Connection connection, String id, boolean forUpdate)
            throws SQLException {
        String sql = SALE_SELECT + " WHERE s.id = ?" + (forUpdate ? " FOR UPDATE OF s" : "");
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setString(1, id);
            try (ResultSet resultSet = statement.executeQuery()) {
                return resultSet.next() ? Optional.of(mapHeader(resultSet)) : Optional.empty();
            }
        }
    }

    /** Lee solo la clave foránea para poder respetar el orden cliente antes que venta. */
    private static String findCustomerId(Connection connection, String saleId) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
                "SELECT customer_id FROM sale WHERE id = ?")) {
            statement.setString(1, saleId);
            try (ResultSet resultSet = statement.executeQuery()) {
                if (!resultSet.next()) {
                    throw new IllegalArgumentException("No existe una venta con el ID: " + saleId);
                }
                return resultSet.getString("customer_id");
            }
        }
    }

    /** Exige la transacción actual y bloquea el cliente antes de bloquear la venta. */
    private static void lockCustomerForPayment(Connection connection, String customerId) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
                "SELECT id FROM customer WHERE id = ? FOR UPDATE")) {
            statement.setString(1, customerId);
            try (ResultSet resultSet = statement.executeQuery()) {
                if (!resultSet.next()) {
                    throw new JdbcPersistenceException(
                            "La venta referencia un cliente que ya no existe: " + customerId);
                }
            }
        }
    }

    private static Header mapHeader(ResultSet resultSet) throws SQLException {
        try {
            String sellerId = resultSet.getString("seller_id");
            Seller seller = new Seller(sellerId, resultSet.getString("seller_name"),
                    resultSet.getString("seller_phone"), resultSet.getString("seller_address"),
                    resultSet.getBoolean("seller_active"));
            String customerId = resultSet.getString("customer_id");
            Customer customer = customerId == null ? null : Customer.reconstitute(customerId,
                    resultSet.getString("customer_name"), resultSet.getString("customer_phone"),
                    resultSet.getString("customer_address"), resultSet.getBigDecimal("customer_balance"));
            return new Header(resultSet.getString("sale_id"),
                    resultSet.getObject("created_at", LocalDateTime.class), seller, customer,
                    resultSet.getObject("registered_by_user_id", Long.class));
        } catch (IllegalArgumentException failure) {
            throw new JdbcPersistenceException("La cabecera o las entidades asociadas contienen datos inválidos.",
                    failure);
        }
    }

    private static Sale loadSale(Connection connection, Header header) throws SQLException {
        Map<String, List<SaleLine>> lines = findLines(connection, List.of(header.id()));
        Map<String, List<SalePayment>> payments = findPayments(connection, List.of(header.id()));
        return reconstitute(header, lines.getOrDefault(header.id(), List.of()),
                payments.getOrDefault(header.id(), List.of()));
    }

    private static Sale reconstitute(Header header, List<SaleLine> lines, List<SalePayment> payments) {
        try {
            return Sale.reconstitute(header.id(), header.createdAt(), header.seller(), header.customer(),
                    lines, payments, header.registeredByUserId());
        } catch (IllegalArgumentException failure) {
            throw new JdbcPersistenceException(
                    "La venta persistida " + header.id() + " no cumple las invariantes del modelo.", failure);
        }
    }

    private static Map<String, List<SaleLine>> findLines(Connection connection, List<String> saleIds)
            throws SQLException {
        Map<String, List<SaleLine>> grouped = new LinkedHashMap<>();
        if (saleIds.isEmpty()) {
            return grouped;
        }
        String sql = """
                SELECT l.sale_id, l.product_id, l.presentation_code, l.quantity,
                       l.units_per_basket_snapshot, l.unit_price, l.historical_product_name,
                       p.name AS product_name, p.volume_ml, p.units_per_basket,
                       p.container_type, p.container_group
                FROM sale_line l
                JOIN beer_product p ON p.id = l.product_id
                WHERE l.sale_id IN (%s)
                ORDER BY l.sale_id ASC, l.id ASC
                """.formatted(placeholders(saleIds.size()));
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            bindIds(statement, saleIds);
            try (ResultSet resultSet = statement.executeQuery()) {
                while (resultSet.next()) {
                    try {
                        String saleId = resultSet.getString("sale_id");
                        BeerProduct product = new BeerProduct(
                                resultSet.getString("product_id"), resultSet.getString("product_name"),
                                resultSet.getInt("volume_ml"), resultSet.getInt("units_per_basket"),
                                ContainerType.valueOf(resultSet.getString("container_type")),
                                resultSet.getString("container_group"));
                        SalePresentation presentation = presentationForCode(
                                resultSet.getString("presentation_code"));
                        SaleLine line = SaleLine.reconstitute(product, presentation,
                                resultSet.getInt("quantity"), resultSet.getBigDecimal("unit_price"),
                                resultSet.getInt("units_per_basket_snapshot"),
                                resultSet.getString("historical_product_name"));
                        grouped.computeIfAbsent(saleId, ignored -> new ArrayList<>()).add(line);
                    } catch (IllegalArgumentException | NullPointerException failure) {
                        throw new JdbcPersistenceException("Una línea de venta persistida contiene datos inválidos.",
                                failure);
                    }
                }
            }
        }
        return grouped;
    }

    private static Map<String, List<SalePayment>> findPayments(Connection connection, List<String> saleIds)
            throws SQLException {
        Map<String, List<SalePayment>> grouped = new LinkedHashMap<>();
        if (saleIds.isEmpty()) {
            return grouped;
        }
        String sql = """
                SELECT p.sale_id, p.amount, p.occurred_at, p.received_by_user_id, %s AS payment_method
                FROM sale_payment p
                WHERE p.sale_id IN (%s)
                ORDER BY p.sale_id ASC, p.occurred_at ASC, p.id ASC
                """.formatted(verifiedPaymentMethodSql(), placeholders(saleIds.size()));
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            bindIds(statement, saleIds);
            try (ResultSet resultSet = statement.executeQuery()) {
                while (resultSet.next()) {
                    try {
                        String saleId = resultSet.getString("sale_id");
                        SalePayment payment = new SalePayment(resultSet.getBigDecimal("amount"),
                                resultSet.getObject("occurred_at", LocalDateTime.class),
                                resultSet.getObject("received_by_user_id", Long.class), readPaymentMethod(resultSet));
                        grouped.computeIfAbsent(saleId, ignored -> new ArrayList<>()).add(payment);
                    } catch (IllegalArgumentException | NullPointerException failure) {
                        throw new JdbcPersistenceException("Un pago persistido contiene datos inválidos.", failure);
                    }
                }
            }
        }
        return grouped;
    }

    /** Solo abonos identificados: no infiere pagos iniciales ni concilia por fecha/importe solamente. */
    private static String verifiedPaymentMethodSql() {
        return """
                (SELECT c.payment_method FROM cash_movement c
                 WHERE p.idempotency_key IS NOT NULL AND btrim(p.idempotency_key) <> ''
                   AND c.source_type = 'SALE_INSTALLMENT' AND c.direction = 'INCOME'
                   AND c.category = 'SALE_INSTALLMENT'
                   AND c.source_reference = p.sale_id || ':' || p.idempotency_key
                   AND c.idempotency_key = 'SALE-INSTALLMENT:' || c.source_reference
                   AND c.amount = p.amount AND c.occurred_at = p.occurred_at
                   AND c.user_id IS NOT DISTINCT FROM p.received_by_user_id
                   AND (SELECT count(*) FROM sale_payment candidate
                        WHERE candidate.idempotency_key IS NOT NULL
                          AND candidate.sale_id || ':' || candidate.idempotency_key = c.source_reference) = 1)
                """;
    }

    private static PaymentMethod readPaymentMethod(ResultSet row) throws SQLException {
        String value = row.getString("payment_method");
        if (value == null) return null;
        try { return PaymentMethod.valueOf(value); }
        catch (IllegalArgumentException malformed) { return null; }
    }

    private static void validateSale(Sale sale) {
        if (sale == null) {
            throw new IllegalArgumentException("La venta no puede ser nula.");
        }
        requireId(sale.getId(), "El identificador de venta es obligatorio.");
        if (sale.getId().length() > 48 || sale.getSeller().getId().length() > 32
                || (sale.getCustomer() != null && sale.getCustomer().getId().length() > 64)) {
            throw new IllegalArgumentException("Un identificador de venta, vendedor o cliente supera el esquema SQL.");
        }
        for (SaleLine line : sale.getLines()) {
            if (line.getProduct().getId().length() > 64) {
                throw new IllegalArgumentException("El identificador del producto supera el límite SQL.");
            }
            requireMoney(line.getUnitPrice(), "precio histórico de línea");
            if (line.getUnitsPerBasketSnapshot() <= 0 || line.getUnitsPerBasketSnapshot() % 2 != 0) {
                throw new IllegalArgumentException("La capacidad histórica de canasta debe ser positiva y par.");
            }
        }
        sale.getPayments().forEach(payment -> requireMoney(payment.getAmount(), "importe del pago"));
    }

    private static BigDecimal requireMoney(BigDecimal amount, String label) {
        if (amount == null || amount.compareTo(BigDecimal.ZERO) <= 0) {
            throw new IllegalArgumentException("El " + label + " debe ser mayor que cero.");
        }
        try {
            BigDecimal normalized = amount.setScale(2, RoundingMode.UNNECESSARY);
            if (normalized.precision() > 19) {
                throw new IllegalArgumentException("El " + label + " supera NUMERIC(19,2).");
            }
            return normalized;
        } catch (ArithmeticException failure) {
            throw new IllegalArgumentException("El " + label + " no puede tener más de dos decimales.", failure);
        }
    }

    private static SalePresentation presentationForCode(String code) {
        return switch (code) {
            case "UNIT" -> SalePresentation.UNIT;
            case "HALF_BASKET" -> SalePresentation.HALF_BASKET;
            case "FULL_BASKET" -> SalePresentation.FULL_BASKET;
            default -> throw new IllegalArgumentException("Código de presentación persistido desconocido: " + code);
        };
    }

    private static void bindIds(PreparedStatement statement, List<String> ids) throws SQLException {
        for (int index = 0; index < ids.size(); index++) {
            statement.setString(index + 1, ids.get(index));
        }
    }

    private static String placeholders(int count) {
        return String.join(", ", java.util.Collections.nCopies(count, "?"));
    }

    private static LocalDateTime normalize(LocalDateTime value) {
        return value.withNano((value.getNano() / 1_000) * 1_000);
    }

    private static void requireId(String id, String message) {
        if (id == null || id.isBlank()) {
            throw new IllegalArgumentException(message);
        }
    }

    private static void requireOneRow(int updated, String message) throws SQLException {
        if (updated != 1) {
            throw new SQLException(message);
        }
    }

    private record Header(String id, LocalDateTime createdAt, Seller seller, Customer customer,
                          Long registeredByUserId) { }

}
