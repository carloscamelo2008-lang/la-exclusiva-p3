package com.laexclusiva.ui.controller;

import com.laexclusiva.ui.ThemeSupport;
import com.laexclusiva.model.PaymentMethod;
import com.laexclusiva.model.Permission;
import com.laexclusiva.model.PurchaseOrder;
import com.laexclusiva.model.Supplier;
import com.laexclusiva.model.SupplierObligation;
import com.laexclusiva.model.SupplierObligationPayment;
import com.laexclusiva.model.UserSession;
import com.laexclusiva.service.AuthorizationService;
import com.laexclusiva.service.PurchaseOrderService;
import com.laexclusiva.service.SupplierObligationService;
import com.laexclusiva.service.SupplierService;
import java.math.BigDecimal;
import java.text.NumberFormat;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.regex.Pattern;
import java.util.UUID;
import java.util.function.BiPredicate;
import java.util.function.Function;
import javafx.beans.property.ReadOnlyObjectWrapper;
import javafx.beans.property.ReadOnlyStringWrapper;
import javafx.fxml.FXML;
import javafx.scene.control.Alert;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonType;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Label;
import javafx.scene.control.TableColumn;
import javafx.scene.control.TableView;
import javafx.scene.control.TextField;
import javafx.scene.control.TitledPane;
import javafx.util.StringConverter;

/** Administra saldos confirmados de proveedores y sus pagos enlazados con Caja. */
public final class SupplierPayablesController {
    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("dd/MM/uuuu HH:mm");
    @FXML private TitledPane root;
    @FXML private ComboBox<Supplier> supplierCombo;
    @FXML private ComboBox<PurchaseOrder> purchaseOrderCombo;
    @FXML private TextField conceptField, originalAmountField, paymentAmountField;
    @FXML private ComboBox<PaymentMethod> paymentMethodCombo;
    @FXML private Button createButton, refreshButton, payButton;
    @FXML private Label messageLabel, selectedLabel, paymentMessageLabel;
    @FXML private TextField createKeyField, paymentKeyField;
    @FXML private TableView<SupplierObligation> obligationsTable;
    @FXML private TableView<SupplierObligationPayment> paymentsTable;
    private SupplierService suppliers;
    private PurchaseOrderService orders;
    private SupplierObligationService service;
    private AuthorizationService authorization;
    private UserSession session;
    private String createKey = UUID.randomUUID().toString();
    private String paymentKey = UUID.randomUUID().toString();
    private CreateIntent pendingCreate;
    private PaymentIntent pendingPayment;
    private BiPredicate<String, String> confirmation = this::showConfirmation;

    private record CreateIntent(long supplierId, Long purchaseOrderId, String concept,
                                BigDecimal amount, String key) { }
    private record PaymentIntent(long obligationId, BigDecimal amount, PaymentMethod method, String key) { }

    @FXML private void initialize() {
        column(obligationsTable, "Proveedor", 190, SupplierObligation::supplierName);
        column(obligationsTable, "Concepto", 220, SupplierObligation::concept);
        column(obligationsTable, "Pedido", 80, value -> value.purchaseOrderId() == null ? "—" : value.purchaseOrderId());
        amountColumn(obligationsTable, "Original", 110, SupplierObligation::originalAmount);
        amountColumn(obligationsTable, "Abonado", 110, SupplierObligation::paidAmount);
        amountColumn(obligationsTable, "Pendiente", 110, SupplierObligation::pendingAmount);
        column(obligationsTable, "Estado", 95, value -> value.status() == SupplierObligation.Status.PAID ? "Pagada" : "Pendiente");
        column(obligationsTable, "Registró", 130, SupplierObligation::createdByUsername);
        column(obligationsTable, "Fecha", 145, value -> DATE.format(value.createdAt()));
        column(paymentsTable, "Fecha", 145, value -> DATE.format(value.paidAt()));
        amountColumn(paymentsTable, "Abono", 105, SupplierObligationPayment::amount);
        column(paymentsTable, "Medio", 130, value -> methodName(value.paymentMethod()));
        column(paymentsTable, "Responsable", 140, SupplierObligationPayment::paidByUsername);
        column(paymentsTable, "Caja", 85, SupplierObligationPayment::cashMovementId);
        supplierCombo.setConverter(converter(Supplier::name));
        purchaseOrderCombo.setConverter(converter(value -> "Pedido " + value.id() + " · " + value.status()));
        purchaseOrderCombo.getItems().clear();
        paymentMethodCombo.getItems().setAll(PaymentMethod.values());
        paymentMethodCombo.setConverter(converter(SupplierPayablesController::methodName));
        paymentMethodCombo.setValue(PaymentMethod.EFECTIVO);
        supplierCombo.valueProperty().addListener((observable, before, supplier) -> refreshOrders(supplier));
        obligationsTable.getSelectionModel().selectedItemProperty().addListener((observable, before, selected) -> select(selected));
        createKeyField.setText(createKey);
        paymentKeyField.setText(paymentKey);
    }

