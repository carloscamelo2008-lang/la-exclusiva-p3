package com.laexclusiva.ui.controller;

import com.laexclusiva.ui.ThemeSupport;
import com.laexclusiva.model.*;
import com.laexclusiva.service.*;
import java.math.BigDecimal;
import java.text.NumberFormat;
import java.util.*;
import javafx.fxml.FXML;
import javafx.scene.control.*;
import javafx.util.StringConverter;

/** Consulta y abono dirigido de obligaciones existentes; los servicios conservan las reglas financieras. */
public final class IndividualObligationsController {
    @FXML private ComboBox<CustomerGeneralObligations.Individual> obligationCombo;
    @FXML private TextField obligationAmount;
    @FXML private ComboBox<PaymentMethod> obligationMethod;
    @FXML private Label obligationSummary;
    @FXML private Label obligationMessage;
    @FXML private Button obligationPay;
    @FXML private TableView<GeneralDebtMovement> obligationPayments;
    @FXML private TableColumn<GeneralDebtMovement,String> obligationPaymentDate;
    @FXML private TableColumn<GeneralDebtMovement,String> obligationPaymentAmount;
    @FXML private TableColumn<GeneralDebtMovement,String> obligationPaymentMethod;
    private CustomerGeneralObligationService service;
    private AuthorizationService authorization;
    private UserSession session;
    private Recovery recovery;
    private String customerId;
    private boolean queried;
    private java.util.function.Consumer<Intent> paymentOperation;
    private Runnable changed = () -> { };
    private java.util.function.Predicate<String> confirmation = text -> {
        Alert alert = new Alert(Alert.AlertType.CONFIRMATION, text, ButtonType.OK, ButtonType.CANCEL);
        ThemeSupport.apply(alert);
        alert.setHeaderText("Confirmar abono dirigido");
        return alert.showAndWait().orElse(ButtonType.CANCEL) == ButtonType.OK;
    };

    /** Referencia exacta del intento; nunca contiene contraseñas o una cuenta mutable. */
    public record Intent(String customerId, long obligationId, BigDecimal amount, PaymentMethod method, String key) { }

    /** Contexto del menú, aislado por objeto de sesión y autoridad, sin estado global o persistencia. */
    public static final class Recovery {
        private UserSession owner;
        private AuthorizationService authority;
        private Intent intent;
        synchronized void bind(UserSession session, AuthorizationService authorization) {
            if (owner != session || authority != authorization) clear();
            owner = session; authority = authorization;
            try { authority.execute(owner, Permission.VIEW_PORTFOLIO, () -> { }); }
            catch (SecurityException invalid) { clear(); throw invalid; }
        }
        synchronized Intent pending() { return intent; }
        synchronized void begin(Intent value) {
            if (intent != null && !intent.equals(value)) throw new IllegalStateException("Resuelva el intento anterior.");
            intent = value;
        }
        /** Descarta referencias al cerrar o cambiar de sesión; no escribe en servicios. */
        public synchronized void clear() { owner = null; authority = null; intent = null; }
        synchronized void resolved() { intent = null; }
    }

    @FXML private void initialize() {
        obligationCombo.setConverter(new StringConverter<>() {
            public String toString(CustomerGeneralObligations.Individual value) {
                if (value == null) return "";
                var row = value.obligation();
                return "#" + row.id() + " · " + row.concept() + " · " + money(row.pendingAmount());
            }
            public CustomerGeneralObligations.Individual fromString(String ignored) { return null; }
        });
        obligationMethod.getItems().setAll(PaymentMethod.values());
        obligationMethod.setValue(PaymentMethod.EFECTIVO);
        obligationMethod.setConverter(new StringConverter<>() {
            public String toString(PaymentMethod value) { return method(value); }
            public PaymentMethod fromString(String ignored) { return null; }
        });
        obligationCombo.valueProperty().addListener((o,a,b) -> present());
        obligationAmount.textProperty().addListener((o,a,b) -> present());
        obligationMethod.valueProperty().addListener((o,a,b) -> present());
        obligationPaymentDate.setCellValueFactory(c -> new javafx.beans.property.ReadOnlyStringWrapper(
                c.getValue().occurredAt().format(java.time.format.DateTimeFormatter.ofPattern("dd/MM/uuuu HH:mm"))));
        obligationPaymentAmount.setCellValueFactory(c -> new javafx.beans.property.ReadOnlyStringWrapper(money(c.getValue().amount())));
        obligationPaymentMethod.setCellValueFactory(c -> new javafx.beans.property.ReadOnlyStringWrapper(method(c.getValue().paymentMethod())));
        present();
    }

