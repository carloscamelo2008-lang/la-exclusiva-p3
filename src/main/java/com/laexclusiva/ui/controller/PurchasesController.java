package com.laexclusiva.ui.controller;

import com.laexclusiva.model.BeerProduct;
import com.laexclusiva.model.GoodsReceipt;
import com.laexclusiva.model.Permission;
import com.laexclusiva.model.PurchaseOrder;
import com.laexclusiva.model.PurchaseOrderLine;
import com.laexclusiva.model.Supplier;
import com.laexclusiva.model.UserSession;
import com.laexclusiva.service.AuthorizationService;
import com.laexclusiva.service.GoodsReceiptService;
import com.laexclusiva.service.GoodsReceiptService.IdempotencyConflictException;
import com.laexclusiva.service.GoodsReceiptService.ReceiptLineRequest;
import com.laexclusiva.service.ProductService;
import com.laexclusiva.service.PurchaseOrderService;
import com.laexclusiva.service.PurchaseOrderService.OrderLineRequest;
import com.laexclusiva.service.SupplierService;
import java.io.IOException;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Map;
import java.util.HashMap;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Function;
import javafx.beans.property.ReadOnlyObjectWrapper;
import javafx.fxml.FXML;
import javafx.fxml.FXMLLoader;
import javafx.scene.Parent;
import javafx.scene.control.Button;
import javafx.scene.control.Alert;
import javafx.scene.control.ButtonType;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Label;
import javafx.scene.control.TableColumn;
import javafx.scene.control.TableView;
import javafx.scene.control.TextField;
import javafx.scene.layout.Pane;
import javafx.util.StringConverter;

/** Presenta las operaciones de compras y conserva en la vista la intención de recepción pendiente. */
public final class PurchasesController {
    private static final String REFRESH_FAILED = " No se pudo actualizar la vista. Use el botón de actualización.";
    private static final DateTimeFormatter RECEIPT_DATE = DateTimeFormatter.ofPattern("dd/MM/uuuu HH:mm");
    private AuthorizationService authorization;

    @FXML private Pane supplierEditor, orderEditor, receiptEditor;
    @FXML private Label messageLabel, receiptMessageLabel, equivalenceLabel, selectedOrderLabel, receiptKeyLabel;
    @FXML private Button refreshButton, detailButton, refreshHistoryButton, receiveButton;
    @FXML private Button cancelOrderButton, verifyUncertainButton;
    @FXML private Label supplierInfoLabel, orderSummaryLabel, receiptSummaryLabel, uncertainCreationLabel;
    @FXML private Label receiptEvidenceLabel;
    @FXML private ComboBox<String> statusFilter;
    @FXML private TextField supplierName, supplierTaxId, supplierContact, orderBaskets, orderLoose, orderNotes;
    @FXML private TextField receiptBaskets, receiptLoose, receiptNotes;
    @FXML private ComboBox<Supplier> supplierCombo;
    @FXML private ComboBox<BeerProduct> productCombo;
    @FXML private TableView<Supplier> suppliersTable;
    @FXML private TableView<PurchaseOrder> ordersTable;
    @FXML private TableView<PurchaseOrderLine> orderLinesTable;
    @FXML private TableView<OrderLineRequest> draftOrderTable;
    @FXML private TableView<ReceiptLineRequest> draftReceiptTable;
    @FXML private TableView<GoodsReceipt> historyTable;
    @FXML private SupplierPayablesController supplierPayablesController;

    private SupplierService suppliers;
    private PurchaseOrderService orders;
    private GoodsReceiptService receipts;
    private ProductService products;
    private UserSession session;
    private Long selectedOrderId;
    private boolean orderOpen;
    private ReceiptIntent pending;
    private boolean overviewReady, detailReady, uncertainCreation;
    private boolean unfilteredOverviewReady;
    private com.laexclusiva.model.PurchaseOrderStatus selectedOrderStatus;
    private final Map<String, BeerProduct> catalog = new HashMap<>();
    private final Map<Long, Supplier> supplierNames = new HashMap<>();

    /** Vista y controlador asociados para conservar una recepción o pago incierto al navegar. */
    public record Loaded(Parent view, PurchasesController controller) { }
    // Punto de prueba local al paquete; la ruta productiva siempre abre el diálogo real.
    private java.util.function.BiPredicate<String, String> confirmation = this::showConfirmation;
    void setConfirmation(java.util.function.BiPredicate<String, String> confirmation) {
        this.confirmation = Objects.requireNonNull(confirmation);
    }

    private record ReceiptIntent(long orderId, String key, String notes, List<ReceiptLineRequest> lines, String summary) {}