    /** Configura la sección con la sesión y autoridad de la pantalla de compras. */
    public void configure(SupplierService suppliers, PurchaseOrderService orders, SupplierObligationService service,
            UserSession session, AuthorizationService authorization) {
        this.authorization = Objects.requireNonNull(authorization);
        authorization.requireSessionAuthority();
        authorization.currentPrincipal(Objects.requireNonNull(session));
        this.suppliers = Objects.requireNonNull(suppliers);
        this.orders = Objects.requireNonNull(orders);
        this.service = service;
        this.session = session;
        boolean canView = service != null && authorization.hasPermission(session, Permission.VIEW_SUPPLIER_PAYABLES);
        boolean canManage = canView && authorization.hasPermission(session, Permission.MANAGE_SUPPLIER_PAYABLES);
        root.setVisible(canView);
        root.setManaged(canView);
        if (!canView) return;
        createButton.setDisable(!canManage);
        payButton.setDisable(!canManage);
        supplierCombo.setDisable(!canManage);
        purchaseOrderCombo.setDisable(!canManage);
        conceptField.setDisable(!canManage);
        originalAmountField.setDisable(!canManage);
        createKeyField.setDisable(!canManage);
        paymentAmountField.setDisable(!canManage);
        paymentMethodCombo.setDisable(!canManage);
        paymentKeyField.setDisable(!canManage);
        refreshButton.setDisable(!canView);
        if (canManage) supplierCombo.getItems().setAll(suppliers.findAll(session));
        refresh();
    }

    void setConfirmation(BiPredicate<String, String> confirmation) {
        this.confirmation = Objects.requireNonNull(confirmation);
    }

    @FXML private void handleRefresh() {
        requirePermission(Permission.VIEW_SUPPLIER_PAYABLES);
        refresh();
        messageLabel.setText("Obligaciones actualizadas.");
    }

    @FXML private void handleCreate() {
        CreateIntent intent;
        try {
            requirePermission(Permission.MANAGE_SUPPLIER_PAYABLES);
            if (pendingCreate == null) {
                Supplier supplier = require(supplierCombo.getValue(), "Seleccione un proveedor.");
                PurchaseOrder order = purchaseOrderCombo.getValue();
                String concept = requireText(conceptField.getText(), "Escriba un concepto.");
                BigDecimal amount = parseMoney(originalAmountField.getText(), "Escriba el valor original.");
                createKey = requireText(createKeyField.getText(), "Escriba la referencia de obligación.");
                intent = new CreateIntent(supplier.id(), order == null ? null : order.id(), concept, amount, createKey);
                if (!confirmation.test("Registrar obligación de proveedor",
                        supplier.name() + " · " + concept + " · " + money(amount)
                                + (order == null ? "" : " · pedido " + order.id()))) return;
                pendingCreate = intent;
            } else {
                intent = pendingCreate;
            }
        } catch (RuntimeException invalid) {
            messageLabel.setText("Obligación no enviada: " + UiErrorMessages.safeMessage(invalid));
            return;
        }
        try {
            service.create(session, intent.supplierId(), intent.purchaseOrderId(), intent.concept(),
                    intent.amount(), intent.key());
        } catch (IllegalArgumentException | SecurityException rejected) {
            pendingCreate = null;
            messageLabel.setText("Obligación rechazada: " + UiErrorMessages.safeMessage(rejected));
            return;
        } catch (RuntimeException uncertain) {
            messageLabel.setText("No se confirmó el registro. La referencia se conserva: "
                    + UiErrorMessages.safeMessage(uncertain) + " Consulte y reintente con los mismos datos.");
            return;
        }
        pendingCreate = null;
        createKey = UUID.randomUUID().toString();
        createKeyField.setText(createKey);
        conceptField.clear();
        originalAmountField.clear();
        messageLabel.setText("Obligación registrada. No se generó un egreso hasta registrar un pago.");
        refreshAfterWrite();
    }

