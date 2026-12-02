package com.laexclusiva.ui.controller;

import com.laexclusiva.model.Customer;
import com.laexclusiva.model.CustomerDebtBreakdown;
import com.laexclusiva.model.GeneralDebtMovement;
import com.laexclusiva.model.GeneralDebtMovementType;
import com.laexclusiva.model.Permission;
import com.laexclusiva.model.Sale;
import com.laexclusiva.model.UserSession;
import com.laexclusiva.service.AuthorizationService;
import com.laexclusiva.service.CustomerService;
import com.laexclusiva.service.SalesWorkflow;
import com.laexclusiva.service.CustomerGeneralDebtWorkflow;
import javafx.beans.property.ReadOnlyObjectWrapper;
import javafx.beans.property.ReadOnlyStringWrapper;
import javafx.fxml.FXML;
import javafx.scene.control.TableCell;
import javafx.scene.control.TableColumn;
import javafx.scene.control.TableView;
import javafx.scene.control.ComboBox;
import com.laexclusiva.model.PaymentMethod;
import javafx.scene.control.TextField;
import javafx.scene.control.Label;
import javafx.scene.control.Button;
import javafx.scene.control.DatePicker;
import javafx.scene.layout.HBox;
import javafx.util.StringConverter;
import java.util.UUID;

import java.math.BigDecimal;
import java.text.NumberFormat;
import java.util.List;
import java.util.Locale;

public class PortfolioController {

    @FXML private TableView<Customer> portfolioTable;
    @FXML private TableColumn<Customer, String> idColumn;
    @FXML private TableColumn<Customer, String> nameColumn;
    @FXML private TableColumn<Customer, BigDecimal> balanceColumn;
    @FXML private ComboBox<Customer> customerCombo;
    @FXML private TableView<Sale> salesTable;
    @FXML private TableColumn<Sale, String> saleIdColumn;
    @FXML private TableColumn<Sale, String> saleDateColumn;
    @FXML private Label selectedCustomerLabel;
    @FXML private Label aggregateDebtLabel;
    @FXML private Label saleDetailLabel;
    @FXML private Label paymentConfirmationLabel;
    @FXML private Label paymentOperationStateLabel;
    @FXML private Label generalPaymentConfirmationLabel;
    @FXML private Label paymentStatusLabel;
    @FXML private Label generalStatusLabel;
    @FXML private Button registerPaymentButton;
    @FXML private TableView<com.laexclusiva.model.SalePayment> salePaymentsTable;
    @FXML private TableColumn<com.laexclusiva.model.SalePayment, String> paymentDateColumn;
    @FXML private TableColumn<com.laexclusiva.model.SalePayment, BigDecimal> historyPaymentAmountColumn;
    @FXML private TableColumn<com.laexclusiva.model.SalePayment, String> paymentReceiverColumn;
    @FXML private TableColumn<com.laexclusiva.model.SalePayment, String> historyPaymentMethodColumn;
    @FXML private TableColumn<Sale, BigDecimal> saleTotalColumn;
    @FXML private TableColumn<Sale, BigDecimal> salePaidColumn;
    @FXML private TableColumn<Sale, BigDecimal> saleBalanceColumn;
    @FXML private TextField paymentAmountField;
    @FXML private ComboBox<PaymentMethod> paymentMethodCombo;
    private PaymentMethod pendingPaymentMethod;
    @FXML private Label salesDebtLabel;
    @FXML private Label generalDebtLabel;
    @FXML private Label historicalDebtLabel;
    @FXML private Label messageLabel;
    @FXML private Label modeLabel;
    @FXML private HBox paymentPane;
    @FXML private HBox generalDebtPane;
    @FXML private Button registerGeneralDebtButton;
    @FXML private Button payGeneralDebtButton;
    @FXML private TextField generalDebtAmountField;
    @FXML private ComboBox<PaymentMethod> generalDebtPaymentMethodCombo;
    @FXML private TextField generalDebtCategoryField;
    @FXML private TextField generalDebtDescriptionField;
    @FXML private Label generalDebtOperationKeyLabel;
    @FXML private DatePicker movementFromDatePicker;
    @FXML private DatePicker movementThroughDatePicker;
    @FXML private TextField movementCategoryFilterField;
    @FXML private TableView<GeneralDebtMovement> generalDebtMovementsTable;
    @FXML private TableColumn<GeneralDebtMovement, String> generalDebtDateColumn;
    @FXML private TableColumn<GeneralDebtMovement, String> generalDebtTypeColumn;
    @FXML private TableColumn<GeneralDebtMovement, String> generalDebtCategoryColumn;
    @FXML private TableColumn<GeneralDebtMovement, BigDecimal> generalDebtAmountColumn;
    @FXML private TableColumn<GeneralDebtMovement, String> generalDebtDescriptionColumn;

    private CustomerService customerService;
    private SalesWorkflow salesWorkflow;
    private CustomerGeneralDebtWorkflow generalDebtWorkflow;
    @FXML private IndividualObligationsController individualObligationsController;

    /** Inyecta el servicio existente de pagos dirigidos y su contexto de la sesión del menú. */
    public void setIndividualObligations(com.laexclusiva.service.CustomerGeneralObligationService service,
                                         IndividualObligationsController.Recovery recovery, UserSession actor,
                                         AuthorizationService authorization) {
        individualObligationsController.configure(service, authorization, actor, recovery, this::handleRefreshPortfolio);
    }

    private java.util.function.BiFunction<UserSession, String, com.laexclusiva.model.CustomerGeneralObligations> generalObligationsQuery;
    private BigDecimal displayedHistoricalBalance;