    /**
     * Carga la vista e inyecta sus servicios en el hilo de JavaFX.
     * @return nodo configurado para montar en el contenedor de navegación
     * @throws IOException si no se puede cargar el FXML
     */
    public static Parent load(SupplierService supplierService, PurchaseOrderService purchaseOrderService,
                              GoodsReceiptService goodsReceiptService, ProductService productService,
                              UserSession session) throws IOException {
        throw new SecurityException("La vista de compras requiere el autorizador de la identidad activa.");
    }

    /** Carga la vista con el autorizador vigente compartido por la aplicación. */
    public static Parent load(SupplierService supplierService, PurchaseOrderService purchaseOrderService,
                              GoodsReceiptService goodsReceiptService, ProductService productService,
                              UserSession session, AuthorizationService authorization) throws IOException {
        return load(supplierService, purchaseOrderService, goodsReceiptService, productService, session,
                authorization, null);
    }

    /** Carga Compras con la sección opcional de obligaciones explícitas a proveedores. */
    public static Parent load(SupplierService supplierService, PurchaseOrderService purchaseOrderService,
                              GoodsReceiptService goodsReceiptService, ProductService productService,
                              UserSession session, AuthorizationService authorization,
                              com.laexclusiva.service.SupplierObligationService supplierObligations) throws IOException {
        return loadState(supplierService, purchaseOrderService, goodsReceiptService, productService,
                session, authorization, supplierObligations).view();
    }

    /** Carga vista y controlador para que la navegación conserve intenciones inciertas. */
    public static Loaded loadState(SupplierService supplierService, PurchaseOrderService purchaseOrderService,
                              GoodsReceiptService goodsReceiptService, ProductService productService,
                              UserSession session, AuthorizationService authorization,
                              com.laexclusiva.service.SupplierObligationService supplierObligations) throws IOException {
        FXMLLoader loader = new FXMLLoader(PurchasesController.class.getResource(
                "/com/laexclusiva/ui/fxml/purchases_view.fxml"));
        Parent view = loader.load();
        PurchasesController controller = loader.getController();
        controller.configure(supplierService, purchaseOrderService, goodsReceiptService, productService, session,
                authorization, supplierObligations);
        return new Loaded(view, controller);
    }

    /** Rechaza la configuración histórica que no suministra una autoridad de sesiones. */
    public void configure(SupplierService supplierService, PurchaseOrderService purchaseOrderService,
                          GoodsReceiptService goodsReceiptService, ProductService productService, UserSession session) {
        throw new SecurityException("La vista de compras requiere el autorizador de la identidad activa.");
    }

    /** Conecta la vista con servicios y autoridad compartidos y aplica los permisos actuales. */
    public void configure(SupplierService supplierService, PurchaseOrderService purchaseOrderService,
                          GoodsReceiptService goodsReceiptService, ProductService productService, UserSession session,
                          AuthorizationService authorization) {
        configure(supplierService, purchaseOrderService, goodsReceiptService, productService, session, authorization, null);
    }

    /** Conecta compras, recepción y cuentas por pagar bajo la misma sesión autorizada. */
    public void configure(SupplierService supplierService, PurchaseOrderService purchaseOrderService,
                          GoodsReceiptService goodsReceiptService, ProductService productService, UserSession session,
                          AuthorizationService authorization,
                          com.laexclusiva.service.SupplierObligationService supplierObligations) {
        if (authorization == null) throw new IllegalArgumentException("La autorización es obligatoria.");
        authorization.requireSessionAuthority();
        Objects.requireNonNull(session, "La sesión de compras es obligatoria.");
        authorization.currentPrincipal(session);
        suppliers = Objects.requireNonNull(supplierService);
        orders = Objects.requireNonNull(purchaseOrderService);
        receipts = Objects.requireNonNull(goodsReceiptService);
        products = Objects.requireNonNull(productService);
        this.session = session;
        this.authorization = authorization;
        updatePermissions();
        handleRefresh();
        supplierPayablesController.setConfirmation(confirmation);
        supplierPayablesController.configure(suppliers, orders, supplierObligations, session, authorization);
    }