    @FXML private void handlePay() {
        PaymentIntent intent;
        try {
            requirePermission(Permission.MANAGE_SUPPLIER_PAYABLES);
            if (pendingPayment == null) {
                SupplierObligation selected = require(obligationsTable.getSelectionModel().getSelectedItem(),
                        "Seleccione una obligación.");
                BigDecimal amount = parseMoney(paymentAmountField.getText(), "Escriba el importe del abono.");
                PaymentMethod method = require(paymentMethodCombo.getValue(), "Seleccione el medio de pago.");
                paymentKey = requireText(paymentKeyField.getText(), "Escriba la referencia del pago.");
                intent = new PaymentIntent(selected.id(), amount, method, paymentKey);
                if (!confirmation.test("Confirmar pago a proveedor", selected.supplierName() + " · obligación "
                        + selected.id() + " · " + money(amount) + " · " + methodName(method)
                        + "\nSe registrará un egreso en Caja.")) return;
                pendingPayment = intent;
            } else {
                intent = pendingPayment;
            }
        } catch (RuntimeException invalid) {
            paymentMessageLabel.setText("Pago no enviado: " + UiErrorMessages.safeMessage(invalid));
            return;
        }
        try {
            service.pay(session, intent.obligationId(), intent.amount(), intent.method(), intent.key());
        } catch (IllegalArgumentException | SecurityException rejected) {
            pendingPayment = null;
            paymentMessageLabel.setText("Pago rechazado: " + UiErrorMessages.safeMessage(rejected));
            return;
        } catch (RuntimeException uncertain) {
            paymentMessageLabel.setText("No se confirmó el pago. Se conserva la misma referencia: "
                    + UiErrorMessages.safeMessage(uncertain) + " Consulte el historial antes de reintentar.");
            return;
        }
        pendingPayment = null;
        paymentKey = UUID.randomUUID().toString();
        paymentKeyField.setText(paymentKey);
        paymentAmountField.clear();
        paymentMessageLabel.setText("Abono registrado en la obligación y como egreso de Caja.");
        refreshAfterWrite();
    }

    private void refreshOrders(Supplier supplier) {
        if (supplier == null || orders == null || session == null) {
            purchaseOrderCombo.getItems().clear();
            purchaseOrderCombo.setValue(null);
            return;
        }
        PurchaseOrder selected = purchaseOrderCombo.getValue();
        purchaseOrderCombo.getItems().setAll(orders.findAll(session).stream()
                .filter(order -> order.supplierId() == supplier.id()).toList());
        if (selected != null && purchaseOrderCombo.getItems().stream().noneMatch(order -> order.id().equals(selected.id()))) {
            purchaseOrderCombo.setValue(null);
        }
    }

    private void refresh() {
        try {
            obligationsTable.getItems().setAll(service.findAll(session));
            SupplierObligation selected = obligationsTable.getSelectionModel().getSelectedItem();
            if (selected != null) showPayments(selected);
            else clearPayments();
        } catch (RuntimeException failure) {
            obligationsTable.getItems().clear();
            clearPayments();
            messageLabel.setText("No se pudieron consultar las obligaciones: " + UiErrorMessages.safeMessage(failure));
        }
    }

    private void refreshAfterWrite() {
        try {
            refresh();
        } catch (RuntimeException failure) {
            messageLabel.setText("El cambio se confirmó, pero la consulta posterior falló. Use Actualizar: "
                    + UiErrorMessages.safeMessage(failure));
        }
    }