    /** Consulta autorizada del contrato existente; no reconstruye obligaciones desde movimientos. */
    void setGeneralObligationsQuery(java.util.function.BiFunction<UserSession, String,
            com.laexclusiva.model.CustomerGeneralObligations> query) {
        this.generalObligationsQuery = query;
    }

    private BigDecimal historicalBalance(String customerId) {
        if (generalObligationsQuery == null) throw new IllegalStateException("El saldo histórico no está conectado.");
        BigDecimal balance = authorizationService.execute(session, Permission.VIEW_PORTFOLIO,
                () -> generalObligationsQuery.apply(session, customerId).historical().pendingAmount());
        if (balance == null || balance.signum() < 0) throw new IllegalStateException("Saldo histórico no disponible.");
        return balance;
    }
    private boolean canRegisterPayment;
    private UserSession session;
    private AuthorizationService authorizationService;

    /** Inyecta la autoridad actual compartida con la aplicación. */
    public void setAuthorizationService(AuthorizationService authorizationService) {
        if (authorizationService == null) throw new IllegalArgumentException("La autorización es obligatoria.");
        authorizationService.requireSessionAuthority();
        this.authorizationService = authorizationService;
    }
    private String pendingSaleId;
    private PortfolioPaymentRecovery paymentRecovery;
    private String pendingCustomerId;
    void setPaymentRecovery(PortfolioPaymentRecovery recovery) { paymentRecovery = recovery; }

    private void restorePaymentRecovery() {
        var intent = paymentRecovery.find(session, authorizationService);
        if (intent == null) {
            if (pendingKey != null) lastQuerySucceeded = false;
            pendingSaleId = null; pendingCustomerId = null; pendingCustomerDescription = null;
            pendingAmount = null; pendingPaymentMethod = null; pendingKey = null;
        } else {
            pendingSaleId = intent.saleId(); pendingCustomerId = intent.customerId(); pendingCustomerDescription = intent.customerDescription();
            pendingAmount = intent.amount(); pendingPaymentMethod = intent.method(); pendingKey = intent.key();
        }
    }
    private String pendingCustomerDescription;
    private BigDecimal displayedGeneralBalance;
    private BigDecimal pendingAmount;
    private String pendingKey;
    private boolean updatingView;
    private boolean lastQuerySucceeded = true;
    private String pendingGeneralKey;
    private String pendingGeneralFingerprint;

    @FXML
    private void initialize() {
        messageLabel.visibleProperty().bind(messageLabel.textProperty().isNotEmpty());
        messageLabel.managedProperty().bind(messageLabel.visibleProperty());
        for (Label status : new Label[]{paymentStatusLabel, generalStatusLabel}) {
            status.textProperty().bind(javafx.beans.binding.Bindings.concat("Último resultado: ", messageLabel.textProperty()));
            status.visibleProperty().bind(messageLabel.textProperty().isNotEmpty());
            status.managedProperty().bind(status.visibleProperty());
        }
        paymentMethodCombo.getItems().setAll(PaymentMethod.values());
        paymentMethodCombo.setValue(PaymentMethod.EFECTIVO);
        generalDebtPaymentMethodCombo.getItems().setAll(PaymentMethod.values());
        idColumn.setCellValueFactory(cell -> new ReadOnlyStringWrapper(cell.getValue().getId()));
        nameColumn.setCellValueFactory(cell -> new ReadOnlyStringWrapper(cell.getValue().getName()));
        balanceColumn.setCellValueFactory(cell -> new ReadOnlyObjectWrapper<>(cell.getValue().getBalance()));
        balanceColumn.setCellFactory(column -> new TableCell<>() {
            private final NumberFormat format = NumberFormat.getNumberInstance(Locale.forLanguageTag("es-CO"));

            @Override
            protected void updateItem(BigDecimal balance, boolean empty) {
                super.updateItem(balance, empty);
                if (empty || balance == null) {
                    setText(null);
                    return;
                }
                format.setMaximumFractionDigits(Math.max(2, balance.scale()));
                format.setMinimumFractionDigits(2);
                setText("$ " + format.format(balance));
            }
        });
        customerCombo.setConverter(new StringConverter<>() {
            @Override public String toString(Customer customer) { return customer == null ? "" : customer.getName(); }
            @Override public Customer fromString(String value) { return null; }
        });
        saleIdColumn.setCellValueFactory(cell -> new ReadOnlyStringWrapper(cell.getValue().getId()));
        saleTotalColumn.setCellValueFactory(cell -> new ReadOnlyObjectWrapper<>(cell.getValue().calculateTotal()));
        salePaidColumn.setCellValueFactory(cell -> new ReadOnlyObjectWrapper<>(cell.getValue().calculateTotalPaid()));
        saleBalanceColumn.setCellValueFactory(cell -> new ReadOnlyObjectWrapper<>(cell.getValue().calculateBalance()));
        saleDateColumn.setCellValueFactory(cell -> new ReadOnlyStringWrapper(date(cell.getValue().getCreatedAt())));
        paymentDateColumn.setCellValueFactory(cell -> new ReadOnlyStringWrapper(date(cell.getValue().getTimestamp())));
        historyPaymentAmountColumn.setCellValueFactory(cell -> new ReadOnlyObjectWrapper<>(cell.getValue().getAmount()));
        paymentReceiverColumn.setCellValueFactory(cell -> new ReadOnlyStringWrapper(
                cell.getValue().getReceivedByUserId() == null ? "No disponible" : cell.getValue().getReceivedByUserId().toString()));
        historyPaymentMethodColumn.setCellValueFactory(cell -> new ReadOnlyStringWrapper(methodName(cell.getValue().getPaymentMethod())));
        moneyColumn(historyPaymentAmountColumn);
        moneyColumn(saleTotalColumn);
        moneyColumn(salePaidColumn);
        moneyColumn(saleBalanceColumn);
        moneyColumn(generalDebtAmountColumn);
        paymentMethodCombo.setConverter(paymentMethodConverter());
        generalDebtPaymentMethodCombo.setConverter(paymentMethodConverter());
        portfolioTable.getSelectionModel().selectedItemProperty().addListener((observable, before, selected) -> {
            if (!updatingView && selected != null) {
                customerCombo.getItems().stream().filter(c -> c.getId().equals(selected.getId())).findFirst()
                        .ifPresent(customerCombo::setValue);
            }
        });
        paymentAmountField.textProperty().addListener((o, before, after) -> refreshPaymentPresentation());
        paymentMethodCombo.valueProperty().addListener((o, before, after) -> refreshPaymentPresentation());
        generalDebtAmountField.textProperty().addListener((o, before, after) -> refreshPaymentPresentation());
        generalDebtPaymentMethodCombo.valueProperty().addListener((o, before, after) -> refreshPaymentPresentation());
        generalDebtDateColumn.setCellValueFactory(cell -> new ReadOnlyStringWrapper(date(cell.getValue().occurredAt())));
        generalDebtTypeColumn.setCellValueFactory(cell -> new ReadOnlyStringWrapper(
                cell.getValue().type() == GeneralDebtMovementType.PAYMENT ? "Abono general" : "Deuda general"));
        generalDebtCategoryColumn.setCellValueFactory(cell -> new ReadOnlyStringWrapper(cell.getValue().category()));
        generalDebtAmountColumn.setCellValueFactory(cell -> new ReadOnlyObjectWrapper<>(cell.getValue().amount()));
        generalDebtDescriptionColumn.setCellValueFactory(cell -> new ReadOnlyStringWrapper(cell.getValue().description()));
        customerCombo.getSelectionModel().selectedItemProperty().addListener((observable, oldValue, newValue) ->
                refreshSelectedCustomer());
        if (movementFromDatePicker != null) movementFromDatePicker.setValue(java.time.LocalDate.now().minusDays(30));
        if (movementThroughDatePicker != null) movementThroughDatePicker.setValue(java.time.LocalDate.now());
        salesTable.getSelectionModel().selectedItemProperty().addListener((observable, oldValue, newValue) -> {
            if (newValue != null && pendingKey == null) {
                paymentAmountField.setText(newValue.calculateBalance().toPlainString());
            }
            showSaleDetails(newValue);
            refreshPaymentPresentation();
        });
        refreshPaymentPresentation();
    }

