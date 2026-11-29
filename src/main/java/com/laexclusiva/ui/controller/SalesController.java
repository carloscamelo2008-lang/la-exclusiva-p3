package com.laexclusiva.ui.controller;

import com.laexclusiva.model.BeerProduct;
import com.laexclusiva.model.Customer;
import com.laexclusiva.model.InsufficientStockException;
import com.laexclusiva.model.Sale;
import com.laexclusiva.model.SaleLine;
import com.laexclusiva.model.SalePresentation;
import com.laexclusiva.model.Seller;
import com.laexclusiva.model.Permission;
import com.laexclusiva.model.StockRequest;
import com.laexclusiva.model.UserSession;
import com.laexclusiva.model.UserRole;
import com.laexclusiva.service.AuthorizationService;
import com.laexclusiva.service.CustomerService;
import com.laexclusiva.service.InventoryService;
import com.laexclusiva.service.ProductService;
import com.laexclusiva.service.SalesWorkflow;
import com.laexclusiva.service.SaleRequestFingerprint;
import com.laexclusiva.service.SellerService;
import com.laexclusiva.service.ProductImageStore;
import java.math.BigDecimal;
import java.text.NumberFormat;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import javafx.beans.property.ReadOnlyObjectWrapper;
import javafx.beans.property.ReadOnlyStringWrapper;
import javafx.fxml.FXML;
import javafx.scene.control.ComboBox;
import com.laexclusiva.model.PaymentMethod;
import javafx.scene.control.Label;
import javafx.scene.control.TableColumn;
import javafx.scene.control.TableView;
import javafx.scene.control.TextField;
import javafx.scene.image.ImageView;
import javafx.util.StringConverter;

/** Pantalla JavaFX para registrar ventas y consultar el historial guardado. */
public class SalesController {
    @FXML private ComboBox<BeerProduct> productCombo;
    @FXML private ImageView productImagePreview;
    @FXML private Label productImageStatus;
    @FXML private javafx.scene.control.Button enlargeProductImageButton;
    @FXML private ComboBox<SalePresentation> presentationCombo;
    @FXML private TextField quantityField;
    @FXML private ComboBox<Seller> sellerCombo;
    @FXML private javafx.scene.layout.VBox sellerSelectionPane;
    @FXML private Label authenticatedUserLabel;
    @FXML private Label authenticatedRoleLabel;
    @FXML private Label assignedSellerLabel;
    @FXML private Label sellerNoticeLabel;
    @FXML private ComboBox<Customer> customerCombo;
    @FXML private TextField initialPaymentField;
    @FXML private ComboBox<PaymentMethod> initialPaymentMethodCombo;
    @FXML private TableView<CartLine> cartTable;
    @FXML private TableColumn<CartLine, String> cartProductColumn;
    @FXML private TableColumn<CartLine, String> cartPresentationColumn;
    @FXML private TableColumn<CartLine, Integer> cartQuantityColumn;
    @FXML private TableColumn<CartLine, BigDecimal> cartPriceColumn;
    @FXML private TableColumn<CartLine, BigDecimal> cartSubtotalColumn;
    @FXML private TableView<Sale> historyTable;
    @FXML private TableColumn<Sale, String> historyIdColumn;
    @FXML private TableColumn<Sale, String> historyCustomerColumn;
    @FXML private TableColumn<Sale, BigDecimal> historyTotalColumn;
    @FXML private TableColumn<Sale, BigDecimal> historyBalanceColumn;
    @FXML private Label totalLabel;
    @FXML private javafx.scene.control.Button registerSaleButton;
    @FXML private Label initialPaymentSummaryLabel;
    @FXML private Label creditBalanceSummaryLabel;
    @FXML private Label customerSummaryLabel;
    @FXML private Label paymentMethodSummaryLabel;
    @FXML private Label confirmationNoticeLabel;
    @FXML private Label messageLabel;
    @FXML private Label saleOperationKeyLabel;

    private ProductService products;
    private InventoryService inventory;
    private CustomerService customers;
    private SellerService sellers;
    private SalesWorkflow sales;
    private UserSession session;
    private String saleOperationKey = UUID.randomUUID().toString();
    private String uncertainSaleFingerprint;
    private AuthorizationService authorizationService;
    private ProductImageStore productImageStore = ProductImageStore.fromEnvironment();