    @FXML
    private void initialize() {
        column(suppliersTable, "Proveedor", 220, Supplier::name);
        column(suppliersTable, "Identificación tributaria", 230, Supplier::taxId);
        column(suppliersTable, "Contacto", 200, Supplier::contactInfo);
        column(suppliersTable, "Estado", 105, supplier -> supplier.active() ? "Activo" : "Inactivo");
        column(ordersTable, "Pedido", 85, PurchaseOrder::id);
        column(ordersTable, "Proveedor", 200, order -> supplierName(order.supplierId()));
        column(ordersTable, "Estado", 155, order -> statusLabel(order.status()));
        column(ordersTable, "Creado por", 145, PurchaseOrder::createdByUsername);
        column(ordersTable, "Notas", 240, PurchaseOrder::notes);
        column(orderLinesTable, "Línea", 75, PurchaseOrderLine::id);
        column(orderLinesTable, "Producto", 255, line -> productName(line.productId()));
        column(orderLinesTable, "u/canasta histórica", 155, PurchaseOrderLine::unitsPerBasketSnapshot);
        column(orderLinesTable, "Pedidas", 95, PurchaseOrderLine::orderedEquivalentUnits);
        column(orderLinesTable, "Recibidas", 95, PurchaseOrderLine::receivedEquivalentUnits);
        column(orderLinesTable, "Por recibir", 110, line -> selectedOrderStatus == com.laexclusiva.model.PurchaseOrderStatus.CANCELLED
                ? 0 : line.pendingEquivalentUnits());
        column(orderLinesTable, "No recibidas (canceladas)", 200, line -> selectedOrderStatus == com.laexclusiva.model.PurchaseOrderStatus.CANCELLED
                ? line.pendingEquivalentUnits() : 0);
        column(draftOrderTable, "Producto", 255, line -> productName(line.productId()));
        column(draftOrderTable, "Canastas", 115, OrderLineRequest::baskets);
        column(draftOrderTable, "Sueltas", 115, OrderLineRequest::looseUnits);
        column(draftOrderTable, "Unidades", 100, this::orderUnits);
        column(draftReceiptTable, "Línea", 95, ReceiptLineRequest::purchaseOrderLineId);
        column(draftReceiptTable, "Canastas", 115, ReceiptLineRequest::baskets);
        column(draftReceiptTable, "Sueltas", 115, ReceiptLineRequest::looseUnits);
        column(historyTable, "Recepción", 90, GoodsReceipt::id);
        column(historyTable, "Fecha y hora", 150, receipt -> RECEIPT_DATE.format(receipt.receivedAt()));
        column(historyTable, "Usuario", 125, GoodsReceipt::receivedByUsername);
        column(historyTable, "Unidades", 95, receipt -> receipt.lines().stream()
                .mapToLong(line -> line.receivedEquivalentUnits()).sum());
        column(historyTable, "Clave de operación", 265, GoodsReceipt::idempotencyKey);
        column(historyTable, "Notas", 220, GoodsReceipt::notes);
        column(draftReceiptTable, "Producto", 255, line -> orderLinesTable.getItems().stream()
                .filter(v -> v.id() == line.purchaseOrderLineId()).findFirst()
                .map(v -> productName(v.productId())).orElse("Línea " + line.purchaseOrderLineId()));
        statusFilter.getItems().setAll("Todos", "Pendiente", "Recepción parcial", "Recibido", "Cancelado");
        statusFilter.setValue("Todos");
        statusFilter.valueProperty().addListener((o, before, after) -> { if (authorization != null) handleRefresh(); });
        supplierCombo.valueProperty().addListener((o, before, after) -> refreshSummaries());
        orderNotes.textProperty().addListener((o, before, after) -> refreshSummaries());
        receiptNotes.textProperty().addListener((o, before, after) -> refreshSummaries());
        draftOrderTable.getItems().addListener((javafx.collections.ListChangeListener<OrderLineRequest>) c -> refreshSummaries());
        draftReceiptTable.getItems().addListener((javafx.collections.ListChangeListener<ReceiptLineRequest>) c -> refreshSummaries());
        draftOrderTable.getSelectionModel().selectedItemProperty().addListener((o, before, line) -> {
            if (line != null) {
                productCombo.setValue(catalog.get(line.productId()));
                orderBaskets.setText(Integer.toString(line.baskets())); orderLoose.setText(Integer.toString(line.looseUnits()));
            }
        });
        suppliersTable.getSelectionModel().selectedItemProperty().addListener((o, before, supplier) -> {
            if (supplier != null) { supplierName.setText(supplier.name()); supplierTaxId.setText(supplier.taxId()); supplierContact.setText(supplier.contactInfo()); }
        });
        supplierCombo.setConverter(new StringConverter<>() {
            @Override public String toString(Supplier supplier) {
                return supplier == null ? "" : supplier.name();
            }
            @Override public Supplier fromString(String text) {
                throw new UnsupportedOperationException("Seleccione un proveedor del catálogo.");
            }
        });
        productCombo.valueProperty().addListener((property, oldValue, value) -> showEquivalentUnits());
        orderBaskets.textProperty().addListener((property, oldValue, value) -> showEquivalentUnits());
        orderLoose.textProperty().addListener((property, oldValue, value) -> showEquivalentUnits());
        for (Label message : new Label[]{messageLabel, receiptMessageLabel, uncertainCreationLabel, receiptEvidenceLabel}) {
            message.visibleProperty().bind(message.textProperty().isNotEmpty());
            message.managedProperty().bind(message.visibleProperty());
        }
        for (TableView<?> table : new TableView<?>[]{suppliersTable, ordersTable, orderLinesTable, draftOrderTable, draftReceiptTable, historyTable}) {
            table.setPlaceholder(new Label("Sin registros para esta selección."));
        }
        updatePermissions();
    }