    /** Configura servicios y sesión; la visibilidad y cada operación se autorizan desde esa sesión.
     *
     * @param customerService consulta de clientes y saldos agregados
     * @param salesWorkflow consulta de deuda por venta y registro idempotente de abonos
     * @param session sesión cuya vigencia y permisos se revisan al ejecutar acciones
     * @throws IllegalArgumentException si faltan los clientes o la sesión
     */
    public void configure(CustomerService customerService, SalesWorkflow salesWorkflow, UserSession session) {
        configure(customerService, salesWorkflow, null, session);
    }

    /** Variante que habilita los movimientos auditables de deuda general al activar persistencia JDBC. */
    public void configure(CustomerService customerService, SalesWorkflow salesWorkflow,
                          CustomerGeneralDebtWorkflow generalDebtWorkflow, UserSession session) {
        requireSessionAuthority();
        if (customerService == null) throw new IllegalArgumentException("El servicio de clientes es obligatorio.");
        if (session == null) throw new IllegalArgumentException("La sesión es obligatoria.");
        this.customerService = customerService;
        this.salesWorkflow = salesWorkflow;
        this.generalDebtWorkflow = generalDebtWorkflow;
        this.session = session;
        if (paymentRecovery == null) paymentRecovery = new PortfolioPaymentRecovery(session, authorizationService);
        restorePaymentRecovery();
        if (pendingKey != null) {
            paymentAmountField.setText(pendingAmount.toPlainString()); paymentMethodCombo.setValue(pendingPaymentMethod);
        }
        requirePermission(Permission.VIEW_PORTFOLIO, "No tiene permiso para consultar la cartera.");
        requirePermission(Permission.VIEW_CUSTOMER, "No tiene permiso para consultar clientes.");
        this.canRegisterPayment = authorizationService.hasPermission(session, Permission.REGISTER_PAYMENT);
        boolean canRegisterGeneralDebt = authorizationService.hasPermission(session, Permission.REGISTER_GENERAL_DEBT);
        paymentPane.setVisible(canRegisterPayment && salesWorkflow != null);
        paymentPane.setManaged(canRegisterPayment && salesWorkflow != null);
        generalDebtPane.setVisible(generalDebtWorkflow != null && (canRegisterPayment || canRegisterGeneralDebt));
        generalDebtPane.setManaged(generalDebtWorkflow != null && (canRegisterPayment || canRegisterGeneralDebt));
        registerGeneralDebtButton.setVisible(canRegisterGeneralDebt);
        registerGeneralDebtButton.setManaged(canRegisterGeneralDebt);
        payGeneralDebtButton.setVisible(canRegisterPayment);
        payGeneralDebtButton.setManaged(canRegisterPayment);
        generalDebtPaymentMethodCombo.setVisible(canRegisterPayment);
        generalDebtPaymentMethodCombo.setManaged(canRegisterPayment);
        if (generalDebtOperationKeyLabel != null) {
            generalDebtOperationKeyLabel.setText(generalDebtWorkflow == null
                    ? "Deuda general no conectada." : "La clave se conserva durante reintentos inciertos.");
        }
        refreshPaymentPresentation();
        modeLabel.setText(salesWorkflow == null || !salesWorkflow.supportsDurableIdempotency()
                ? "Modo en memoria: las claves de reintento duran mientras la aplicación está abierta."
                : "Abonos de ventas y deuda general con claves idempotentes persistidas en PostgreSQL.");
    }