    private ProductPhotoSupport.Loader photoLoader = new ProductPhotoSupport.AsyncLoader(productImageStore);
    private ProductPhotoSupport.Presenter photoPresenter;

    /** Inyecta la autoridad actual compartida con el servicio que procesa las ventas. */
    public void setAuthorizationService(AuthorizationService authorizationService) {
        if (authorizationService == null) throw new IllegalArgumentException("La autorización es obligatoria.");
        authorizationService.requireSessionAuthority();
        this.authorizationService = authorizationService;
    }

    @FXML
    private void initialize() {
        photoPresenter = new ProductPhotoSupport.Presenter(productImagePreview, productImageStatus,
                enlargeProductImageButton, photoLoader, false);
        presentationCombo.getItems().setAll(SalePresentation.UNIT,
                SalePresentation.HALF_BASKET, SalePresentation.FULL_BASKET);
        presentationCombo.setConverter(converter(SalesController::presentationName));
        presentationCombo.setValue(SalePresentation.UNIT);
        quantityField.setText("1");
        initialPaymentField.setText("0");
        initialPaymentMethodCombo.getItems().setAll(PaymentMethod.values());
        initialPaymentMethodCombo.setValue(PaymentMethod.EFECTIVO);
        refreshSaleOperationKeyLabel();
        productCombo.setConverter(converter(BeerProduct::toString));
        productCombo.valueProperty().addListener((observable, previous, selected) -> {
            showProductImage(selected);
            productCombo.setTooltip(selected == null ? null : new javafx.scene.control.Tooltip(
                    selected + " · ID: " + selected.getId()));
        });
        sellerCombo.setConverter(converter(Seller::getName));
        customerCombo.setConverter(converter(Customer::getName));
        cartProductColumn.setCellValueFactory(cell -> new ReadOnlyStringWrapper(cell.getValue().product().getName()));
        cartPresentationColumn.setCellValueFactory(cell -> new ReadOnlyStringWrapper(
                presentationName(cell.getValue().request().presentation())));
        cartQuantityColumn.setCellValueFactory(cell -> new ReadOnlyObjectWrapper<>(cell.getValue().request().quantity()));
        cartPriceColumn.setCellValueFactory(cell -> new ReadOnlyObjectWrapper<>(cell.getValue().line().getUnitPrice()));
        cartSubtotalColumn.setCellValueFactory(cell -> new ReadOnlyObjectWrapper<>(cell.getValue().line().getSubtotal()));
        historyIdColumn.setCellValueFactory(cell -> new ReadOnlyStringWrapper(cell.getValue().getId()));
        historyCustomerColumn.setCellValueFactory(cell -> new ReadOnlyStringWrapper(
                cell.getValue().getCustomer() == null ? "Contado" : cell.getValue().getCustomer().getName()));
        historyTotalColumn.setCellValueFactory(cell -> new ReadOnlyObjectWrapper<>(cell.getValue().calculateTotal()));
        historyBalanceColumn.setCellValueFactory(cell -> new ReadOnlyObjectWrapper<>(cell.getValue().calculateBalance()));
        cartTable.getItems().addListener((javafx.collections.ListChangeListener<CartLine>) change -> refreshTotal());
        initialPaymentField.textProperty().addListener((observable, previous, current) -> refreshConfirmation());
        customerCombo.valueProperty().addListener((observable, previous, current) -> refreshConfirmation());
        initialPaymentMethodCombo.valueProperty().addListener((observable, previous, current) -> refreshConfirmation());
        sellerCombo.valueProperty().addListener((observable, previous, current) -> refreshConfirmation());
        registerSaleButton.focusedProperty().addListener((observable, previous, focused) -> {
            if (focused) refreshConfirmation();
        });
        registerSaleButton.setDisable(true);
    }

    private void showProductImage(BeerProduct product) {
        photoPresenter.show(product);
    }

    @FXML
    private void handleEnlargeProductImage() {
        try {
            requirePermission(Permission.VIEW_CATALOG, "No tiene permiso para consultar el catálogo.");
            photoPresenter.enlarge(productImagePreview.getScene() == null ? null : productImagePreview.getScene().getWindow());
        } catch (RuntimeException denied) {
            messageLabel.setText("No se pudo abrir la fotografía. Compruebe su sesión.");
        }
    }
    /** Sustituye el almacén local por uno aislado en pruebas JavaFX. */
    void setProductImageStore(ProductImageStore store) {
        if (store == null) throw new IllegalArgumentException("El almacén de imágenes es obligatorio.");
        this.productImageStore = store;
        photoLoader = new ProductPhotoSupport.AsyncLoader(store);
        photoPresenter.setLoader(photoLoader);
    }