    @FXML
    private void handleRefresh() {
        if (allow(Permission.VIEW_INVENTORY, messageLabel)) {
            read(messageLabel, "Compras actualizadas.", () -> {
                refreshOverview();
                if (selectedOrderId != null) refreshOrderDetail();
            });
        }
    }

    @FXML
    private void handleCreateSupplier() {
        write(messageLabel, "Proveedor registrado.", () -> {
            suppliers.create(session, supplierName.getText(), optional(supplierTaxId), optional(supplierContact));
            supplierName.clear();
            supplierTaxId.clear();
            supplierContact.clear();
        }, this::refreshOverview);
    }

    @FXML private void handleUpdateSupplier() {
        write(messageLabel, "Proveedor actualizado.", () -> {
            Supplier supplier = selected(suppliersTable, "Seleccione el proveedor que desea editar.");
            suppliers.update(session, supplier.id(), supplierName.getText(), optional(supplierTaxId), optional(supplierContact));
        }, this::refreshOverview);
    }

    @FXML private void handleNewSupplier() {
        suppliersTable.getSelectionModel().clearSelection(); supplierName.clear(); supplierTaxId.clear(); supplierContact.clear();
    }

    @FXML
    private void handleToggleSupplier() {
        write(messageLabel, "Estado del proveedor actualizado.", () -> {
            Supplier supplier = selected(suppliersTable, "Seleccione un proveedor.");
            suppliers.setActive(session, supplier.id(), !supplier.active());
        }, this::refreshOverview);
    }

    @FXML
    private void handleAddOrderLine() {
        if (!allow(Permission.MANAGE_INVENTORY_ENTRIES, messageLabel)) return;
        try {
            BeerProduct product = productCombo.getValue();
            if (product == null) throw new IllegalArgumentException("Seleccione un producto.");
            int baskets = quantity(orderBaskets);
            int loose = quantity(orderLoose);
            if (product.equivalentUnits(baskets, loose) <= 0) {
                throw new IllegalArgumentException("Introduzca al menos una unidad.");
            }
            draftOrderTable.getItems().add(new OrderLineRequest(product.getId(), baskets, loose));
            orderBaskets.clear();
            orderLoose.clear();
            messageLabel.setText("");
        } catch (IllegalArgumentException error) {
            messageLabel.setText(error.getMessage());
        }
    }

    @FXML
    private void handleRemoveOrderLine() {
        if (allow(Permission.MANAGE_INVENTORY_ENTRIES, messageLabel)) {
            draftOrderTable.getItems().remove(draftOrderTable.getSelectionModel().getSelectedItem());
        }
    }

    @FXML private void handleUpdateOrderLine() {
        if (!allow(Permission.MANAGE_INVENTORY_ENTRIES, messageLabel) || !overviewReady || uncertainCreation || pending != null) return;
        try {
            int index = draftOrderTable.getSelectionModel().getSelectedIndex();
            if (index < 0) throw new IllegalArgumentException("Seleccione una línea del borrador.");
            BeerProduct product = productCombo.getValue();
            if (product == null) throw new IllegalArgumentException("Seleccione un producto.");
            int baskets = quantity(orderBaskets), loose = quantity(orderLoose);
            if (product.equivalentUnits(baskets, loose) <= 0) throw new IllegalArgumentException("Introduzca al menos una unidad.");
            draftOrderTable.getItems().set(index, new OrderLineRequest(product.getId(), baskets, loose));
            draftOrderTable.getSelectionModel().select(index);
        } catch (IllegalArgumentException error) { messageLabel.setText(error.getMessage()); }
    }

    @FXML
    private void handleCreateOrder() {
        if (!allow(Permission.MANAGE_INVENTORY_ENTRIES, messageLabel) || !overviewReady || uncertainCreation || pending != null) return;
        if (supplierCombo.getValue() == null || draftOrderTable.getItems().isEmpty()) {
            messageLabel.setText("Seleccione un proveedor activo y añada productos."); return;
        }
        if (draftOrderTable.getItems().stream().anyMatch(line -> orderUnits(line) == null)) {
            messageLabel.setText("Revise los productos y cantidades del borrador con el catálogo actual."); return;
        }
        if (!confirmation.test("Emitir pedido", orderSummaryLabel.getText())) return;
        write(messageLabel, "Pedido creado. Las existencias se actualizarán al recibirlo.", () -> {
            Supplier supplier = supplierCombo.getValue();
            if (supplier == null) throw new IllegalArgumentException("Seleccione un proveedor activo.");
            orders.create(session, supplier.id(), optional(orderNotes), List.copyOf(draftOrderTable.getItems()));
            draftOrderTable.getItems().clear();
            orderNotes.clear();
        }, this::refreshOverview);
    }