    /** Lista clientes con deuda total positiva y prepara el selector de cartera por venta. */
    public void showPortfolio(List<Customer> customers) {
        requirePermission(Permission.VIEW_PORTFOLIO, "No tiene permiso para consultar la cartera.");
        requirePermission(Permission.VIEW_CUSTOMER, "No tiene permiso para consultar clientes.");
        if (customers == null) throw new IllegalArgumentException("La lista de clientes es obligatoria.");
        String previousCustomerId = customerCombo.getValue() == null ? pendingCustomerId : customerCombo.getValue().getId();
        List<Customer> debtors = customers.stream()
                .filter(customer -> customer.getBalance().compareTo(BigDecimal.ZERO) > 0).toList();
        updatingView = true;
        showDebtors(debtors);
        customerCombo.getItems().setAll(customers);
        Customer selected = customers.stream().filter(customer -> customer.getId().equals(previousCustomerId))
                .findFirst().orElse(customers.isEmpty() ? null : customers.get(0));
        customerCombo.setValue(selected);
        updatingView = false;
        if (selected == null) {
            if (individualObligationsController != null) individualObligationsController.clear();
            salesTable.getItems().clear();
            if (generalDebtMovementsTable != null) generalDebtMovementsTable.getItems().clear();
            salesDebtLabel.setText("Deuda de ventas: —");
            generalDebtLabel.setText("Deuda general: —");
            aggregateDebtLabel.setText("Total pendiente: —");
            displayedGeneralBalance = null;
            displayedHistoricalBalance = null;
            historicalDebtLabel.setText("Saldo histórico abonable: —");
            selectedCustomerLabel.setText("Seleccione un cliente.");
            showSaleDetails(null);
            refreshPaymentPresentation();
            lastQuerySucceeded = true;
        } else {
            lastQuerySucceeded = refreshSelectedCustomer();
        }
    }

    public void showDebtors(List<Customer> debtors) {
        requirePermission(Permission.VIEW_PORTFOLIO, "No tiene permiso para consultar la cartera.");
        portfolioTable.getItems().setAll(debtors);
    }

    @FXML
    private void handleRegisterPayment() {
        Sale selected;
        Sale confirmedSale;
        BigDecimal amount;
        PaymentMethod method;
        String key;
        String destinationId;
        try {
            requirePermission(Permission.REGISTER_PAYMENT, "No tiene permiso para registrar abonos.");
            restorePaymentRecovery();
            selected = salesTable.getSelectionModel().getSelectedItem();
            if (pendingKey == null && (selected == null || !lastQuerySucceeded))
                throw new IllegalArgumentException("Seleccione una venta pendiente de una consulta vigente.");
            amount = new BigDecimal(paymentAmountField.getText().trim());
            method = paymentMethodCombo.getValue();
            if (amount.compareTo(BigDecimal.ZERO) <= 0) {
                throw new IllegalArgumentException("El abono debe ser mayor que cero.");
            }
            if (pendingKey != null && (pendingAmount == null
                    || pendingAmount.compareTo(amount) != 0 || pendingPaymentMethod != method)) {
                throw new IllegalStateException("Hay un abono de resultado incierto. Reintente exactamente la misma "
                        + "venta, importe y medio antes de iniciar otro abono.");
            }
            if (pendingKey == null) {
                pendingSaleId = selected.getId();
                pendingCustomerId = selected.getCustomer().getId();
                pendingCustomerDescription = selected.getCustomer().getName() + " · " + selected.getCustomer().getId();
                pendingAmount = amount;
                pendingPaymentMethod = method;
                pendingKey = UUID.randomUUID().toString();
                paymentRecovery.begin(session, authorizationService, new PortfolioPaymentRecovery.Intent(
                        pendingSaleId, pendingCustomerId, pendingCustomerDescription, pendingAmount, pendingPaymentMethod, pendingKey));
            }
        } catch (RuntimeException failure) {
            if (failure instanceof SecurityException && paymentRecovery != null) paymentRecovery.clear();
            messageLabel.setText("No se registró el abono: " + safeMessage(failure));
            refreshPaymentPresentation();
            return;
        }

        key = pendingKey;
        // La recuperación usa exclusivamente el destino capturado, nunca una fila obsoleta o distinta.
        destinationId = pendingSaleId;
        refreshPaymentPresentation();
        try {
            confirmedSale = authorizationService.execute(session, Permission.REGISTER_PAYMENT,
                    () -> salesWorkflow.registerPayment(destinationId, amount, key, method));
        } catch (IllegalArgumentException rejected) {
            paymentRecovery.complete(key);
            // Errores de dominio son rechazos definitivos antes de persistir el abono.
            pendingSaleId = null;
            pendingAmount = null;
            pendingPaymentMethod = null;
            pendingKey = null;
            messageLabel.setText("Abono rechazado: " + safeMessage(rejected));
            refreshPaymentPresentation();
            return;
        } catch (RuntimeException uncertain) {
            // Conservar la misma clave: la escritura podría haberse confirmado antes del fallo.
            messageLabel.setText("No se pudo confirmar el resultado del abono: " + safeMessage(uncertain)
                    + " Reintente la misma venta con el mismo importe y medio de pago.");
            refreshPaymentPresentation();
            return;
        }

        paymentRecovery.complete(key);
        pendingSaleId = null;
        pendingAmount = null;
        pendingPaymentMethod = null;
        pendingKey = null;
        refreshPaymentPresentation();
        String confirmedMessage = "Abono registrado correctamente.";
        messageLabel.setText(confirmedMessage);
        try {
            showPortfolio(authorizationService.execute(session, Permission.VIEW_CUSTOMER,
                    customerService::getAllCustomers));
            if (lastQuerySucceeded && salesTable.getSelectionModel().getSelectedItem() == null
                    && customerCombo.getValue() != null && confirmedSale.getCustomer() != null
                    && customerCombo.getValue().getId().equals(confirmedSale.getCustomer().getId())) {
                showSaleDetails(confirmedSale);
            }
            if (!lastQuerySucceeded) {
                messageLabel.setText(confirmedMessage
                        + " No se pudo actualizar la consulta de cartera; use Actualizar cartera sin registrar otro abono.");
            }
        } catch (RuntimeException refreshFailure) {
            clearPortfolioView();
            messageLabel.setText(confirmedMessage
                    + " No se pudo actualizar la cartera; use Actualizar cartera sin registrar otro abono.");
        }
    }

