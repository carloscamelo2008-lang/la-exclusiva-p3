package com.laexclusiva.ui.controller;

import com.laexclusiva.model.AdministrativeAuditEvent;
import com.laexclusiva.model.CollectionChannel;
import com.laexclusiva.model.CollectionDashboard;
import com.laexclusiva.model.CollectionFollowUp;
import com.laexclusiva.model.CollectionProfile;
import com.laexclusiva.model.CollectionRecommendation;
import com.laexclusiva.model.Customer;
import com.laexclusiva.model.CustomerCollectionReminder;
import com.laexclusiva.model.Permission;
import com.laexclusiva.model.UserSession;
import com.laexclusiva.service.AdministrativeAuditService;
import com.laexclusiva.service.AccountStatementReportStore;
import com.laexclusiva.service.CollectionAssistantService;
import java.io.IOException;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.text.NumberFormat;
import java.util.Locale;
import java.util.List;
import java.util.logging.Level;
import java.util.logging.Logger;
import javafx.beans.property.ReadOnlyStringWrapper;
import javafx.fxml.FXML;
import javafx.scene.control.CheckBox;
import javafx.scene.control.Button;
import javafx.scene.control.ComboBox;
import javafx.scene.control.DatePicker;
import javafx.scene.control.Label;
import javafx.scene.control.TableColumn;
import javafx.scene.control.TableView;
import javafx.scene.control.TextField;
import javafx.util.StringConverter;

/** Presenta recomendaciones y herramientas de cobranza con permisos validados por los servicios. */
public final class CollectionsController {
    private static final Logger LOGGER = Logger.getLogger(CollectionsController.class.getName());

    @FXML private Label metricsLabel;
    @FXML private Label messageLabel;
    @FXML private TableView<CollectionRecommendation> recommendationsTable;
    @FXML private TableColumn<CollectionRecommendation, String> customerIdColumn;
    @FXML private TableColumn<CollectionRecommendation, String> customerNameColumn;
    @FXML private TableColumn<CollectionRecommendation, String> balanceColumn;
    @FXML private TableColumn<CollectionRecommendation, String> priorityColumn;
    @FXML private TableColumn<CollectionRecommendation, String> ageColumn;
    @FXML private TableColumn<CollectionRecommendation, String> explanationColumn;
    @FXML private ComboBox<Customer> customerCombo;
    @FXML private ComboBox<CollectionChannel> channelCombo;
    @FXML private CheckBox consentCheck;
    @FXML private CheckBox remindersCheck;
    @FXML private DatePicker commitmentDatePicker;
    @FXML private TextField noteField;
    @FXML private TableView<CollectionFollowUp> historyTable;
    @FXML private TableColumn<CollectionFollowUp, String> historyDateColumn;
    @FXML private TableColumn<CollectionFollowUp, String> historyEventColumn;
    @FXML private TableColumn<CollectionFollowUp, String> historyNoteColumn;
    @FXML private TableView<CustomerCollectionReminder> remindersTable;
    @FXML private TableColumn<CustomerCollectionReminder, String> reminderCustomerColumn;
    @FXML private TableColumn<CustomerCollectionReminder, String> reminderChannelColumn;
    @FXML private TableColumn<CustomerCollectionReminder, String> reminderStatusColumn;
    @FXML private TableColumn<CustomerCollectionReminder, String> reminderBalanceColumn;
    @FXML private TableColumn<CustomerCollectionReminder, String> reminderAttemptColumn;
    @FXML private TableView<AdministrativeAuditEvent> auditTable;
    @FXML private TableColumn<AdministrativeAuditEvent, String> auditDateColumn;
    @FXML private TableColumn<AdministrativeAuditEvent, String> auditActorColumn;
    @FXML private TableColumn<AdministrativeAuditEvent, String> auditActionColumn;
    @FXML private TableColumn<AdministrativeAuditEvent, String> auditTargetColumn;
    @FXML private TableColumn<AdministrativeAuditEvent, String> auditResultColumn;
    @FXML private javafx.scene.layout.VBox administrationPane;
    @FXML private javafx.scene.layout.VBox profileEditor;
    @FXML private Button saveProfileButton;
    @FXML private Button acknowledgeUncertainButton;
    @FXML private Label dashboardQueryStateLabel;
    @FXML private Label profileQueryStateLabel;
    @FXML private Label uncertainWriteLabel;
    @FXML private Label historyTitleLabel;