    @FXML
    private void handleLoadOrder() {
        if (pending != null) { receiptMessageLabel.setText(retryMessage()); return; }
        if (!allow(Permission.VIEW_INVENTORY, receiptMessageLabel)) return;
        PurchaseOrder order = ordersTable.getSelectionModel().getSelectedItem();
        if (order == null) {
            receiptMessageLabel.setText("Seleccione un pedido.");
            return;
        }
        if (!Objects.equals(selectedOrderId, order.id()) && pending == null) clearReceiptDraft();
        detailReady = false;
        if (!Objects.equals(selectedOrderId, order.id())) {
            orderOpen = false;
            orderLinesTable.getItems().clear();
            historyTable.getItems().clear();
            updatePermissions();
        }
        selectedOrderId = order.id();
        selectedOrderLabel.setText("Pedido " + selectedOrderId);
        read(receiptMessageLabel, pending == null ? "Detalle e historial actualizados." : retryMessage(),
                this::refreshOrderDetail);
    }

    @FXML
    private void handleAddReceiptLine() {
        if (!allow(Permission.MANAGE_INVENTORY_ENTRIES, receiptMessageLabel) || pending != null || !orderOpen) return;
        try {
            PurchaseOrderLine line = selected(orderLinesTable, "Seleccione una línea del pedido.");
            ReceiptLineRequest entry = new ReceiptLineRequest(line.id(), quantity(receiptBaskets), quantity(receiptLoose));
            int units = PurchaseOrderLine.equivalentUnits(entry.baskets(), entry.looseUnits(), line.unitsPerBasketSnapshot());
            if (units > line.pendingEquivalentUnits()) throw new IllegalArgumentException("La cantidad recibida supera el saldo pendiente.");
            draftReceiptTable.getItems().removeIf(item -> item.purchaseOrderLineId() == line.id());
            draftReceiptTable.getItems().add(entry);
            receiptBaskets.clear();
            receiptLoose.clear();
            receiptMessageLabel.setText("");
        } catch (IllegalArgumentException error) {
            receiptMessageLabel.setText(error.getMessage());
        }
    }

    @FXML
    private void handleRemoveReceiptLine() {
        if (allow(Permission.MANAGE_INVENTORY_ENTRIES, receiptMessageLabel) && pending == null) {
            draftReceiptTable.getItems().remove(draftReceiptTable.getSelectionModel().getSelectedItem());
        }
    }

    @FXML
    private void handleReceive() {
        if (!allow(Permission.MANAGE_INVENTORY_ENTRIES, receiptMessageLabel)) return;
        if (pending == null) {
            if (!overviewReady || !detailReady || uncertainCreation || !orderOpen || draftReceiptTable.getItems().isEmpty()) {
                receiptMessageLabel.setText("Seleccione un pedido abierto y añada cantidades a recibir.");
                return;
            }
            if (!confirmation.test("Confirmar recepción", receiptSummaryLabel.getText())) return;
            // El diálogo puede mantener un bucle de eventos: revalidar antes de capturar y enviar.
            if (!allow(Permission.MANAGE_INVENTORY_ENTRIES, receiptMessageLabel)) return;
            pending = new ReceiptIntent(selectedOrderId, UUID.randomUUID().toString(), optional(receiptNotes),
                    List.copyOf(draftReceiptTable.getItems()), receiptSummaryLabel.getText());
        }
        try {
            receipts.receive(session, pending.orderId(), pending.key(), pending.notes(), pending.lines());
        } catch (SecurityException denied) {
            receiptMessageLabel.setText("La sesión no tiene permiso para registrar recepciones.");
            updatePermissions();
            return;
        } catch (IdempotencyConflictException | IllegalArgumentException rejected) {
            pending = null;
            receiptMessageLabel.setText("Recepción rechazada. " + rejected.getMessage());
            updatePermissions();
            return;
        } catch (RuntimeException uncertain) {
            receiptMessageLabel.setText(retryMessage());
            updatePermissions();
            return;
        }
        pending = null;
        orderOpen = false;
        clearReceiptDraft();
        updatePermissions();
        afterWrite(receiptMessageLabel, "Recepción confirmada. Existencias actualizadas.", () -> {
            refreshOverview();
            refreshOrderDetail();
        });
    }

    @FXML private void handleCancelOrder() {
        if (!allow(Permission.MANAGE_INVENTORY_ENTRIES, receiptMessageLabel) || !overviewReady || !detailReady || !orderOpen || pending != null || uncertainCreation) return;
        long id = selectedOrderId;
        if (!confirmation.test("Cancelar pedido " + id, "Se cancela únicamente lo pendiente. Se conserva toda la mercancía recibida y no se revierte inventario.")) return;
        write(receiptMessageLabel, "Pedido cancelado. Se conserva lo recibido.", () -> orders.cancel(session, id), () -> {
            clearReceiptDraft(); refreshOverview(); refreshOrderDetail();
        });
    }