    /**
     * Carga servicios, catálogo, clientes, vendedores y sesión autenticada. La sesión es la fuente
     * de permisos y de la asignación de vendedor; el controlador vuelve a comprobarla al registrar.
     *
     * @param products servicio del catálogo
     * @param inventory servicio de existencias
     * @param customers servicio de clientes
     * @param sellers servicio de vendedores
     * @param sales flujo de venta y abono según la composición activa
     * @param session sesión autenticada que define permisos y vendedor asignado
     * @throws IllegalArgumentException si falta una dependencia obligatoria
     */
    public void configure(ProductService products, InventoryService inventory, CustomerService customers,
                          SellerService sellers, SalesWorkflow sales, UserSession session) {
        requireSessionAuthority();
        this.products = require(products);
        this.inventory = require(inventory);
        this.customers = require(customers);
        this.sellers = require(sellers);
        this.sales = require(sales);
        this.session = require(session);
        requirePermission(Permission.REGISTER_SALE, "No tiene permiso para registrar ventas.");
        requirePermission(Permission.VIEW_SALES, "No tiene permiso para consultar las ventas.");
        requirePermission(Permission.VIEW_CATALOG, "No tiene permiso para consultar el catálogo.");
        requirePermission(Permission.VIEW_INVENTORY, "No tiene permiso para consultar inventario.");
        requirePermission(Permission.VIEW_CUSTOMER, "No tiene permiso para consultar clientes.");
        var principal = authorizationService.currentPrincipal(session);
        // El alias solo se presenta; identidad, rol y permisos proceden del principal revalidado.
        authenticatedUserLabel.setText(session.getUserAccount().getUsername() + " · ID " + principal.userId());
        authenticatedRoleLabel.setText(principal.role() == UserRole.ADMINISTRATOR ? "Administrador" : "Trabajador");
        sellerCombo.getItems().clear();
        sellerCombo.setValue(null);
        assignedSellerLabel.setText("Sin vendedor asignado");
        sellerNoticeLabel.setText("");
        productCombo.getItems().setAll(authorizationService.execute(session, Permission.VIEW_CATALOG,
                products::listAll));
        productCombo.setConverter(converter(product -> product + " · "
                + authorizationService.execute(session, Permission.VIEW_INVENTORY,
                    () -> inventory.getStock(product.getId()).totalUnits()) + " u"));
        customerCombo.getItems().setAll(authorizationService.execute(session, Permission.VIEW_CUSTOMER,
                customers::getAllCustomers));
        boolean canViewSellers = authorizationService.hasPermission(session, Permission.VIEW_SELLERS);
        sellerSelectionPane.setVisible(canViewSellers);
        sellerSelectionPane.setManaged(canViewSellers);
        var assigned = principal.sellerId() == null ? java.util.Optional.<Seller>empty()
                : authorizationService.execute(session, Permission.REGISTER_SALE,
                    () -> sellers.getSellerById(principal.sellerId()));
        assigned.ifPresent(seller -> assignedSellerLabel.setText(seller.getName() + " · " + seller.getId()
                + (seller.isActive() ? "" : " · Inactivo")));
        if (principal.sellerId() == null) {
            sellerNoticeLabel.setText(canViewSellers
                    ? "Su cuenta no tiene vendedor asignado. Seleccione un vendedor activo para esta venta."
                    : "Su cuenta no tiene vendedor asignado. Solicite la asignación al administrador para registrar ventas.");
        } else if (assigned.isEmpty()) {
            sellerNoticeLabel.setText("El vendedor asignado no existe. " + (canViewSellers
                    ? "Seleccione un vendedor activo para esta venta." : "Solicite al administrador revisar la asignación."));
        } else if (!assigned.get().isActive()) {
            sellerNoticeLabel.setText("El vendedor asignado está inactivo. " + (canViewSellers
                    ? "Seleccione un vendedor activo para esta venta." : "Solicite al administrador revisar la asignación."));
        }
        sellerNoticeLabel.setVisible(!sellerNoticeLabel.getText().isBlank());
        sellerNoticeLabel.setManaged(!sellerNoticeLabel.getText().isBlank());
        if (canViewSellers) {
            sellerCombo.getItems().setAll(authorizationService.execute(session, Permission.VIEW_SELLERS,
                    sellers::getActiveSellers));
            sellerCombo.setDisable(false);
        } else if (principal.sellerId() != null) {
            assigned.filter(Seller::isActive).ifPresent(seller -> {
                sellerCombo.getItems().setAll(seller);
                sellerCombo.setValue(seller);
            });
            sellerCombo.setDisable(true);
            if (sellerCombo.getItems().isEmpty()) {
                messageLabel.setText("El vendedor asignado a la cuenta no existe en el registro; solicite su corrección.");
            }
        } else {
            sellerCombo.getItems().clear();
            sellerCombo.setDisable(true);
            messageLabel.setText("La cuenta no tiene vendedor asignado; solicite la asignación al administrador.");
        }
        if (canViewSellers && principal.sellerId() != null) {
            sellerCombo.getItems().stream().filter(seller -> principal.sellerId().equals(seller.getId()))
                    .findFirst().ifPresent(sellerCombo::setValue);
        }
        try {
            refreshHistory();
        } catch (RuntimeException failure) {
            historyTable.getItems().clear();
            messageLabel.setText("No se pudo consultar el historial de ventas. Use Actualizar historial para reintentar.");
        }
        refreshTotal();
    }