    private enum QueryState { PENDING, UPDATED, FAILED, STALE }
    private static final DateTimeFormatter DATE_TIME = DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm:ss", Locale.forLanguageTag("es-CO"));
    private QueryState profileQueryState = QueryState.PENDING;
    private String loadedCustomerId;
    private LocalDateTime lastProfileSuccess;
    private LocalDateTime lastDashboardSuccess;
    @FXML private ComboBox<FollowupRecoveryContext.Notice> uncertainOperationCombo;
    @FXML private Button reviewUncertainButton;
    @FXML private Button prepareRemindersButton;
    private FollowupRecoveryContext recovery;
    private String reviewedReference;
    private boolean updatingNotices;
    private ProfileDraft baseline;
    private boolean applyingProfile;
    private record ProfileDraft(CollectionChannel channel, boolean consent, boolean reminders,
                                LocalDate commitment, String note) { }

    private CollectionAssistantService assistant;
    private com.laexclusiva.service.CustomerAccountStatementService accountStatements;

    /** Inyecta la consulta consolidada de la composición activa, sin fallback ante errores. */
    public void setAccountStatementService(com.laexclusiva.service.CustomerAccountStatementService service) {
        this.accountStatements = java.util.Objects.requireNonNull(service);
    }

    private AccountStatementReportStore reportStore = AccountStatementReportStore.fromEnvironment();
    private AdministrativeAuditService audit;
    private UserSession session;
    private com.laexclusiva.service.AuthorizationService authorization;

    void setReportStore(AccountStatementReportStore reportStore) {
        if (reportStore == null) throw new IllegalArgumentException("La carpeta de reportes es obligatoria.");
        this.reportStore = reportStore;
    }