    @FXML
    private void handleRegisterGeneralDebt() {
        registerGeneralDebt(false);
    }

    @FXML
    private void handlePayGeneralDebt() {
        registerGeneralDebt(true);
    }

    private void registerGeneralDebt(boolean payment) {
        Customer selected;
        BigDecimal amount;
        String category;
        String description;
        PaymentMethod method;
        String fingerprint;
        try {
            requirePermission(payment ? Permission.REGISTER_PAYMENT : Permission.REGISTER_GENERAL_DEBT,
                    payment ? "No tiene permiso para abonar deuda general."
                            : "No tiene permiso para registrar deuda general.");
            if (generalDebtWorkflow == null) throw new IllegalStateException("La deuda general no está conectada.");
            selected = requireCustomerSelection();
            amount = new BigDecimal(generalDebtAmountField.getText().trim());
            category = requireText(generalDebtCategoryField.getText(), "La categoría es obligatoria.");
            description = requireText(generalDebtDescriptionField.getText(), "La descripción es obligatoria.");
            method = payment ? generalDebtPaymentMethodCombo.getValue() : null;
            if (payment && method == null) throw new IllegalArgumentException("Seleccione el medio de pago.");
            fingerprint = String.join("|", payment ? "PAYMENT" : "DEBT", selected.getId(),
                    amount.stripTrailingZeros().toPlainString(), category, description,
                    payment ? method.name() : "");
            if (pendingGeneralFingerprint != null && !pendingGeneralFingerprint.equals(fingerprint)) {
                throw new IllegalStateException("Hay una operación general de resultado incierto. Reintente los "
                        + "mismos datos antes de iniciar otra operación.");
            }
            if (pendingGeneralFingerprint == null) {
                if (!lastQuerySucceeded) throw new IllegalStateException("Actualice Cartera antes de registrar otra operación.");
                if (payment) {
                    BigDecimal available = historicalBalance(selected.getId());
                    if (amount.signum() <= 0 || amount.compareTo(available) > 0)
                        throw new IllegalArgumentException("El abono debe ser positivo y no superar el saldo histórico abonable.");
                }
            }
            if (pendingGeneralKey == null) pendingGeneralKey = UUID.randomUUID().toString();
            if (generalDebtOperationKeyLabel != null) {
                generalDebtOperationKeyLabel.setText("Referencia de deuda general: " + pendingGeneralKey);
            }
        } catch (RuntimeException invalid) {
            messageLabel.setText("Operación general no enviada: " + safeMessage(invalid));
            return;
        }

        try {
            if (payment) {
                authorizationService.execute(session, Permission.REGISTER_PAYMENT,
                        () -> generalDebtWorkflow.registerPayment(selected.getId(), amount, category,
                                description, pendingGeneralKey, method));
            } else {
                authorizationService.execute(session, Permission.REGISTER_GENERAL_DEBT,
                        () -> generalDebtWorkflow.registerDebt(selected.getId(), amount, category,
                                description, pendingGeneralKey));
            }
        } catch (IllegalArgumentException | SecurityException rejected) {
            pendingGeneralKey = null;
            pendingGeneralFingerprint = null;
            if (generalDebtOperationKeyLabel != null) {
                generalDebtOperationKeyLabel.setText("La clave se genera al registrar la siguiente operación.");
            }
            messageLabel.setText(payment ? "Abono general rechazado: " + safeMessage(rejected)
                    : "Deuda general rechazada: " + safeMessage(rejected));
            return;
        } catch (RuntimeException uncertain) {
            pendingGeneralFingerprint = fingerprint;
            messageLabel.setText("No se pudo confirmar la operación general: " + safeMessage(uncertain)
                    + " Se conserva su referencia; reintente con los mismos datos.");
            refreshPaymentPresentation();
            return;
        }

        pendingGeneralKey = null;
        pendingGeneralFingerprint = null;
        generalDebtAmountField.clear();
        generalDebtCategoryField.clear();
        generalDebtDescriptionField.clear();
        if (generalDebtOperationKeyLabel != null) {
            generalDebtOperationKeyLabel.setText("La clave se genera al registrar la siguiente operación.");
        }
        messageLabel.setText(payment ? "Abono aplicado solo a deuda general." : "Deuda general registrada.");
        try {
            showPortfolio(authorizationService.execute(session, Permission.VIEW_CUSTOMER,
                    customerService::getAllCustomers));
            if (!lastQuerySucceeded) {
                messageLabel.setText(confirmedGeneralOperationMessage(payment)
                        + " No se pudo actualizar la consulta de cartera; use Actualizar cartera sin repetir la operación.");
            }
        } catch (RuntimeException refreshFailure) {
            clearPortfolioView();
            messageLabel.setText(confirmedGeneralOperationMessage(payment)
                    + " No se pudo actualizar la cartera: " + safeMessage(refreshFailure)
                    + " Use Actualizar cartera sin repetir la operación.");
        }
    }