    @FXML private void handleVerifyUncertain() {
        if (!allow(Permission.MANAGE_INVENTORY_ENTRIES, messageLabel) || !overviewReady || !unfilteredOverviewReady) return;
        if (!confirmation.test("Verificación manual", "¿Consultó Todos los pedidos y comprobó el resultado antes de repetir? No hay garantía idempotente para crear pedidos o proveedores.")) return;
        if (!allow(Permission.MANAGE_INVENTORY_ENTRIES, messageLabel) || !overviewReady || !unfilteredOverviewReady) return;
        uncertainCreation = false; updatePermissions();
        messageLabel.setText("Verificación reconocida. No se envió ninguna escritura. Revise el borrador antes de emitir.");
    }

    @FXML
    private void handleRefreshHistory() {
        if (allow(Permission.VIEW_INVENTORY, receiptMessageLabel)) {
            read(receiptMessageLabel, pending == null ? "Historial actualizado." : retryMessage(), this::refreshHistory);
        }
    }

    private String retryMessage() {
        return "Resultado incierto de la recepción del pedido " + pending.orderId()
                + ". Use Reintentar recepción para conservar la misma clave y las mismas cantidades.";
    }

    private void refreshOverview() {
        var allSuppliers = suppliers.findAll(session);
        var activeSuppliers = suppliers.findActive(session);
        var productList = products.listAll();
        var filter = statusFilter.getValue();
        var status = java.util.Arrays.stream(com.laexclusiva.model.PurchaseOrderStatus.values())
                .filter(value -> statusLabel(value).equals(filter)).findFirst();
        var allOrders = status.isPresent() ? orders.findByStatus(session, status.get()) : orders.findAll(session);
        catalog.clear(); productList.forEach(p -> catalog.put(p.getId(), p));
        supplierNames.clear(); allSuppliers.forEach(s -> supplierNames.put(s.id(), s));
        Supplier chosen = supplierCombo.getValue();
        BeerProduct product = productCombo.getValue();
        suppliersTable.getItems().setAll(allSuppliers);
        supplierCombo.getItems().setAll(activeSuppliers);
        if (chosen != null) {
            activeSuppliers.stream().filter(value -> value.id().equals(chosen.id())).findFirst()
                    .ifPresentOrElse(supplierCombo::setValue, () -> supplierCombo.setValue(null));
        }
        productCombo.getItems().setAll(productList);
        if (product != null) {
            productList.stream().filter(value -> value.getId().equals(product.getId())).findFirst()
                    .ifPresentOrElse(productCombo::setValue, () -> productCombo.setValue(null));
        }
        ordersTable.getItems().setAll(allOrders);
        allOrders.stream().filter(order -> order.id().equals(selectedOrderId)).findFirst()
                .ifPresent(order -> ordersTable.getSelectionModel().select(order));
        overviewReady = true;
        unfilteredOverviewReady = status.isEmpty();
        ordersTable.refresh(); draftOrderTable.refresh(); refreshSummaries(); updatePermissions();
    }

    private void refreshOrderDetail() {
        var details = orders.findById(session, selectedOrderId)
                .orElseThrow(() -> new IllegalArgumentException("El pedido no existe."));
        selectedOrderStatus = details.order().status();
        orderLinesTable.getItems().setAll(details.lines());
        orderOpen = switch (details.order().status()) {
            case PENDING, PARTIAL -> true;
            case COMPLETED, CANCELLED -> false;
        };
        selectedOrderLabel.setText("Pedido " + selectedOrderId + " · " + statusLabel(details.order().status())
                + (selectedOrderStatus == com.laexclusiva.model.PurchaseOrderStatus.CANCELLED
                    ? "\nLas unidades no recibidas quedaron canceladas; no están pendientes de recepción." : ""));
        orderLinesTable.refresh();
        refreshHistory();
        detailReady = true;
        refreshSummaries(); updatePermissions();
    }

    private void refreshHistory() {
        if (selectedOrderId != null) {
            historyTable.getItems().setAll(receipts.findByPurchaseOrderId(session, selectedOrderId));
            refreshSummaries();
        }
    }

    private void clearReceiptDraft() {
        draftReceiptTable.getItems().clear();
        receiptBaskets.clear();
        receiptLoose.clear();
        receiptNotes.clear();
    }

    private void showEquivalentUnits() {
        BeerProduct product = productCombo.getValue();
        if (product == null) {
            equivalenceLabel.setText("");
            return;
        }
        String capacity = product.getUnitsPerBasket() + " unidades por canasta";
        try {
            int total = product.equivalentUnits(quantity(orderBaskets), quantity(orderLoose));
            equivalenceLabel.setText(capacity + " · " + total + " unidades equivalentes");
        } catch (IllegalArgumentException invalid) {
            equivalenceLabel.setText(capacity + " · cantidades inválidas");
        }
    }