    @FXML
    private void initialize() {
        customerIdColumn.setCellValueFactory(cell -> text(cell.getValue().customerId()));
        customerNameColumn.setCellValueFactory(cell -> text(cell.getValue().customerName()));
        balanceColumn.setCellValueFactory(cell -> text(money(cell.getValue().outstandingBalance())));
        priorityColumn.setCellValueFactory(cell -> text(priorityLabel(cell.getValue().priority())));
        ageColumn.setCellValueFactory(cell -> text(cell.getValue().debtAge()));
        explanationColumn.setCellValueFactory(cell -> text(cell.getValue().explanation()));
        historyDateColumn.setCellValueFactory(cell -> text(dateTime(cell.getValue().occurredAt())));
        historyEventColumn.setCellValueFactory(cell -> text(switch (cell.getValue().eventType()) {
            case COMMITMENT_SET -> "Compromiso registrado";
            case CONSENT_CHANGED -> "Consentimiento actualizado";
            case BALANCE_CHANGED -> "Saldo actualizado";
            case NOTE_ADDED -> "Nota de seguimiento";
            case REMINDER_PREPARED -> "Aviso preparado";
            case REMINDER_SENT -> "Resultado de aviso histórico";
            case REMINDER_FAILED -> "Aviso histórico rechazado";
            case REMINDER_UNCERTAIN -> "Aviso histórico por conciliar";
        }));
        historyNoteColumn.setCellValueFactory(cell -> text(cell.getValue().note() == null ? "" : cell.getValue().note()));
        reminderCustomerColumn.setCellValueFactory(cell -> text(cell.getValue().customerId()));
        reminderChannelColumn.setCellValueFactory(cell -> text(switch (cell.getValue().channel()) {
            case NONE -> "Sin seguimiento"; case EMAIL -> "Correo histórico (no operativo)";
            case PHONE -> "Teléfono (manual)";
        }));
        reminderStatusColumn.setCellValueFactory(cell -> text(reminderStatusLabel(cell.getValue().status())));
        reminderBalanceColumn.setCellValueFactory(cell -> text(money(cell.getValue().balanceSnapshot())));
        reminderAttemptColumn.setCellValueFactory(cell -> text(cell.getValue().attemptId() == null
                ? "" : cell.getValue().attemptId().toString()));
        auditDateColumn.setCellValueFactory(cell -> text(dateTime(cell.getValue().occurredAt())));
        auditActorColumn.setCellValueFactory(cell -> text(cell.getValue().actorUserId()));
        auditActionColumn.setCellValueFactory(cell -> text(switch (cell.getValue().action()) {
            case USER_CREATED -> "Usuario creado"; case ROLE_CHANGED -> "Rol actualizado";
            case ACCOUNT_ACTIVATED -> "Cuenta activada"; case ACCOUNT_DEACTIVATED -> "Cuenta desactivada";
            case PASSWORD_RESET -> "Contraseña restablecida"; case SELLER_ASSIGNMENT_CHANGED -> "Vendedor asignado";
            case STATEMENT_SEND_ATTEMPT -> "Intento de aviso histórico";
        }));
        auditTargetColumn.setCellValueFactory(cell -> text((cell.getValue().targetType() == AdministrativeAuditEvent.TargetType.USER ? "Usuario" : "Cliente") + ": "
                + cell.getValue().targetReference()));
        auditResultColumn.setCellValueFactory(cell -> text(switch (cell.getValue().result()) {
            case SUCCESS -> "Correcto"; case FAILED -> "Fallido"; case UNCERTAIN -> "Incierto";
        }));
        customerCombo.setConverter(new StringConverter<>() {
            @Override public String toString(Customer customer) {
                return customer == null ? "" : customer.getName() + " (" + customer.getId() + ")";
            }
            @Override public Customer fromString(String value) { return null; }
        });
        channelCombo.getItems().setAll(CollectionChannel.NONE, CollectionChannel.PHONE);
        channelCombo.setConverter(new StringConverter<>() {
            @Override public String toString(CollectionChannel channel) {
                return channel == null ? "" : switch (channel) {
                    case NONE -> "Sin autorización";
                    case EMAIL -> "Correo histórico (no operativo)";
                    case PHONE -> "Teléfono (manual)";
                };
            }
            @Override public CollectionChannel fromString(String value) { return null; }
        });
        uncertainOperationCombo.setConverter(new StringConverter<>() {
            @Override public String toString(FollowupRecoveryContext.Notice notice) {
                return notice == null ? "" : (notice.customerId() == null ? "Lote semanal" : "Cliente " + notice.customerId())
                        + " · " + dateTime(notice.startedAt()) + " · " + notice.localReference();
            }
            @Override public FollowupRecoveryContext.Notice fromString(String value) { return null; }
        });
        uncertainOperationCombo.valueProperty().addListener((o, before, after) -> {
            if (!updatingNotices) { reviewedReference = null; refreshProfileControls(); }
        });
        channelCombo.setValue(CollectionChannel.NONE);
        channelCombo.valueProperty().addListener((o, before, after) -> refreshProfileControls());
        consentCheck.selectedProperty().addListener((o, before, after) -> refreshProfileControls());
        remindersCheck.selectedProperty().addListener((o, before, after) -> refreshProfileControls());
        commitmentDatePicker.valueProperty().addListener((o, before, after) -> refreshProfileControls());
        noteField.textProperty().addListener((o, before, after) -> refreshProfileControls());
        historyTable.setPlaceholder(new Label("Seleccione un cliente y actualice su consulta."));
        recommendationsTable.setPlaceholder(new Label("No hay alertas con saldo pendiente."));
        remindersTable.setPlaceholder(new Label("No hay seguimientos internos preparados."));
        auditTable.setPlaceholder(new Label("No hay eventos administrativos disponibles."));
        clearProfile(QueryState.PENDING, "Seleccione un cliente para consultar su seguimiento.");
    }

    /** Configura el tablero con la sesión actual; el detalle de contacto se entrega solo al administrador. */
    public void configure(CollectionAssistantService assistant, AdministrativeAuditService audit,
            List<Customer> customers, UserSession session,
            com.laexclusiva.service.AuthorizationService authorization) {
        if (assistant == null || audit == null || customers == null || session == null || authorization == null) {
            throw new IllegalArgumentException("La vista requiere servicios, clientes y sesión.");
        }
        if (recovery != null && !recovery.belongsTo(session, authorization)) recovery.close();
        FollowupRecoveryContext context = recovery != null && recovery.belongsTo(session, authorization)
                ? recovery : new FollowupRecoveryContext(session, authorization);
        configure(assistant, audit, customers, session, authorization, context);
    }

    /** El menú comparte este contexto entre vistas; no se comparten borradores editables. */
    void configure(CollectionAssistantService assistant, AdministrativeAuditService audit,
            List<Customer> customers, UserSession session,
            com.laexclusiva.service.AuthorizationService authorization, FollowupRecoveryContext recovery) {
        if (recovery == null || !recovery.belongsTo(session, authorization)) {
            throw new SecurityException("El contexto no corresponde a esta sesión y autoridad.");
        }
        if (assistant == null || audit == null || customers == null || session == null || authorization == null) {
            throw new IllegalArgumentException("La vista requiere servicios, clientes y sesión.");
        }
        authorization.requireSessionAuthority();
        if (!authorization.hasPermission(session, Permission.VIEW_PORTFOLIO)) {
            throw new SecurityException("No tiene permiso para consultar la Cartera.");
        }
        this.recovery = recovery;
        this.assistant = assistant;
        this.audit = audit;
        this.session = session;
        this.authorization = authorization;
        customerCombo.getItems().clear();
        clearProfile(QueryState.PENDING, "Seleccione un cliente para consultar su seguimiento.");
        boolean administrator = authorization.hasPermission(session, Permission.MANAGE_COLLECTION);
        administrationPane.setVisible(administrator);
        administrationPane.setManaged(administrator);
        if (administrator) customerCombo.getItems().setAll(customers.stream().map(Customer::copy).toList());
        refreshDashboard();
        if (administrator) {
            refreshReminders();
            refreshAudit();
        }
        refreshProfileControls();
    }