    private static String confirmedGeneralOperationMessage(boolean payment) {
        return payment ? "Abono general confirmado." : "Deuda general registrada correctamente.";
    }

    @FXML
    private void handleRefreshPortfolio() {
        try {
            requirePermission(Permission.VIEW_PORTFOLIO, "No tiene permiso para consultar la cartera.");
            List<Customer> refreshed = authorizationService.execute(session, Permission.VIEW_CUSTOMER,
                    customerService::getAllCustomers);
            showPortfolio(refreshed);
            if (lastQuerySucceeded) {
                messageLabel.setText("Cartera actualizada.");
            } else {
                messageLabel.setText("No se pudo consultar la cartera. Verifique la conexión y reintente.");
            }
        } catch (RuntimeException failure) {
            clearPortfolioView();
            messageLabel.setText("No se pudo consultar la cartera: " + safeMessage(failure)
                    + " Puede reintentar la consulta; no se registrará ningún abono.");
        }
    }

    private boolean refreshSelectedCustomer() {
        if (updatingView) return true;
        if (!authorizationService.hasPermission(session, Permission.VIEW_PORTFOLIO)
                || !authorizationService.hasPermission(session, Permission.VIEW_CUSTOMER)) {
            clearPortfolioView();
            messageLabel.setText("La sesión ya no permite consultar la cartera.");
            return false;
        }
        Customer selected = customerCombo.getValue();
        updatingView = true;
        try {
            portfolioTable.getSelectionModel().clearSelection();
            if (selected != null) portfolioTable.getItems().stream()
                    .filter(c -> c.getId().equals(selected.getId())).findFirst()
                    .ifPresent(row -> { portfolioTable.getSelectionModel().select(row); portfolioTable.scrollTo(row); });
        } finally { updatingView = false; }
        selectedCustomerLabel.setText(selected == null ? "Seleccione un cliente."
                : selected.getName() + " · " + selected.getId());
        if (selected == null) {
            if (individualObligationsController != null) individualObligationsController.clear();
            salesTable.getItems().clear();
            generalDebtMovementsTable.getItems().clear();
            showSaleDetails(null);
            aggregateDebtLabel.setText("Total pendiente: —");
            displayedGeneralBalance = null;
            displayedHistoricalBalance = null;
            historicalDebtLabel.setText("Saldo histórico abonable: —");
            refreshPaymentPresentation();
            salesDebtLabel.setText("Deuda de ventas: —");
            generalDebtLabel.setText("Deuda general: —");
            return true;
        }
        try {
            BigDecimal salesDebt;
            BigDecimal generalDebt;
            BigDecimal aggregate = selected.getBalance();
            String previousSaleId = salesTable.getSelectionModel().getSelectedItem() == null ? null
                    : salesTable.getSelectionModel().getSelectedItem().getId();
            if (generalDebtWorkflow != null) {
                CustomerDebtBreakdown breakdown = authorizationService.execute(session, Permission.VIEW_PORTFOLIO,
                        () -> generalDebtWorkflow.findBalance(selected.getId()));
                salesDebt = breakdown.outstandingSalesDebt();
                aggregate = breakdown.aggregateBalance();
                generalDebt = breakdown.generalDebt();
            } else {
                salesDebt = salesWorkflow == null ? BigDecimal.ZERO
                        : authorizationService.execute(session, Permission.VIEW_PORTFOLIO,
                            () -> salesWorkflow.outstandingSalesDebt(selected.getId()));
                generalDebt = selected.getBalance().subtract(salesDebt);
            }
            List<Sale> pendingSales = salesWorkflow == null ? List.of()
                    : authorizationService.execute(session, Permission.VIEW_SALES, salesWorkflow::listAll).stream()
                    .filter(sale -> sale.getCustomer() != null
                            && selected.getId().equals(sale.getCustomer().getId()))
                    .filter(sale -> sale.calculateBalance().signum() > 0)
                    .toList();
            salesTable.getItems().setAll(pendingSales);
            pendingSales.stream().filter(sale -> sale.getId().equals(previousSaleId)).findFirst()
                    .ifPresent(salesTable.getSelectionModel()::select);
            if (salesTable.getSelectionModel().getSelectedItem() == null) showSaleDetails(null);
            aggregateDebtLabel.setText("Total pendiente: " + money(aggregate));
            salesTable.setPlaceholder(new Label("Este cliente no tiene ventas fiadas pendientes."));
            generalDebtMovementsTable.setPlaceholder(new Label("Sin movimientos para el cliente y los filtros elegidos."));
            salesDebtLabel.setText("Deuda de ventas: " + money(salesDebt));
            generalDebtLabel.setText(generalDebt.signum() < 0
                    ? "Inconsistencia: ventas superan el saldo agregado."
                    : "Deuda general: " + money(generalDebt));
            displayedGeneralBalance = generalDebt;
            displayedHistoricalBalance = generalObligationsQuery == null ? null : historicalBalance(selected.getId());
            historicalDebtLabel.setText(displayedHistoricalBalance == null
                    ? "Saldo histórico abonable: no disponible; consulta no conectada."
                    : "Saldo histórico abonable: " + money(displayedHistoricalBalance));
            if (generalDebtWorkflow != null) {
                generalDebtMovementsTable.getItems().setAll(authorizationService.execute(session,
                        Permission.VIEW_PORTFOLIO, () -> generalDebtWorkflow.listMovements(selected.getId(),
                                movementFromDatePicker.getValue(), movementThroughDatePicker.getValue(),
                                movementCategoryFilterField.getText())).stream()
                        .filter(row -> row.obligationId() == null).toList());
            } else {
                generalDebtMovementsTable.getItems().clear();
                generalDebtMovementsTable.setPlaceholder(new Label("Historial general no conectado."));
            }
            lastQuerySucceeded = true;
            if (individualObligationsController != null) individualObligationsController.showCustomer(selected.getId());
            refreshPaymentPresentation();
            return true;
        } catch (RuntimeException failure) {
            clearPortfolioView();
            messageLabel.setText("No se pudo consultar la cartera: " + safeMessage(failure)
                    + " Use Actualizar cartera para reintentar.");
            return false;
        }
    }