    private void select(SupplierObligation obligation) {
        if (obligation == null) {
            selectedLabel.setText("Seleccione una obligación para consultar sus abonos.");
            clearPayments();
            return;
        }
        selectedLabel.setText("Proveedor: " + obligation.supplierName() + " · original " + money(obligation.originalAmount())
                + " · abonado " + money(obligation.paidAmount()) + " · pendiente " + money(obligation.pendingAmount())
                + " · registró " + obligation.createdByUsername());
        if (service != null && authorization.hasPermission(session, Permission.VIEW_SUPPLIER_PAYABLES)) showPayments(obligation);
    }

    private void showPayments(SupplierObligation obligation) {
        paymentsTable.getItems().setAll(service.findPayments(session, obligation.id()));
    }

    private void clearPayments() { paymentsTable.getItems().clear(); }

    private void requirePermission(Permission permission) {
        authorization.execute(session, permission, () -> { });
    }

    private boolean showConfirmation(String title, String message) {
        Alert alert = new Alert(Alert.AlertType.CONFIRMATION, message, ButtonType.CANCEL, ButtonType.OK);
        ThemeSupport.apply(alert);
        alert.setTitle(title);
        alert.setHeaderText(title);
        return alert.showAndWait().orElse(ButtonType.CANCEL) == ButtonType.OK;
    }

    private static <T, V> void column(TableView<T> table, String name, double width, Function<T, V> value) {
        TableColumn<T, String> column = new TableColumn<>(name);
        column.setPrefWidth(width);
        column.setCellValueFactory(cell -> new ReadOnlyStringWrapper(
                java.util.Objects.toString(value.apply(cell.getValue()), "—")));
        table.getColumns().add(column);
    }

    private static <T> void amountColumn(TableView<T> table, String name, double width,
                                         Function<T, BigDecimal> value) {
        TableColumn<T, BigDecimal> column = new TableColumn<>(name);
        column.setPrefWidth(width);
        column.setCellValueFactory(cell -> new ReadOnlyObjectWrapper<>(value.apply(cell.getValue())));
        table.getColumns().add(column);
    }

    private static <T> StringConverter<T> converter(Function<T, String> label) {
        return new StringConverter<>() {
            @Override public String toString(T value) { return value == null ? "" : label.apply(value); }
            @Override public T fromString(String text) { return null; }
        };
    }

    private static <T> T require(T value, String message) {
        if (value == null) throw new IllegalArgumentException(message);
        return value;
    }

    private static String requireText(String value, String message) {
        if (value == null || value.isBlank()) throw new IllegalArgumentException(message);
        return value.trim();
    }

    private static String money(BigDecimal amount) {
        NumberFormat format = NumberFormat.getNumberInstance(Locale.forLanguageTag("es-CO"));
        format.setMinimumFractionDigits(2);
        format.setMaximumFractionDigits(2);
        return "$ " + format.format(amount);
    }

    private static final Pattern GROUPED_CO = Pattern.compile("\\d{1,3}(?:\\.\\d{3})+(?:,\\d{1,2})?");
    private static final Pattern GROUPED_US = Pattern.compile("\\d{1,3}(?:,\\d{3})+(?:\\.\\d{1,2})?");
    private static final Pattern PLAIN_AMOUNT = Pattern.compile("\\d+(?:[.,]\\d{1,2})?");

    /** Acepta decimal colombiano con coma o decimal con punto y separadores de miles reconocibles. */
    static BigDecimal parseMoney(String input, String message) {
        String value = requireText(input, message);
        String normalized;
        if (GROUPED_CO.matcher(value).matches()) {
            normalized = value.replace(".", "").replace(',', '.');
        } else if (GROUPED_US.matcher(value).matches()) {
            normalized = value.replace(",", "");
        } else if (PLAIN_AMOUNT.matcher(value).matches()) {
            normalized = value.replace(',', '.');
        } else {
            throw new IllegalArgumentException("Escriba un importe con máximo dos decimales.");
        }
        return new BigDecimal(normalized);
    }

    private static String methodName(PaymentMethod method) {
        if (method == null) return "";
        return switch (method) {
            case EFECTIVO -> "Efectivo";
            case TRANSFERENCIA -> "Transferencia";
            case TARJETA -> "Tarjeta";
            case OTRO -> "Otro";
        };
    }
}