    @FXML private void handleRefresh() {
        boolean dashboardOk = refreshDashboard(true);
        if (isAdministrator() && customerCombo.getValue() != null) {
            boolean profileOk = loadSelectedProfile();
            if (dashboardOk && profileOk) messageLabel.setText(!recovery.blocksWrites()
                    ? "Consulta actualizada. No se realizó ninguna escritura."
                    : "Consulta actualizada. Revise manualmente el resultado incierto; no se ha repetido la escritura.");
            else if (profileOk) messageLabel.setText("Consulta del cliente actualizada. No se pudo actualizar el tablero. No se realizó ninguna escritura.");
        }
    }

    @FXML
    private void handleCustomerSelected() {
        loadSelectedProfile();
    }

    private boolean loadSelectedProfile() {
        clearProfile(QueryState.PENDING, "Consulta pendiente del cliente seleccionado.");
        Customer selected = customerCombo.getValue();
        if (!isAdministrator() || selected == null) {
            clearProfile(QueryState.PENDING, "Seleccione un cliente con una sesión administrativa vigente.");
            return false;
        }
        try {
            CollectionProfile profile = assistant.profile(session, selected.getId());
            List<CollectionFollowUp> history = assistant.history(session, selected.getId());
            if (!isAdministrator() || customerCombo.getValue() == null
                    || !selected.getId().equals(customerCombo.getValue().getId())
                    || !selected.getId().equals(profile.customerId())
                    || history.stream().anyMatch(row -> !selected.getId().equals(row.customerId()))) {
                throw new SecurityException("La consulta no corresponde al cliente y sesión actuales.");
            }
            boolean oldEmailProfile = profile.authorizedChannel() == CollectionChannel.EMAIL;
            applyingProfile = true;
            channelCombo.setValue(oldEmailProfile ? CollectionChannel.NONE : profile.authorizedChannel());
            consentCheck.setSelected(!oldEmailProfile && profile.collectionConsent());
            remindersCheck.setSelected(!oldEmailProfile && profile.remindersEnabled());
            commitmentDatePicker.setValue(profile.commitmentDate());
            noteField.clear();
            historyTable.getItems().setAll(history);
            historyTitleLabel.setText("Historial de " + selected.getName() + " · " + selected.getId());
            historyTable.setPlaceholder(new Label("Este cliente no tiene eventos de seguimiento registrados."));
            applyingProfile = false;
            loadedCustomerId = selected.getId();
            baseline = draft();
            lastProfileSuccess = now();
            profileQueryState = QueryState.UPDATED;
            var notice = uncertainOperationCombo.getValue();
            if (notice != null && notice.operation() == FollowupRecoveryContext.Operation.SAVE_PROFILE
                    && selected.getId().equals(notice.customerId())) reviewedReference = notice.localReference();
            showQueryState(profileQueryStateLabel, "Consulta actualizada · Cliente: " + loadedCustomerId
                    + " · " + dateTime(lastProfileSuccess), QueryState.UPDATED);
            refreshProfileControls();
            messageLabel.setText(oldEmailProfile
                    ? "El perfil de correo histórico se conserva, pero no está disponible para nuevos envíos. Confirme cualquier autorización telefónica antes de guardarla."
                    : "Seguimiento cargado. El teléfono se consulta del registro del cliente; no se envían correos.");
            return true;
        } catch (RuntimeException failure) {
            applyingProfile = false;
            clearProfile(QueryState.FAILED, "Consulta fallida. Actualice la consulta antes de guardar.");
            showSafeFailure("No se pudo consultar el perfil de cobranza.", failure);
            return false;
        }
    }