    /**
     * Conecta el servicio existente y un contexto del menú compartido al navegar.
     * @param service servicio autorizado de obligaciones
     * @param authorization autoridad de la composición activa
     * @param session sesión autenticada
     * @param recovery contexto exclusivamente de esta sesión
     * @param changed actualización de Cartera después de un abono confirmado
     */
    public void configure(CustomerGeneralObligationService service, AuthorizationService authorization,
                          UserSession session, Recovery recovery, Runnable changed) {
        recovery.bind(session, authorization);
        this.service = Objects.requireNonNull(service); this.authorization = authorization;
        this.session = session; this.recovery = recovery; this.changed = changed;
        this.paymentOperation = intent -> service.pay(session, intent.obligationId(), intent.amount(), intent.method(), intent.key());
        present();
    }

    /** Limpia datos consultados; conserva por separado cualquier intención incierta de la sesión. */
    public void clear() {
        customerId = null; queried = false;
        obligationCombo.getItems().clear(); obligationPayments.getItems().clear();
        obligationMessage.setText(""); present();
    }

    /** Consulta exclusivamente las obligaciones del cliente seleccionado, sin reutilizar resultados anteriores. */
    public void showCustomer(String id) {
        clear(); customerId = id;
        if (service == null || id == null) return;
        try {
            recovery.bind(session, authorization);
            var result = service.findByCustomer(session, id);
            obligationCombo.getItems().setAll(result.individual());
            queried = true;
            obligationMessage.setText(result.individual().isEmpty() ? "Este cliente no tiene obligaciones individuales." : "Seleccione una obligación para consultar sus abonos.");
        } catch (RuntimeException failure) {
            if (failure instanceof SecurityException) recovery.clear();
            obligationMessage.setText("No se pudieron consultar las obligaciones. Actualice Cartera.");
        }
        present();
    }

    private static String money(BigDecimal value) {
        return "COP " + NumberFormat.getCurrencyInstance(Locale.forLanguageTag("es-CO")).format(value);
    }
    private static String method(PaymentMethod value) {
        if (value == null) return "No registrado";
        return switch(value) { case EFECTIVO -> "Efectivo"; case TRANSFERENCIA -> "Transferencia"; case TARJETA -> "Tarjeta"; case OTRO -> "Otro"; };
    }
    private void present() {
        if (obligationPay == null) return;
        var pending = recovery == null ? null : recovery.pending();
        var selected = obligationCombo.getValue();
        obligationPayments.getItems().setAll(selected == null ? List.of() : selected.payments());
        boolean permitted = authorization != null && authorization.hasPermission(session, Permission.REGISTER_PAYMENT);
        obligationCombo.setDisable(pending != null);
        obligationAmount.setDisable(pending != null || !permitted);
        obligationMethod.setDisable(pending != null || !permitted);
        obligationPay.setText(pending == null ? "Abonar a esta obligación" : "Recuperar el mismo abono");
        boolean valid = false;
        if (pending != null) {
            obligationSummary.setText("Intento pendiente · cliente " + pending.customerId() + " · obligación #" + pending.obligationId()
                    + " · " + money(pending.amount()) + " · " + method(pending.method()) + " · referencia " + pending.key()
                    + ". La consulta no confirma la escritura; recupere con la misma referencia.");
            valid = true;
        } else if (selected != null && queried && selected.obligation().customerId().equals(customerId)) {
            var row = selected.obligation();
            obligationSummary.setText("Obligación #" + row.id() + " · " + row.concept() + " · Original: " + money(row.originalAmount())
                    + " · Pendiente: " + money(row.pendingAmount()) + (row.status() == GeneralObligation.Status.PAID ? " · Pagada" : " · Pendiente"));
            try {
                var amount = new BigDecimal(obligationAmount.getText().trim());
                valid = amount.signum() > 0 && amount.scale() <= 2 && amount.compareTo(row.pendingAmount()) <= 0 && obligationMethod.getValue() != null;
                if (valid) obligationSummary.setText(obligationSummary.getText() + " · Abono: " + money(amount) + " · " + method(obligationMethod.getValue())
                        + " · Saldo estimado: " + money(row.pendingAmount().subtract(amount)));
            } catch (NumberFormatException ignored) { }
        } else obligationSummary.setText("Seleccione un cliente y una obligación de una consulta vigente.");
        obligationPay.setDisable(!permitted || !valid);
    }