    @FXML
    private void handleAddLine() {
        try {
            requirePermission(Permission.VIEW_CATALOG, "No tiene permiso para consultar el catálogo.");
            BeerProduct product = require(productCombo.getValue());
            SalePresentation presentation = require(presentationCombo.getValue());
            int quantity = Integer.parseInt(quantityField.getText().trim());
            StockRequest request = new StockRequest(product.getId(), presentation, quantity);
            SaleLine line = new SaleLine(product, presentation, quantity);
            cartTable.getItems().add(new CartLine(product, request, line));
            refreshTotal();
            messageLabel.setText("");
        } catch (RuntimeException failure) {
            messageLabel.setText("No se agregó la línea: " + safeMessage(failure));
        }
    }

    @FXML
    private void handleRemoveLine() {
        CartLine selected = cartTable.getSelectionModel().getSelectedItem();
        if (selected != null) {
            cartTable.getItems().remove(selected);
            refreshTotal();
        }
    }

    @FXML
    private void handleRegisterSale() {
        Sale saved;
        String submittedFingerprint = null;
        boolean submitted = false;
        boolean retryingUncertainRequest = uncertainSaleFingerprint != null;
        try {
            refreshConfirmation();
            requirePermission(Permission.REGISTER_SALE, "No tiene permiso para registrar ventas.");
            requirePermission(Permission.VIEW_SALES, "No tiene permiso para consultar las ventas.");
            if (cartTable.getItems().isEmpty()) {
                throw new IllegalArgumentException("Agregue al menos un producto.");
            }
            Seller seller = require(sellerCombo.getValue());
            if (!isAuthorizedSeller(seller)) {
                throw new SecurityException("La venta debe registrarse con el vendedor asignado a la sesión.");
            }
            Customer customer = customerCombo.getValue();
            BigDecimal initialPayment = new BigDecimal(initialPaymentField.getText().trim());
            PaymentMethod method = initialPaymentMethodCombo.getValue();
            List<StockRequest> requests = cartTable.getItems().stream().map(CartLine::request).toList();
            submittedFingerprint = SaleRequestFingerprint.calculate(requests, seller.getId(),
                    customer == null ? null : customer.getId(), initialPayment)
                    + (initialPayment.signum() > 0 ? ":" + method : "");
            if (uncertainSaleFingerprint != null && !uncertainSaleFingerprint.equals(submittedFingerprint)) {
                throw new IllegalArgumentException("Hay un intento anterior de resultado incierto. Restaure el mismo "
                        + "carrito, cliente, vendedor, pago inicial y medio para reintentar con la referencia visible.");
            }
            submitted = true;
            saved = authorizationService.execute(session, Permission.REGISTER_SALE, () ->
                    sales.registerSale(requests, seller.getId(),
                            customer == null ? null : customer.getId(), initialPayment, saleOperationKey, method));
        } catch (IllegalArgumentException | SecurityException rejected) {
            messageLabel.setText("Venta no registrada: " + safeMessage(rejected) + " El carrito se conserva.");
            return;
        } catch (InsufficientStockException rejectedForStock) {
            if (!retryingUncertainRequest) {
                // El flujo transaccional confirmó el rechazo; una carga corregida inicia otra solicitud.
                saleOperationKey = UUID.randomUUID().toString();
                refreshSaleOperationKeyLabel();
            }
            String message = "Venta rechazada por existencias insuficientes: " + safeMessage(rejectedForStock)
                    + " El carrito se conserva; ajuste las cantidades y vuelva a intentarlo.";
            if (retryingUncertainRequest) {
                // El rechazo de este reintento no demuestra qué ocurrió con la llamada anterior.
                message += " La solicitud anterior aún tiene resultado incierto; conserve la referencia y no cambie "
                        + "su carga hasta resolverla.";
            }
            messageLabel.setText(message);
            return;
        } catch (RuntimeException failure) {
            if (submitted) uncertainSaleFingerprint = submittedFingerprint;
            messageLabel.setText("No se pudo confirmar el resultado de la venta: " + safeMessage(failure)
                    + " El carrito y la referencia se conservan. Reintente únicamente la misma solicitud "
                    + "o verifique el historial antes de cambiar los datos.");
            return;
        }
        String persistence = sales.supportsDurableIdempotency() ? "PostgreSQL" : "memoria";
        messageLabel.setText("Venta registrada en " + persistence + ": " + saved.getId()
                + " · saldo " + money(saved.calculateBalance()));
        cartTable.getItems().clear();
        initialPaymentField.setText("0");
        uncertainSaleFingerprint = null;
        saleOperationKey = UUID.randomUUID().toString();
        refreshSaleOperationKeyLabel();
        refreshTotal();
        try {
            customerCombo.getItems().setAll(authorizationService.execute(session, Permission.VIEW_CUSTOMER,
                    customers::getAllCustomers));
        } catch (RuntimeException failure) {
            messageLabel.setText("Venta registrada: " + saved.getId()
                    + ". No se pudo actualizar la lista de clientes; la venta no se repetirá.");
        }
        try {
            refreshHistory();
        } catch (RuntimeException failure) {
            historyTable.getItems().clear();
            messageLabel.setText("Venta registrada: " + saved.getId()
                    + ". No se pudo actualizar el historial; use Actualizar historial sin volver a registrar.");
        }
    }