    @FXML
    private void handleSaveProfile() {
        if (!isAdministrator()) {
            clearProfile(QueryState.STALE, "Consulta desactualizada: sesión o permisos no vigentes.");
            messageLabel.setText("Solo administración con sesión vigente puede cambiar las preferencias."); return;
        }
        Customer customer = customerCombo.getValue();
        if (!hasCurrentProfile() || recovery.blocksWrites()) {
            messageLabel.setText(!recovery.blocksWrites()
                    ? "Actualice la consulta del cliente seleccionado antes de guardar."
                    : "Hay un resultado incierto. Consulte y revise manualmente el cliente original antes de registrar otra gestión.");
            return;
        }
        ProfileDraft requested = draft();
        if (requested.equals(baseline)) {
            messageLabel.setText("No hay cambios nuevos para guardar."); return;
        }
        FollowupRecoveryContext.Notice attempt = null;
        try {
            attempt = recovery.begin(customer.getId(), FollowupRecoveryContext.Operation.SAVE_PROFILE,
                    new FollowupRecoveryContext.ProfileIntent(requested.channel(), requested.consent(),
                            requested.reminders(), requested.commitment(), requested.note()));
            authorization.execute(session, Permission.MANAGE_COLLECTION, () -> { });
        } catch (RuntimeException beforeSubmission) {
            // No se invocó saveProfile: retirar solo el aviso creado para este intento local.
            recovery.confirmed(attempt);
            recovery.validate();
            messageLabel.setText("Seguimiento rechazado. " + UiErrorMessages.safeMessage(beforeSubmission));
            if (beforeSubmission instanceof SecurityException) clearProfile(QueryState.STALE, "Consulta desactualizada: revise la sesión.");
            return;
        }
        try {
            // saveProfile revalida por sí mismo la sesión. Desde aquí cualquier excepción puede ser posterior a la escritura.
            assistant.saveProfile(session, customer.getId(), null,
                    requested.channel(), requested.consent(), requested.reminders(),
                    requested.commitment(), requested.note());
        } catch (RuntimeException unconfirmedResult) {
            // No inferir rollback por IllegalArgumentException/SecurityException. El contexto comprueba
            // por separado la revocación o cambio de identidad y conserva avisos si la consulta falla.
            recovery.uncertain(attempt);
            clearProfile(QueryState.STALE, "Resultado incierto: no se repetirá automáticamente.");
            messageLabel.setText("Resultado incierto. No se pudo confirmar si el seguimiento quedó guardado. Revise manualmente el aviso antes de otra gestión.");
            return;
        }

        recovery.confirmed(attempt);
        // La escritura ya está confirmada: ningún fallo de lectura puede convertirla en rechazo.
        clearProfile(QueryState.STALE, "Seguimiento confirmado; consulta desactualizada.");
        boolean profileOk = loadSelectedProfile();
        boolean dashboardOk = refreshDashboard(false);
        if (!profileOk || !dashboardOk) {
            clearProfile(QueryState.STALE, "Consulta desactualizada tras un guardado confirmado. Actualice la consulta.");
            messageLabel.setText("Seguimiento guardado correctamente. No se pudo actualizar la información. Actualice la consulta.");
        } else {
            messageLabel.setText("Seguimiento guardado correctamente. No se enviará correo.");
        }
    }

    @FXML private void handleReviewUncertain() {
        reviewedReference = null;
        if (!isAdministrator()) { refreshProfileControls(); return; }
        var notice = uncertainOperationCombo.getValue();
        if (notice == null || notice.status() != FollowupRecoveryContext.Status.UNCERTAIN) return;
        if (notice.operation() == FollowupRecoveryContext.Operation.SAVE_PROFILE) {
            var customer = customerCombo.getItems().stream().filter(c -> c.getId().equals(notice.customerId())).findFirst();
            if (customer.isEmpty()) {
                messageLabel.setText("El cliente original no está disponible. El aviso se conserva para revisión manual.");
                return;
            }
            customerCombo.setValue(customer.get());
            loadSelectedProfile();
        } else if (refreshReminders()) {
            reviewedReference = notice.localReference();
        }
        refreshProfileControls();
        if (reviewedReference != null) messageLabel.setText("Consulta para revisión disponible. Esto no confirma la escritura ni autoriza un reintento automático.");
    }

    @FXML private void handleAcknowledgeUncertain() {
        var notice = uncertainOperationCombo.getValue();
        if (!isAdministrator() || notice == null || !notice.localReference().equals(reviewedReference)) return;
        if (notice.operation() == FollowupRecoveryContext.Operation.SAVE_PROFILE
                && (!hasCurrentProfile() || !notice.customerId().equals(loadedCustomerId))) return;
        if (!recovery.acknowledge(notice.localReference())) return;
        reviewedReference = null;
        clearProfile(QueryState.STALE, "Revisión manual reconocida. Actualice la consulta para continuar.");
        messageLabel.setText("Revisión manual reconocida. No se ha repetido ninguna escritura ni confirmado automáticamente su resultado.");
    }