    private void updatePermissions() {
        boolean configured = authorization != null && authorization.hasSessionAuthority() && session != null;
        boolean read = configured && authorization.hasPermission(session, Permission.VIEW_INVENTORY);
        boolean write = configured && authorization.hasPermission(session, Permission.MANAGE_INVENTORY_ENTRIES);
        refreshButton.setDisable(!read);
        detailButton.setDisable(!read || pending != null);
        refreshHistoryButton.setDisable(!read || selectedOrderId == null);
        supplierEditor.setDisable(!write || !overviewReady || uncertainCreation || pending != null);
        orderEditor.setDisable(!write || !overviewReady || uncertainCreation || pending != null);
        receiptEditor.setDisable(!write || !overviewReady || !detailReady || !orderOpen || pending != null || uncertainCreation);
        receiveButton.setDisable(!write || (pending == null && (!overviewReady || !detailReady || !orderOpen || uncertainCreation)));
        cancelOrderButton.setDisable(!write || !overviewReady || !detailReady || !orderOpen || pending != null || uncertainCreation);
        verifyUncertainButton.setDisable(!write || !overviewReady || !unfilteredOverviewReady || !uncertainCreation);
        verifyUncertainButton.setVisible(uncertainCreation); verifyUncertainButton.setManaged(uncertainCreation);
        uncertainCreationLabel.setText(uncertainCreation ? "Resultado incierto sin clave de operación. Consulte con el filtro Todos y verifique antes de permitir repetir." : "");
        receiveButton.setText(pending == null ? "Confirmar recepción" : "Reintentar recepción");
        receiptKeyLabel.setText(pending == null ? "" : "Clave conservada: " + pending.key());
        refreshSummaries();
    }

    private boolean allow(Permission permission, Label target) {
        if (authorization != null && authorization.hasSessionAuthority() && session != null
                && authorization.hasPermission(session, permission)) return true;
        updatePermissions();
        target.setText("La sesión no tiene permiso para esta operación.");
        return false;
    }

    private void write(Label target, String success, Runnable operation, Runnable refresh) {
        if (!allow(Permission.MANAGE_INVENTORY_ENTRIES, target)) return;
        if (!overviewReady || uncertainCreation || pending != null) {
            target.setText("Actualice y verifique los datos antes de iniciar otra escritura."); return;
        }
        try {
            operation.run();
        } catch (IllegalArgumentException | SecurityException rejected) {
            target.setText("Operación rechazada. " + UiErrorMessages.safeMessage(rejected));
            return;
        } catch (RuntimeException uncertain) {
            uncertainCreation = true; overviewReady = false; unfilteredOverviewReady = false; updatePermissions();
            target.setText("Resultado incierto. Actualice la vista y compruebe el registro antes de repetir.");
            return;
        }
        afterWrite(target, success, refresh);
    }

    private void afterWrite(Label target, String success, Runnable refresh) {
        try {
            refresh.run();
            target.setText(success);
        } catch (RuntimeException error) {
            invalidateQueries();
            target.setText(success + REFRESH_FAILED);
        }
    }

    private void read(Label target, String success, Runnable operation) {
        try {
            operation.run();
            target.setText(success);
        } catch (RuntimeException error) {
            invalidateQueries();
            target.setText((success.startsWith("Resultado incierto") ? success + " " : "")
                    + "No se pudo actualizar la vista. Vuelva a consultar.");
        }
    }

    private void invalidateQueries() {
        overviewReady = false; detailReady = false; orderOpen = false;
        unfilteredOverviewReady = false; selectedOrderStatus = null;
        suppliersTable.getItems().clear(); supplierCombo.getItems().clear(); productCombo.getItems().clear();
        ordersTable.getItems().clear(); orderLinesTable.getItems().clear(); historyTable.getItems().clear();
        catalog.clear(); supplierNames.clear();
        selectedOrderLabel.setText("Consulta no disponible. Actualice antes de iniciar otra operación.");
        updatePermissions();
    }