    private void clearPortfolioView() {
        if (individualObligationsController != null) individualObligationsController.clear();
        updatingView = true;
        portfolioTable.getItems().clear();
        salesTable.getItems().clear();
        if (generalDebtMovementsTable != null) generalDebtMovementsTable.getItems().clear();
        customerCombo.getItems().clear();
        customerCombo.getSelectionModel().clearSelection();
        salesDebtLabel.setText("Deuda de ventas: no disponible");
        generalDebtLabel.setText("Deuda general: no disponible");
        updatingView = false;
        lastQuerySucceeded = false;
        displayedGeneralBalance = null;
        displayedHistoricalBalance = null;
        historicalDebtLabel.setText("Saldo histórico abonable: no disponible");
        aggregateDebtLabel.setText("Total pendiente: no disponible");
        selectedCustomerLabel.setText("Consulta no disponible. Actualice Cartera.");
        showSaleDetails(null);
        salesTable.setPlaceholder(new Label("Consulta no disponible. Use Actualizar cartera."));
        generalDebtMovementsTable.setPlaceholder(new Label("Consulta no disponible. Use Actualizar cartera."));
        refreshPaymentPresentation();
    }

    /** Presenta snapshots reales; no atribuye pagos generales a un cargo. */
    private void showSaleDetails(Sale sale) {
        salePaymentsTable.getItems().clear();
        if (sale != null && (authorizationService == null || session == null
                || !authorizationService.hasPermission(session, Permission.VIEW_PORTFOLIO)
                || !authorizationService.hasPermission(session, Permission.VIEW_SALES))) sale = null;
        if (sale == null) {
            saleDetailLabel.setText("Seleccione una venta para consultar sus productos e historial.");
            salePaymentsTable.setPlaceholder(new Label("Seleccione una venta."));
            return;
        }
        String products = sale.getLines().stream().map(line -> line.getQuantity() + " × "
                + line.getProduct().getName() + " " + line.getProduct().getVolumeMl() + " ml"
                + " (" + presentationName(line.getPresentation().code()) + ")")
                .collect(java.util.stream.Collectors.joining("; "));
        saleDetailLabel.setText("Venta " + sale.getId() + " · " + date(sale.getCreatedAt())
                + "\nTotal original: " + money(sale.calculateTotal()) + " · Pagado: " + money(sale.calculateTotalPaid())
                + " · Saldo: " + money(sale.calculateBalance()) + "\nProductos: " + products);
        salePaymentsTable.getItems().setAll(sale.getPayments());
        salePaymentsTable.setPlaceholder(new Label("Esta venta no tiene pagos registrados."));
    }

    /** Confirmación descriptiva; las validaciones y la escritura permanecen en los flujos actuales. */
    private void refreshPaymentPresentation() {
        Sale sale = salesTable.getSelectionModel().getSelectedItem();
        boolean allowed = session != null && authorizationService != null
                && authorizationService.hasPermission(session, Permission.REGISTER_PAYMENT);
        registerPaymentButton.setDisable(!allowed || salesWorkflow == null
                || (pendingKey == null && (sale == null || !lastQuerySucceeded)));
        registerPaymentButton.setAccessibleText(pendingKey == null ? "Registrar abono" : "Recuperar el abono original con la misma referencia");
        paymentConfirmationLabel.setText(pendingKey != null
                ? "Recuperación del intento original · Cliente: " + pendingCustomerDescription
                    + "\nDestino: venta " + pendingSaleId + "\nImporte: " + money(pendingAmount)
                    + " · Medio: " + methodName(pendingPaymentMethod)
                    + "\nSaldo resultante: pendiente de confirmar. No se enviará un abono nuevo."
                : sale == null ? "Seleccione una venta pendiente para abonar."
                : "Cliente: " + sale.getCustomer().getName() + " · " + sale.getCustomer().getId()
                    + "\nDestino: venta " + sale.getId() + "\nImporte solicitado: " + requestedAmount(paymentAmountField.getText())
                    + " · Medio: " + methodName(paymentMethodCombo.getValue())
                    + "\nSaldo actual de la venta: " + money(sale.calculateBalance())
                    + "\nSaldo resultante: " + resultingBalance(sale.calculateBalance(), paymentAmountField.getText(),
                            lastQuerySucceeded && paymentMethodCombo.getValue() != null));
        paymentOperationStateLabel.setText(pendingKey == null ? ""
                : "Abono pendiente de confirmar · Venta: " + pendingSaleId + "\nImporte: "
                    + money(pendingAmount) + " · Medio: " + methodName(pendingPaymentMethod)
                    + "\nReferencia: " + pendingKey + ". Reintente únicamente los mismos datos.");
        paymentOperationStateLabel.setVisible(pendingKey != null);
        paymentOperationStateLabel.setManaged(pendingKey != null);
        Customer customer = customerCombo.getValue();
        boolean historicalPaymentAvailable = lastQuerySucceeded && customer != null && displayedHistoricalBalance != null
                && displayedHistoricalBalance.signum() > 0;
        payGeneralDebtButton.setDisable(!allowed || generalDebtWorkflow == null
                || (pendingGeneralFingerprint == null && !historicalPaymentAvailable));
        generalPaymentConfirmationLabel.setText(customer == null ? "Seleccione un cliente."
                : "Destino: deuda histórica de " + customer.getName() + " · " + customer.getId()
                    + "\nDeuda general agregada: " + (displayedGeneralBalance == null ? "No disponible" : money(displayedGeneralBalance))
                    + "\nSaldo histórico abonable: " + (displayedHistoricalBalance == null ? "No disponible" : money(displayedHistoricalBalance))
                    + "\nImporte solicitado: " + requestedAmount(generalDebtAmountField.getText())
                    + " · Medio del abono: " + methodName(generalDebtPaymentMethodCombo.getValue())
                    + "\nSaldo histórico resultante del abono: " + resultingBalance(displayedHistoricalBalance,
                            generalDebtAmountField.getText(), lastQuerySucceeded && pendingGeneralKey == null
                                    && generalDebtPaymentMethodCombo.getValue() != null)
                    + "\nLas obligaciones individuales requieren un abono dirigido; no se pagan desde este formulario."
                    + "\nRegistrar deuda crea un cargo histórico, no una obligación individual.");
    }