    private ProfileDraft draft() {
        return new ProfileDraft(channelCombo.getValue(), consentCheck.isSelected(), remindersCheck.isSelected(),
                commitmentDatePicker.getValue(), noteField.getText() == null ? "" : noteField.getText().trim());
    }

    private boolean hasCurrentProfile() {
        return profileQueryState == QueryState.UPDATED && loadedCustomerId != null
                && customerCombo.getValue() != null && loadedCustomerId.equals(customerCombo.getValue().getId());
    }

    private void clearProfile(QueryState state, String explanation) {
        reviewedReference = null;
        applyingProfile = true;
        loadedCustomerId = null; baseline = null; profileQueryState = state;
        channelCombo.setValue(CollectionChannel.NONE); consentCheck.setSelected(false); remindersCheck.setSelected(false);
        commitmentDatePicker.setValue(null); noteField.clear(); historyTable.getItems().clear();
        historyTitleLabel.setText("Historial del cliente consultado");
        historyTable.setPlaceholder(new Label(state == QueryState.FAILED || state == QueryState.STALE
                ? "Historial no disponible. Actualice la consulta del cliente." : "Seleccione un cliente para consultar su historial."));
        applyingProfile = false;
        showQueryState(profileQueryStateLabel, explanation + (lastProfileSuccess == null ? ""
                : " Última consulta exitosa anterior: " + dateTime(lastProfileSuccess)), state);
        refreshProfileControls();
    }

    private void refreshProfileControls() {
        if (applyingProfile) return;
        boolean admin = isAdministrator();
        administrationPane.setVisible(admin); administrationPane.setManaged(admin);
        boolean valid = admin && hasCurrentProfile();
        boolean blocked = recovery != null && recovery.blocksWrites();
        profileEditor.setDisable(!valid || blocked);
        saveProfileButton.setDisable(!valid || blocked || baseline == null || baseline.equals(draft()));
        prepareRemindersButton.setDisable(!admin || blocked);
        var notices = recovery == null ? List.<FollowupRecoveryContext.Notice>of() : recovery.notices();
        var previousNotice = uncertainOperationCombo.getValue();
        updatingNotices = true;
        uncertainOperationCombo.getItems().setAll(notices);
        uncertainOperationCombo.setValue(notices.stream().filter(n -> previousNotice != null
                && n.localReference().equals(previousNotice.localReference())).findFirst().orElse(notices.isEmpty() ? null : notices.get(0)));
        updatingNotices = false;
        var selected = uncertainOperationCombo.getValue();
        boolean uncertain = admin && selected != null;
        for (javafx.scene.Node node : List.of(uncertainWriteLabel, uncertainOperationCombo, reviewUncertainButton, acknowledgeUncertainButton)) {
            node.setVisible(uncertain); node.setManaged(uncertain);
        }
        if (selected != null) {
            var profile = selected.profile();
            String requested = profile == null ? "Lote semanal: alcance de clientes no confirmado."
                    : "Solicitado: " + (profile.channel() == CollectionChannel.PHONE ? "Teléfono manual" : "Sin autorización")
                    + "; contacto " + (profile.consent() ? "autorizado" : "no autorizado")
                    + "; seguimiento " + (profile.reminders() ? "habilitado" : "deshabilitado")
                    + "; compromiso " + (profile.commitment() == null ? "sin fecha" : profile.commitment())
                    + (profile.note().isBlank() ? "" : "; nota: " + profile.note());
            uncertainWriteLabel.setText("Avisos pendientes: " + notices.size() + ". Resultado "
                    + (selected.status() == FollowupRecoveryContext.Status.IN_PROGRESS ? "en curso" : "incierto")
                    + " del " + (selected.customerId() == null ? "lote semanal" : "cliente " + selected.customerId())
                    + ". " + (selected.operation() == FollowupRecoveryContext.Operation.SAVE_PROFILE ? "Guardar seguimiento" : "Preparar seguimiento semanal")
                    + " · " + dateTime(selected.startedAt()) + "\nReferencia local (no es una transacción confirmada): "
                    + selected.localReference() + "\n" + requested
                    + "\nConsulte y revise manualmente. No existe reintento idempotente ni confirmación automática.");
        } else uncertainWriteLabel.setText("");
        reviewUncertainButton.setDisable(!uncertain || selected.status() != FollowupRecoveryContext.Status.UNCERTAIN);
        acknowledgeUncertainButton.setDisable(!uncertain || !selected.localReference().equals(reviewedReference)
                || selected.status() != FollowupRecoveryContext.Status.UNCERTAIN
                || selected.operation() == FollowupRecoveryContext.Operation.SAVE_PROFILE
                    && (!valid || !java.util.Objects.equals(loadedCustomerId, selected.customerId())));
    }