    @FXML
    private void handleRefreshHistory() {
        try {
            requirePermission(Permission.VIEW_SALES, "No tiene permiso para consultar las ventas.");
            refreshHistory();
            messageLabel.setText("Historial actualizado.");
        } catch (RuntimeException failure) {
            historyTable.getItems().clear();
            messageLabel.setText("No se pudo actualizar el historial: " + safeMessage(failure));
        }
    }

    private void refreshHistory() {
        requirePermission(Permission.VIEW_SALES, "No tiene permiso para consultar las ventas.");
        if (sales != null) {
            List<Sale> history = authorizationService.execute(session, Permission.VIEW_SALES, sales::listAll);
            var principal = authorizationService.currentPrincipal(session);
            if (principal.role() != UserRole.ADMINISTRATOR) {
                history = principal.sellerId() == null ? List.of() : history.stream()
                        .filter(sale -> principal.sellerId().equals(sale.getSeller().getId())).toList();
            }
            historyTable.getItems().setAll(history);
        }
    }

    private void refreshTotal() {
        BigDecimal total = cartTable.getItems().stream().map(line -> line.line().getSubtotal())
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        totalLabel.setText("Total: " + money(total));
        refreshConfirmation();
    }

    /** Proyección de solo lectura: reutiliza las invariantes y cálculos de Sale, sin guardarla. */
    private void refreshConfirmation() {
        boolean validSeller = false;
        try {
            validSeller = session != null && sellers != null && authorizationService != null
                    && authorizationService.hasPermission(session, Permission.REGISTER_SALE)
                    && authorizationService.hasPermission(session, Permission.VIEW_SALES)
                    && sellerCombo.getValue() != null && isAuthorizedSeller(sellerCombo.getValue());
        } catch (RuntimeException unavailable) {
            // Un fallo de consulta nunca habilita una operación.
        }
        registerSaleButton.setDisable(!validSeller);
        Customer customer = customerCombo.getValue();
        customerSummaryLabel.setText("Cliente: " + (customer == null ? "Sin seleccionar"
                : customer.getName() + " · " + customer.getId()));
        PaymentMethod method = initialPaymentMethodCombo.getValue();
        paymentMethodSummaryLabel.setText("Medio de pago seleccionado: " + (method == null ? "Sin seleccionar"
                : switch (method) {
                    case EFECTIVO -> "Efectivo";
                    case TRANSFERENCIA -> "Transferencia";
                    case TARJETA -> "Tarjeta";
                    case OTRO -> "Otro";
                }));
        initialPaymentSummaryLabel.setText("Pago inicial: —");
        creditBalanceSummaryLabel.setText("Saldo fiado: —");
        try {
            if (cartTable.getItems().isEmpty()) throw new IllegalArgumentException("Agregue productos al carrito.");
            if (!validSeller) throw new IllegalArgumentException("Seleccione un vendedor activo autorizado o revise su asignación.");
            require(method);
            var preview = new Sale(java.time.LocalDateTime.now(), sellerCombo.getValue(), customer,
                    cartTable.getItems().stream().map(CartLine::line).toList(),
                    new BigDecimal(initialPaymentField.getText().trim()));
            initialPaymentSummaryLabel.setText("Pago inicial: " + confirmationMoney(preview.calculateTotalPaid()));
            creditBalanceSummaryLabel.setText("Saldo fiado: " + confirmationMoney(preview.calculateBalance()));
            confirmationNoticeLabel.setText("");
        } catch (RuntimeException invalid) {
            confirmationNoticeLabel.setText("Resumen pendiente: " + safeMessage(invalid));
        }
        confirmationNoticeLabel.setVisible(!confirmationNoticeLabel.getText().isBlank());
        confirmationNoticeLabel.setManaged(!confirmationNoticeLabel.getText().isBlank());
    }