    /** Estimación visual sobre el saldo consultado; el flujo vuelve a validar al escribir. */
    private static String resultingBalance(BigDecimal balance, String text, boolean known) {
        try {
            BigDecimal amount = new BigDecimal(text.trim());
            if (!known || balance == null || amount.signum() <= 0 || amount.compareTo(balance) > 0)
                return "No disponible; revise el importe o actualice la consulta.";
            return money(balance.subtract(amount)) + " (según consulta; sujeto a validación)";
        } catch (RuntimeException invalid) { return "No disponible; revise el importe."; }
    }

    private static String requestedAmount(String text) {
        try {
            BigDecimal amount = new BigDecimal(text.trim());
            return amount.signum() > 0 ? money(amount) : "Revise el importe";
        } catch (RuntimeException invalid) { return "Revise el importe"; }
    }

    private static <T> void moneyColumn(TableColumn<T, BigDecimal> column) {
        column.setCellFactory(ignored -> new TableCell<>() {
            @Override protected void updateItem(BigDecimal value, boolean empty) {
                super.updateItem(value, empty); setText(empty || value == null ? null : money(value));
            }
        });
    }

    private static String date(java.time.LocalDateTime value) {
        return value.format(java.time.format.DateTimeFormatter.ofPattern("dd/MM/uuuu HH:mm"));
    }

    private static String presentationName(String code) {
        return switch (code) {
            case "UNIT" -> "Unidad";
            case "HALF_BASKET" -> "Media canasta";
            case "FULL_BASKET" -> "Canasta completa";
            default -> code;
        };
    }

    private static String methodName(PaymentMethod method) {
        if (method == null) return "No disponible";
        return switch (method) {
            case EFECTIVO -> "Efectivo";
            case TRANSFERENCIA -> "Transferencia";
            case TARJETA -> "Tarjeta";
            case OTRO -> "Otro";
        };
    }

    private static StringConverter<PaymentMethod> paymentMethodConverter() {
        return new StringConverter<>() {
            @Override public String toString(PaymentMethod value) { return methodName(value); }
            @Override public PaymentMethod fromString(String value) { return null; }
        };
    }

    private void requirePermission(Permission permission, String message) {
        requireSessionAuthority();
        if (!authorizationService.hasPermission(session, permission)) throw new SecurityException(message);
    }

    private void requireSessionAuthority() {
        if (authorizationService == null) throw new SecurityException("No se configuró la autoridad de sesión.");
        authorizationService.requireSessionAuthority();
    }

    @FXML
    private void handleRefreshGeneralDebtMovements() {
        try {
            requirePermission(Permission.VIEW_PORTFOLIO, "No tiene permiso para consultar la cartera.");
            if (generalDebtWorkflow == null) throw new IllegalStateException("El historial general no está conectado.");
            if (!refreshSelectedCustomer()) throw new IllegalStateException("No se pudo actualizar la deuda general.");
            messageLabel.setText("Movimientos de deuda general actualizados.");
        } catch (RuntimeException failure) {
            messageLabel.setText("No se pudo consultar el historial general: " + safeMessage(failure));
        }
    }

    private Customer requireCustomerSelection() {
        Customer selected = customerCombo.getValue();
        if (selected == null) throw new IllegalArgumentException("Seleccione el cliente.");
        return selected;
    }

    private static String requireText(String value, String message) {
        if (value == null || value.isBlank()) throw new IllegalArgumentException(message);
        return value.trim();
    }

    private static String money(BigDecimal amount) {
        NumberFormat format = NumberFormat.getNumberInstance(Locale.forLanguageTag("es-CO"));
        format.setMinimumFractionDigits(2);
        format.setMaximumFractionDigits(Math.max(2, amount.scale()));
        return "$ " + format.format(amount);
    }

    private static String safeMessage(Throwable failure) {
        return UiErrorMessages.safeMessage(failure);
    }
}