    private static void showQueryState(Label label, String text, QueryState state) {
        label.setText(text); label.getStyleClass().setAll("label", "followup-query", "query-" + state.name().toLowerCase(Locale.ROOT));
    }

    private static LocalDateTime now() { return LocalDateTime.now(ZoneId.of("America/Bogota")); }
    private static String dateTime(LocalDateTime value) { return value == null ? "No registrada" : DATE_TIME.format(value); }
    private static String money(java.math.BigDecimal value) {
        NumberFormat format = NumberFormat.getNumberInstance(Locale.forLanguageTag("es-CO"));
        format.setMinimumFractionDigits(2); format.setMaximumFractionDigits(Math.max(2, value.scale()));
        return "COP " + format.format(value);
    }

    @FXML
    private void handleGenerateStatement() {
        if (!hasPermission(Permission.VIEW_PORTFOLIO)) { messageLabel.setText("No tiene permiso para consultar Cartera."); return; }
        String customerId = selectedCustomerId();
        if (customerId == null) return;
        try {
            byte[] pdf;
            LocalDate generatedDate;
            if (accountStatements != null) {
                var snapshot = accountStatements.generateForCustomer(session, customerId);
                var information = assistant.statementInformation(session, customerId);
                pdf = new com.laexclusiva.service.AccountStatementPdfGenerator().generate(snapshot, information);
                generatedDate = snapshot.generatedAt().atZone(java.time.ZoneId.of("America/Bogota")).toLocalDate();
            } else {
                // Compatibilidad de composiciones antiguas: producción siempre inyecta la consulta consolidada.
                pdf = assistant.statementPdf(session, customerId);
                generatedDate = LocalDate.now();
            }
            java.nio.file.Path file = reportStore.save(customerId, generatedDate, pdf);
            messageLabel.setText("Estado de cuenta guardado.\nRuta: " + file
                    + "\nDocumento informativo; no es factura electrónica DIAN.");
        } catch (RuntimeException | IOException failure) {
            showSafeFailure("No se pudo generar el estado de cuenta.", failure);
        }
    }

    @FXML
    private void handleOpenReportFolder() {
        if (!hasPermission(Permission.VIEW_PORTFOLIO)) {
            messageLabel.setText("No tiene permiso para consultar Cartera.");
            return;
        }
        try {
            reportStore.openDirectory();
            messageLabel.setText("Carpeta de reportes: " + reportStore.directory());
        } catch (RuntimeException | IOException failure) {
            showSafeFailure("No se pudo abrir la carpeta de reportes: " + reportStore.directory(), failure);
        }
    }

    @FXML private void handlePrepareReminders() {
        if (!isAdministrator() || recovery.blocksWrites()) {
            messageLabel.setText("Revise los avisos pendientes y la sesión antes de preparar otro lote."); return;
        }
        FollowupRecoveryContext.Notice attempt = null;
        CollectionAssistantService.PreparationResult result;
        try {
            attempt = recovery.begin(null, FollowupRecoveryContext.Operation.PREPARE_WEEKLY, null);
            result = assistant.prepareWeeklyReminders(session);
        } catch (RuntimeException failure) {
            // El lote puede haber escrito para otros clientes antes de fallar: no se declara rechazo definitivo.
            recovery.uncertain(attempt);
            showSafeFailure("No se pudo confirmar el resultado del lote semanal. Revise manualmente los avisos.", failure);
            refreshProfileControls(); return;
        }
        recovery.confirmed(attempt);
        boolean remindersOk = refreshReminders();
        boolean dashboardOk = refreshDashboard(false);
        messageLabel.setText(remindersOk && dashboardOk ? "Seguimientos internos nuevos: " + result.created()
                + ". Este tablero no envía correos."
                : "Preparación confirmada. No se pudo actualizar la información. Actualice la consulta.");
        refreshProfileControls();
    }

    @FXML private void handleRefreshReminders() { refreshReminders(); }
    @FXML private void handleRefreshAudit() { refreshAudit(); }