    private String productName(String id) {
        BeerProduct p = catalog.get(id); return p == null ? id + " (catálogo no disponible)" : p.getName() + " " + p.getVolumeMl() + " ml";
    }
    private String supplierName(long id) { Supplier s = supplierNames.get(id); return s == null ? "Proveedor " + id : s.name() + " · " + id; }
    private Integer orderUnits(OrderLineRequest line) {
        BeerProduct p = catalog.get(line.productId());
        try { return p == null ? null : p.equivalentUnits(line.baskets(), line.looseUnits()); }
        catch (IllegalArgumentException invalid) { return null; }
    }
    private void refreshSummaries() {
        boolean recorded = pending != null && historyTable.getItems().stream()
                .anyMatch(r -> r.purchaseOrderId() == pending.orderId() && r.idempotencyKey().equals(pending.key()));
        receiptEvidenceLabel.setText(recorded
                ? "El historial contiene una recepción con esta clave. El intento sigue incierto: use Reintentar recepción para recuperar la confirmación con la misma referencia, sin crear otra recepción."
                : "");
        Supplier supplier = supplierCombo.getValue();
        supplierInfoLabel.setText(supplier == null ? "Seleccione un proveedor activo para el pedido."
                : supplier.name() + " · ID " + supplier.id() + "\nIdentificación: " + Objects.toString(supplier.taxId(), "No registrada")
                + " · Contacto: " + Objects.toString(supplier.contactInfo(), "No registrado"));
        orderSummaryLabel.setText("Proveedor: " + (supplier == null ? "Sin seleccionar" : supplier.name())
                + "\n" + draftOrderTable.getItems().stream().map(l -> productName(l.productId()) + ": " + l.baskets() + " canastas + "
                        + l.looseUnits() + " sueltas" + (overviewReady && orderUnits(l) != null ? " = " + orderUnits(l) + " unidades" : " (actualice y revise el catálogo)"))
                        .collect(java.util.stream.Collectors.joining("\n"))
                + "\nNotas: " + Objects.toString(optional(orderNotes), "Sin notas") + "\nEmitir no aumenta existencias. No se registran costos ni pagos."
                + (uncertainCreation ? "\nResultado incierto: consulte y verifique antes de repetir." : ""));
        receiptSummaryLabel.setText(pending != null ? "Recuperación del intento original\n" + pending.summary()
                : "Recepción del pedido " + Objects.toString(selectedOrderId, "sin seleccionar") + "\n"
                + draftReceiptTable.getItems().stream().map(l -> orderLinesTable.getItems().stream()
                    .filter(v -> v.id() == l.purchaseOrderLineId()).findFirst().map(v -> productName(v.productId()) + ": "
                        + l.baskets() + " canastas + " + l.looseUnits() + " sueltas = "
                        + PurchaseOrderLine.equivalentUnits(l.baskets(), l.looseUnits(), v.unitsPerBasketSnapshot())
                        + " unidades (" + v.unitsPerBasketSnapshot() + " u/canasta histórica)")
                    .orElse("Línea " + l.purchaseOrderLineId() + " · actualice el detalle"))
                    .collect(java.util.stream.Collectors.joining("\n"))
                + "\nNotas: " + Objects.toString(optional(receiptNotes), "Sin notas"));
    }
    private boolean showConfirmation(String title, String summary) {
        Alert dialog = new Alert(Alert.AlertType.CONFIRMATION, "", ButtonType.OK, ButtonType.CANCEL);
        dialog.setTitle(title); dialog.setHeaderText(title);
        if (messageLabel.getScene() != null) dialog.initOwner(messageLabel.getScene().getWindow());
        Label text = new Label(summary); text.setWrapText(true); text.setMinWidth(0); text.setMaxWidth(Double.MAX_VALUE);
        javafx.scene.control.ScrollPane scroll = new javafx.scene.control.ScrollPane(text);
        scroll.setFitToWidth(true); scroll.setPrefViewportHeight(230); scroll.setMinWidth(0);
        dialog.getDialogPane().setContent(scroll);
        dialog.getDialogPane().getStylesheets().add(getClass().getResource("/com/laexclusiva/ui/css/theme.css").toExternalForm());
        dialog.getDialogPane().setPrefWidth(460); dialog.getDialogPane().setMinWidth(0);
        dialog.getDialogPane().setMaxHeight(500);
        return dialog.showAndWait().filter(ButtonType.OK::equals).isPresent();
    }

    private static int quantity(TextField field) {
        String text = field.getText().strip();
        try {
            int value = text.isEmpty() ? 0 : Integer.parseInt(text);
            if (value >= 0) return value;
        } catch (NumberFormatException invalid) {
            // El mismo mensaje cubre formatos inválidos y cantidades fuera del rango de int.
        }
        throw new IllegalArgumentException("Introduzca cantidades enteras no negativas.");
    }

    private static String optional(TextField field) {
        return field.getText().isBlank() ? null : field.getText();
    }

    /** Etiquetas de presentación; los estados y sus transiciones permanecen intactos. */
    private static String statusLabel(com.laexclusiva.model.PurchaseOrderStatus status) {
        return switch (status) {
            case PENDING -> "Pendiente";
            case PARTIAL -> "Recepción parcial";
            case COMPLETED -> "Recibido";
            case CANCELLED -> "Cancelado";
        };
    }

    private static <T> T selected(TableView<T> table, String message) {
        T item = table.getSelectionModel().getSelectedItem();
        if (item == null) throw new IllegalArgumentException(message);
        return item;
    }

    private static <T, V> void column(TableView<T> table, String title, double width, Function<T, V> value) {
        TableColumn<T, V> column = new TableColumn<>(title);
        column.setPrefWidth(width);
        column.setCellValueFactory(cell -> new ReadOnlyObjectWrapper<>(value.apply(cell.getValue())));
        table.getColumns().add(column);
    }
}