    @FXML private void handlePayObligation() {
        Intent intent;
        try {
            recovery.bind(session, authorization);
            authorization.execute(session, Permission.REGISTER_PAYMENT, () -> { });
            intent = recovery.pending();
            if (intent == null) {
                var selected = obligationCombo.getValue();
                if (!queried || selected == null || !selected.obligation().customerId().equals(customerId)) throw new IllegalArgumentException();
                var amount = new BigDecimal(obligationAmount.getText().trim());
                if (amount.signum() <= 0 || amount.scale() > 2 || amount.compareTo(selected.obligation().pendingAmount()) > 0 || obligationMethod.getValue() == null) throw new IllegalArgumentException();
                intent = new Intent(customerId, selected.obligation().id(), amount, obligationMethod.getValue(), UUID.randomUUID().toString());
                if (!confirmation.test("Cliente " + intent.customerId() + " · obligación #" + intent.obligationId() + " · " + money(amount) + " · " + method(intent.method()))) return;
                authorization.execute(session, Permission.REGISTER_PAYMENT, () -> { });
                if (!queried || !Objects.equals(customerId, intent.customerId()) || obligationCombo.getValue() == null
                        || obligationCombo.getValue().obligation().id() != intent.obligationId()) throw new IllegalArgumentException();
                recovery.begin(intent);
            }
        } catch (RuntimeException validationFailure) {
            // Todavía no se ha invocado la escritura. Nunca sustituir una intención anterior.
            if (validationFailure instanceof SecurityException) recovery.clear();
            obligationMessage.setText(validationFailure instanceof SecurityException ? "Sesión o permiso no vigente. No se puede abonar."
                    : recovery.pending() == null ? "Abono rechazado. Revise el importe y la obligación."
                    : "Resultado incierto. Conserve la referencia y recupere el mismo abono; no inicie otro.");
            present(); return;
        }
        obligationPay.setDisable(true);
        try {
            paymentOperation.accept(intent);
        } catch (RuntimeException unconfirmedResult) {
            // Desde la invocación, el tipo de excepción no demuestra rollback ni ausencia de pago.
            // Solo una revalidación independiente que confirme revocación puede cerrar el contexto.
            boolean revoked = false;
            try {
                recovery.bind(session, authorization);
                authorization.execute(session, Permission.REGISTER_PAYMENT, () -> { });
            } catch (SecurityException invalidSession) {
                recovery.clear(); revoked = true;
            } catch (RuntimeException unavailable) {
                // Un fallo de consulta de autorización tampoco elimina la intención original.
            }
            obligationMessage.setText(revoked ? "Sesión o permiso no vigente. No se puede recuperar el abono."
                    : "Resultado incierto. Conserve la referencia y recupere el mismo abono; no inicie otro.");
            present(); return;
        }
        recovery.resolved(); obligationAmount.clear();
        try { changed.run(); if (customerId != null) showCustomer(customerId);
            obligationMessage.setText(queried ? "Abono confirmado. Cartera actualizada." : "Abono confirmado. No se pudo actualizar la consulta; no repita el pago.");
        } catch (RuntimeException failedRefresh) {
            queried = false; obligationMessage.setText("Abono confirmado. Actualice Cartera; no repita el pago.");
        }
        present();
    }
    void setConfirmation(java.util.function.Predicate<String> confirmation) { this.confirmation = confirmation; }
}