    @FXML
    private void refreshDashboard() {
        refreshDashboard(false);
    }

    private boolean refreshDashboard(boolean confirmSuccessfulRefresh) {
        showQueryState(dashboardQueryStateLabel, "Consulta pendiente del tablero.", QueryState.PENDING);
        try {
            CollectionDashboard dashboard = assistant.dashboard(session);
            recommendationsTable.getItems().setAll(dashboard.recommendations());
            metricsLabel.setText("Compromisos vencidos: " + dashboard.overdueCommitments()
                    + " | Deudas 30+ días: " + dashboard.agedDebts()
                    + " | Próximos 3 días: " + dashboard.upcomingCommitments()
                    + " | Avisos pendientes de revisión: " + dashboard.statementsPendingReview());
            if (confirmSuccessfulRefresh) messageLabel.setText("Tablero actualizado.");
            lastDashboardSuccess = now();
            showQueryState(dashboardQueryStateLabel, "Consulta actualizada · Última consulta exitosa del tablero: "
                    + dateTime(lastDashboardSuccess), QueryState.UPDATED);
            return true;
        } catch (RuntimeException failure) {
            recommendationsTable.getItems().clear();
            metricsLabel.setText("Indicadores no disponibles.");
            showSafeFailure("No se pudo actualizar el tablero.", failure);
            showQueryState(dashboardQueryStateLabel, "Consulta fallida · Indicadores no disponibles."
                    + (lastDashboardSuccess == null ? "" : " Última consulta exitosa anterior: " + dateTime(lastDashboardSuccess)), QueryState.FAILED);
            if (!hasPermission(Permission.VIEW_PORTFOLIO)) clearProfile(QueryState.STALE, "Consulta desactualizada: sesión no vigente.");
            return false;
        }
    }

    private boolean refreshReminders() {
        if (!isAdministrator()) return false;
        try { remindersTable.getItems().setAll(assistant.listReminders(session, null)); return true; }
        catch (RuntimeException failure) {
            reviewedReference = null;
            remindersTable.getItems().clear(); showSafeFailure("No se pudo consultar el lote.", failure); return false;
        }
    }

    private void refreshAudit() {
        if (!isAdministrator()) return;
        try { auditTable.getItems().setAll(audit.list(session, LocalDate.now().minusDays(90), null, 100)); }
        catch (RuntimeException failure) { auditTable.getItems().clear(); showSafeFailure("No se pudo consultar la auditoría.", failure); }
    }

    private Customer selectedCustomer() {
        Customer selected = customerCombo.getValue();
        if (selected == null) messageLabel.setText("Seleccione un cliente.");
        return selected;
    }

    private String selectedCustomerId() {
        if (isAdministrator()) {
            Customer selected = selectedCustomer();
            return selected == null ? null : selected.getId();
        }
        CollectionRecommendation selected = recommendationsTable.getSelectionModel().getSelectedItem();
        if (selected == null) messageLabel.setText("Seleccione un cliente de la lista de alertas.");
        return selected == null ? null : selected.customerId();
    }

    private boolean isAdministrator() { return hasPermission(Permission.MANAGE_COLLECTION); }
    private boolean hasPermission(Permission permission) {
        if (recovery != null) recovery.validate();
        return authorization != null && session != null && authorization.hasPermission(session, permission);
    }

    private void showSafeFailure(String prefix, Throwable failure) {
        LOGGER.log(Level.WARNING, prefix + " Clase de error: " + failure.getClass().getSimpleName());
        messageLabel.setText(prefix + " Verifique los datos o la conexión y vuelva a consultar.");
    }

    private static String priorityLabel(CollectionRecommendation.Priority priority) {
        return switch (priority) {
            case HIGH -> "Alta";
            case MEDIUM -> "Media";
            case UPCOMING -> "Próximo seguimiento";
            case GENERAL -> "General";
        };
    }

    private static String reminderStatusLabel(CustomerCollectionReminder.Status status) {
        return switch (status) {
            case PENDING_REVIEW -> "Pendiente de revisión";
            case SENDING -> "Envío histórico en proceso (no es gestión manual)";
            case SENT -> "Entrega histórica aceptada (no es gestión manual)";
            case FAILED -> "Aviso histórico rechazado (no es gestión manual)";
            case RECONCILIATION_REQUIRED -> "Entrega histórica por conciliar (no es gestión manual)";
        };
    }

    private static ReadOnlyStringWrapper text(Object value) {
        return new ReadOnlyStringWrapper(value == null ? "" : value.toString());
    }
}