    private void refreshSaleOperationKeyLabel() {
        if (saleOperationKeyLabel != null) {
            saleOperationKeyLabel.setText("Referencia de operación: " + saleOperationKey);
        }
    }

    private void requirePermission(Permission permission, String message) {
        requireSessionAuthority();
        if (!authorizationService.hasPermission(session, permission)) throw new SecurityException(message);
    }

    private void requireSessionAuthority() {
        if (authorizationService == null) throw new SecurityException("No se configuró la autoridad de sesión.");
        authorizationService.requireSessionAuthority();
    }

    private boolean isAuthorizedSeller(Seller seller) {
        if (sellers.getSellerById(seller.getId()).filter(Seller::isActive).isEmpty()) return false;
        var principal = authorizationService.currentPrincipal(session);
        if (principal.role().hasPermission(Permission.REGISTER_SALE_FOR_OTHERS)) return true;
        return principal.sellerId() != null && principal.sellerId().equals(seller.getId())
                && authorizationService.execute(session, Permission.REGISTER_SALE,
                    () -> sellers.getSellerById(principal.sellerId())).isPresent();
    }

    private static String money(BigDecimal amount) {
        NumberFormat format = NumberFormat.getNumberInstance(Locale.forLanguageTag("es-CO"));
        format.setMinimumFractionDigits(2);
        format.setMaximumFractionDigits(2);
        return "$ " + format.format(amount);
    }

    private static String confirmationMoney(BigDecimal amount) {
        // No introduce una regla de escala: muestra exactamente lo que admite el modelo existente.
        return amount.stripTrailingZeros().scale() > 2 ? "$ " + amount + " (valor exacto)" : money(amount);
    }

    private static String safeMessage(Throwable failure) {
        return UiErrorMessages.safeMessage(failure);
    }

    private static String presentationName(SalePresentation presentation) {
        return switch (presentation.code()) {
            case "UNIT" -> "Unidad";
            case "HALF_BASKET" -> "Media canasta";
            case "FULL_BASKET" -> "Canasta completa";
            default -> presentation.code();
        };
    }

    private static <T> T require(T value) {
        if (value == null) throw new IllegalArgumentException("Seleccione un valor válido.");
        return value;
    }

    private static <T> StringConverter<T> converter(java.util.function.Function<T, String> display) {
        return new StringConverter<>() {
            @Override public String toString(T value) { return value == null ? "" : display.apply(value); }
            @Override public T fromString(String value) { return null; }
        };
    }

    private record CartLine(BeerProduct product, StockRequest request, SaleLine line) { }
}
