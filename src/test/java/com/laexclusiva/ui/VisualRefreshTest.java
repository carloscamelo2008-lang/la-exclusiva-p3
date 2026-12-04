package com.laexclusiva.ui;

import com.laexclusiva.model.InitialCatalog;
import com.laexclusiva.model.UserAccount;
import com.laexclusiva.model.UserRole;
import com.laexclusiva.model.UserSession;
import com.laexclusiva.model.Permission;
import com.laexclusiva.security.PasswordHasher;
import com.laexclusiva.ui.controller.MainController;
import com.laexclusiva.ui.controller.LoginController;
import com.laexclusiva.ui.ThemeSupport;
import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import javax.imageio.ImageIO;
import javafx.application.Platform;
import javafx.application.Application;
import javafx.fxml.FXMLLoader;
import javafx.scene.Parent;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.TextField;
import javafx.scene.control.PasswordField;
import javafx.scene.control.ButtonType;
import javafx.scene.control.DialogPane;
import javafx.scene.paint.Color;
import javafx.scene.image.WritableImage;
import javafx.scene.layout.BorderPane;
import atlantafx.base.theme.PrimerLight;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

/** Carga real de recursos y navegación en memoria, sin conexiones externas. */
class VisualRefreshTest {
    private static final String PASSWORD = "Visual-Review-Password-2026";
    private static final String HASH = PasswordHasher.hash(PASSWORD);
    @BeforeAll
    static void startToolkit() {
        try { Platform.startup(() -> { }); }
        catch (IllegalStateException alreadyStarted) { /* Toolkit compartido por la suite. */ }
        Platform.setImplicitExit(false);
        Platform.runLater(() -> Application.setUserAgentStylesheet(new PrimerLight().getUserAgentStylesheet()));
    }

    @Test
    void allViewsLoadWithTheirControllersAndTheme() throws Exception {
        onFx(() -> {
            for (String view : new String[]{"login", "customers", "sellers", "inventory",
                    "sales", "portfolio", "cash", "purchases"}) {
                FXMLLoader loader = loader(view + "_view.fxml");
                Parent root = loader.load();
                assertNotNull(loader.getController(), view);
                assertFalse(root.getStylesheets().isEmpty(), view);
                new Scene(root, view.equals("login") ? 400 : 1100, view.equals("login") ? 370 : 800);
                root.applyCss();
                root.layout();
                snapshot(root, view);
            }
            return null;
        });
    }

    @Test
    void confirmationDialogUsesTheSharedCommercialTheme() throws Exception {
        onFx(() -> {
            var pane = new DialogPane();
            pane.setHeaderText("Revise la recepción antes de registrarla");
            pane.setContentText("El inventario aumentará con las cantidades confirmadas. ¿Desea continuar?");
            pane.getButtonTypes().setAll(ButtonType.CANCEL, ButtonType.OK);
            ThemeSupport.apply(pane);
            new Scene(pane, 500, 290);
            pane.applyCss();
            pane.layout();
            assertTrue(pane.getStylesheets().stream().anyMatch(path -> path.endsWith("/theme.css")));
            snapshot(pane, "confirmation-dialog");
            return null;
        });
    }

    @Test
    void dashboardUsesExistingNavigationAndCurrentSessionValues() throws Exception {
        onFx(() -> {
            FXMLLoader loader = loader("main_menu_modern.fxml");
            BorderPane root = loader.load();
            MainController controller = loader.getController();
            ApplicationServices services = ApplicationServices.create("memory", Map.of());
            UserSession session = issue(services, UserRole.ADMINISTRATOR);
            controller.setApplicationServices(services);
            controller.initSession(session);
            new Scene(root, 1280, 820);
            root.applyCss(); root.layout();
            assertTrue(((Label) loader.getNamespace().get("welcomeLabel")).getText().contains("visual-admin"));
            assertFalse(button(loader, "btnAdminUsers").isDisabled());
            snapshot(root, "dashboard");
            Object dashboard = root.getCenter();
            ((Button) loader.getNamespace().get("btnCustomers")).fire();
            assertNotSame(dashboard, root.getCenter());
            assertNotNull(root.getCenter().lookup("#customersTable"));
            assertEquals("", ((Label) loader.getNamespace().get("navigationMessage")).getText());
            ((Button) loader.getNamespace().get("btnDashboard")).fire();
            assertSame(dashboard, root.getCenter());
            for (String id : new String[]{"btnSellers", "btnInventory", "btnPurchases", "btnSales", "btnCredit", "btnCash"}) {
                ((Button) loader.getNamespace().get(id)).fire();
                assertNotSame(dashboard, root.getCenter(), id);
                assertEquals("", ((Label) loader.getNamespace().get("navigationMessage")).getText(), id);
                ((Button) loader.getNamespace().get("btnDashboard")).fire();
            }
            button(loader, "btnAdminUsers").fire();
            root.applyCss(); root.layout();
            assertNotNull(root.getCenter().lookup("#usersTable"));
            button(loader, "btnDashboard").fire();
            root.resize(780, 600); root.layout();
            snapshot(root, "dashboard-compact");
            return null;
        });
    }

    @Test
    void quickActionsMatchRealPermissionsAndNavigationStateForEachRole() throws Exception {
        onFx(() -> {
            for (UserRole role : UserRole.values()) {
                ApplicationServices services = ApplicationServices.create("memory", Map.of());
                UserSession session = issue(services, role);
                FXMLLoader loader = loader("main_menu_modern.fxml");
                BorderPane root = loader.load();
                MainController controller = loader.getController();
                controller.setApplicationServices(services);
                controller.initSession(session);
                new Scene(root, 1000, 700); root.applyCss(); root.layout();
                Map<String, Permission> permissions = Map.of("Customers", Permission.VIEW_CUSTOMER,
                        "Credit", Permission.VIEW_PORTFOLIO, "Inventory", Permission.VIEW_INVENTORY,
                        "Sellers", Permission.VIEW_SELLERS, "Cash", Permission.VIEW_CASH,
                        "Sales", Permission.REGISTER_SALE, "Purchases", Permission.VIEW_INVENTORY);
                for (var entry : permissions.entrySet()) {
                    Button quick = button(loader, "quick" + entry.getKey());
                    assertEquals(services.authorization().hasPermission(session, entry.getValue()), quick.isVisible(), role + ": " + entry.getKey());
                    assertEquals(quick.isVisible(), quick.isManaged());
                    assertFalse(quick.isDisabled());
                }
                assertEquals(role == UserRole.ADMINISTRATOR, button(loader, "btnAdminUsers").isVisible());
                for (String suffix : new String[]{"Customers", "Credit", "Inventory", "Purchases"}) {
                    button(loader, "quick" + suffix).fire();
                    assertEquals("", ((Label) loader.getNamespace().get("navigationMessage")).getText());
                    assertNotSame(loader.getNamespace().get("dashboard"), root.getCenter());
                    button(loader, "btnDashboard").fire();
                }
                button(loader, "btnCustomers").setVisible(false);
                button(loader, "btnCustomers").setManaged(false);
                assertFalse(button(loader, "quickCustomers").isVisible());
                assertFalse(button(loader, "quickCustomers").isManaged());
                controller.setOnLogout(() -> { });
                button(loader, "btnLogout").fire();
                assertThrows(SecurityException.class, () -> services.identity().sessions().validate(session));
                for (String suffix : permissions.keySet()) assertTrue(button(loader, "quick" + suffix).isDisabled());
                assertNotNull(root.lookup("#sessionClosedMessage"));
            }
            return null;
        });
    }

    @Test
    void revokedSessionCannotUseQuickCustomerNavigation() throws Exception {
        onFx(() -> {
            ApplicationServices services = ApplicationServices.create("memory", Map.of());
            UserSession session = issue(services, UserRole.ADMINISTRATOR);
            FXMLLoader loader = loader("main_menu_modern.fxml");
            BorderPane root = loader.load();
            MainController controller = loader.getController();
            controller.setApplicationServices(services);
            assertThrows(SecurityException.class, () -> controller.initSession(new UserSession(session.getUserAccount())));
            controller.initSession(session);
            Object dashboard = root.getCenter();
            services.identity().authentication().revoke(session);
            button(loader, "quickCustomers").fire();
            assertSame(dashboard, root.getCenter());
            assertEquals("No tiene permiso para consultar clientes.", ((Label) loader.getNamespace().get("navigationMessage")).getText());
            return null;
        });
    }

    @Test
    void modernDashboardKeepsLogoutRecoveryAndCannotReactivateClosedSession() throws Exception {
        onFx(() -> {
            ApplicationServices services = ApplicationServices.create("memory", Map.of());
            UserSession session = issue(services, UserRole.ADMINISTRATOR);
            FXMLLoader loader = loader("main_menu_modern.fxml");
            BorderPane root = loader.load();
            MainController controller = loader.getController();
            controller.setApplicationServices(services); controller.initSession(session);
            controller.setOnLogout(() -> { throw new IllegalStateException("Fallo visual simulado"); });
            button(loader, "btnLogout").fire();
            assertFalse(session.isValid());
            assertNotNull(root.lookup("#retryLoginButton"));
            assertTrue(button(loader, "quickCredit").isDisabled());
            assertThrows(SecurityException.class, () -> controller.initSession(session));
            return null;
        });
    }

    @Test
    void primaryAndReviewDashboardUseTheSameVerifiedMarkup() throws Exception {
        try (var primary = getClass().getResourceAsStream("/com/laexclusiva/ui/fxml/main_menu_view.fxml");
             var review = getClass().getResourceAsStream("/com/laexclusiva/ui/fxml/main_menu_modern.fxml")) {
            assertNotNull(primary); assertNotNull(review);
            assertArrayEquals(primary.readAllBytes(), review.readAllBytes());
        }
    }

    @Test
    void loginValidationAndAuthenticationErrorsRemainReadable() throws Exception {
        onFx(() -> {
            ApplicationServices services = ApplicationServices.create("memory", Map.of());
            issue(services, UserRole.ADMINISTRATOR);
            FXMLLoader loader = loader("login_view.fxml");
            Parent root = loader.load();
            ((LoginController) loader.getController()).setApplicationServices(services);
            new Scene(root, 400, 370); root.applyCss(); root.layout();
            Label error = (Label) loader.getNamespace().get("errorLabel");
            assertFalse(error.isVisible());
            button(loader, "loginButton").fire();
            assertEquals("Por favor, ingrese usuario y contraseña.", error.getText());
            assertReadable(root, error);
            ((TextField) loader.getNamespace().get("usernameField")).setText("visual-admin");
            ((PasswordField) loader.getNamespace().get("passwordField")).setText("incorrecta");
            button(loader, "loginButton").fire();
            assertEquals("Credenciales inválidas o cuenta inactiva.", error.getText());
            assertReadable(root, error);
            assertEquals(Color.web("#8e2029"), error.getTextFill(), "El tema debe aportar el color de error accesible");
            assertEquals("", ((PasswordField) loader.getNamespace().get("passwordField")).getText());
            snapshot(root, "login-error");
            ((LoginController) loader.getController()).setAuthenticationService(
                    new com.laexclusiva.service.AuthenticationService(services.identity().users()) {
                        @Override public java.util.Optional<UserSession> createSession(String username, String password) {
                            throw new IllegalStateException("Fallo de prueba sin datos sensibles");
                        }
                    });
            ((PasswordField) loader.getNamespace().get("passwordField")).setText(PASSWORD);
            button(loader, "loginButton").fire();
            assertEquals("No fue posible iniciar sesión. Verifique sus credenciales o consulte al administrador.", error.getText());
            assertReadable(root, error);
            return null;
        });
    }

    @Test
    void compactFinancialViewsScrollToAllFormsAndTables() throws Exception {
        onFx(() -> {
            for (String name : new String[]{"inventory", "portfolio"}) {
                FXMLLoader loader = loader(name + "_view.fxml");
                ScrollPane scroll = loader.load();
                new Scene(scroll, 600, 420); scroll.applyCss(); scroll.layout();
                assertTrue(scroll.getContent().getBoundsInLocal().getHeight() > scroll.getViewportBounds().getHeight());
                assertTrue(scroll.isFitToWidth());
                assertNotNull(loader.getNamespace().get(name.equals("inventory") ? "movementTable" : "generalDebtMovementsTable"));
                scroll.setVvalue(scroll.getVmax()); scroll.layout();
                assertEquals(scroll.getVmax(), scroll.getVvalue());
                snapshot(scroll, name + "-compact");
            }
            return null;
        });
    }

    private static UserSession issue(ApplicationServices services, UserRole role) {
        String name = role == UserRole.ADMINISTRATOR ? "visual-admin" : "visual-worker";
        services.identity().users().save(new UserAccount(null, name, HASH, role, null));
        return services.identity().authentication().createSession(name, PASSWORD).orElseThrow();
    }

    private static Button button(FXMLLoader loader, String id) { return (Button) loader.getNamespace().get(id); }

    private static void assertReadable(Parent root, Label error) {
        root.applyCss(); root.layout();
        assertTrue(error.isVisible()); assertTrue(error.isManaged());
        Color foreground = (Color) error.getTextFill();
        Color background = (Color) error.getBackground().getFills().get(0).getFill();
        double a = luminance(foreground), b = luminance(background);
        assertTrue((Math.max(a, b) + .05) / (Math.min(a, b) + .05) >= 4.5, "Contraste mínimo de texto normal");
    }

    private static double luminance(Color color) {
        return .2126 * linear(color.getRed()) + .7152 * linear(color.getGreen()) + .0722 * linear(color.getBlue());
    }
    private static double linear(double value) { return value <= .04045 ? value / 12.92 : Math.pow((value + .055) / 1.055, 2.4); }

    private static FXMLLoader loader(String name) {
        return new FXMLLoader(VisualRefreshTest.class.getResource("/com/laexclusiva/ui/fxml/" + name));
    }

    @Test
    @SuppressWarnings("unchecked")
    void modernPurchasesNavigationKeepsReadWritePermissionsAndReceiptAtAllSizes() throws Exception {
        onFx(() -> {
            for (UserRole role : UserRole.values()) {
                ApplicationServices services = ApplicationServices.create("memory", Map.of());
                services.products().registerAll(InitialCatalog.create());
                UserSession admin = issue(services, UserRole.ADMINISTRATOR);
                UserSession session = role == UserRole.ADMINISTRATOR ? admin : issue(services, role);
                var supplier = services.purchases().suppliers().create(admin, "Proveedor QA visual", "QA-UI-26", "Contacto ficticio");
                var product = services.products().findById("COSTENITA_175");
                services.purchases().orders().create(admin, supplier.id(), "Pedido temporal de prueba visual",
                        java.util.List.of(new com.laexclusiva.service.PurchaseOrderService.OrderLineRequest(product.getId(), 0, 2)));
                for (int[] size : new int[][]{{1280, 800}, {1024, 768}, {800, 600}}) {
                    FXMLLoader loader = loader("main_menu_view.fxml");
                    BorderPane root = loader.load();
                    MainController controller = loader.getController();
                    controller.setApplicationServices(services); controller.initSession(session);
                    controller.setOnLogout(() -> { });
                    new Scene(root, size[0], size[1]); root.applyCss(); root.layout();
                    snapshot(root, "integrated-dashboard-" + role + "-" + size[0]);
                    Button purchasesButton = button(loader, "btnPurchases");
                    var caption = new javafx.scene.text.Text(purchasesButton.getText());
                    caption.setFont(purchasesButton.getFont());
                    assertTrue(caption.getLayoutBounds().getWidth() + purchasesButton.getInsets().getLeft()
                            + purchasesButton.getInsets().getRight() <= purchasesButton.getWidth() + 1,
                            "Compras y Recepción debe leerse completo");
                    reveal((ScrollPane) root.getLeft(), button(loader, "btnLogout"), 0);
                    var logoutBounds = button(loader, "btnLogout").localToScene(button(loader, "btnLogout").getBoundsInLocal());
                    assertTrue(logoutBounds.getMaxY() <= root.getLeft().localToScene(root.getLeft().getBoundsInLocal()).getMaxY() + .5);
                    button(loader, "btnPurchases").fire(); root.applyCss(); root.layout();
                    assertEquals("", ((Label) loader.getNamespace().get("navigationMessage")).getText());
                    assertTrue(button(loader, "btnPurchases").getPseudoClassStates().contains(javafx.css.PseudoClass.getPseudoClass("active")));
                    ScrollPane view = assertInstanceOf(ScrollPane.class, root.getCenter());
                    Parent content = (Parent) view.getContent();
                    var orders = (javafx.scene.control.TableView<com.laexclusiva.model.PurchaseOrder>) content.lookup("#ordersTable");
                    assertEquals(1, orders.getItems().size());
                    assertEquals(role != UserRole.ADMINISTRATOR, content.lookup("#supplierEditor").isDisabled());
                    assertEquals(role != UserRole.ADMINISTRATOR, content.lookup("#orderEditor").isDisabled());
                    orders.getSelectionModel().selectFirst();
                    ((Button) content.lookup("#detailButton")).fire(); root.applyCss(); root.layout();
                    assertEquals(role != UserRole.ADMINISTRATOR, content.lookup("#receiptEditor").isDisabled());
                    snapshot(root, "purchases-" + role + "-" + size[0]);
                    reveal(view, content.lookup("#receiptEditor"), 20); root.layout();
                    snapshot(root, "receipts-" + role + "-" + size[0]);
                    if (size[0] == 800) {
                        if (role == UserRole.ADMINISTRATOR) {
                            var lines = (javafx.scene.control.TableView<?>) content.lookup("#orderLinesTable");
                            lines.getSelectionModel().selectFirst();
                            ((TextField) content.lookup("#receiptBaskets")).setText("0");
                            ((TextField) content.lookup("#receiptLoose")).setText("1");
                            ((Button) content.lookup("#addReceiptLineButton")).fire();
                            Platform.runLater(() -> javafx.stage.Window.getWindows().stream()
                                    .filter(w -> w.getScene() != null && w.getScene().getRoot() instanceof javafx.scene.control.DialogPane)
                                    .findFirst().ifPresent(w -> ((javafx.scene.control.Button)
                                            ((javafx.scene.control.DialogPane) w.getScene().getRoot())
                                                    .lookupButton(javafx.scene.control.ButtonType.OK)).fire()));
                            ((Button) content.lookup("#receiveButton")).fire();
                            assertEquals(1, services.inventory().availableUnits(product.getId()));
                            assertEquals(1, services.inventory().movementsOf(product.getId()).size());
                            assertEquals(1, ((javafx.scene.control.TableView<?>) content.lookup("#historyTable")).getItems().size());
                        } else {
                            assertThrows(SecurityException.class, () -> services.purchases().suppliers().create(session, "Rechazado", "QA-NO", "QA"));
                            assertTrue(content.lookup("#receiveButton").isDisabled());
                        }
                        button(loader, "btnDashboard").fire();
                        assertSame(loader.getNamespace().get("dashboard"), root.getCenter());
                        button(loader, "btnLogout").fire();
                        assertThrows(SecurityException.class, () -> services.identity().sessions().validate(session));
                        assertTrue(button(loader, "btnPurchases").isDisabled());
                        assertTrue(button(loader, "quickPurchases").isDisabled());
                    }
                }
            }
            return null;
        });
    }

    @Test
    @SuppressWarnings("unchecked")
    void modernPortfolioKeepsPendingSaleSelectionAndPaymentReachableAtAllSizes() throws Exception {
        onFx(() -> {
            ApplicationServices services = ApplicationServices.create("memory", Map.of());
            services.products().registerAll(InitialCatalog.create());
            UserSession session = issue(services, UserRole.ADMINISTRATOR);
            var seller = services.sellers().registerSeller("Vendedor QA visual", "3000000000", "Dirección QA");
            services.customers().registerCustomer("QA-PORTFOLIO", "Cliente QA visual", "3000000001", "Dirección QA", java.math.BigDecimal.valueOf(10_000_000));
            var product = services.products().findById("COSTENITA_175");
            services.inventory().addStock(product.getId(), 0, 2, "Fixture temporal de cartera");
            var identityFixture = new com.laexclusiva.testutil.IdentityTestFixture(services);
            var testAuthorization = identityFixture.authorization();
            var testAdmin = identityFixture.issue(com.laexclusiva.model.UserRole.ADMINISTRATOR).session();
            var sale = testAuthorization.execute(testAdmin, com.laexclusiva.model.Permission.REGISTER_SALE, () -> services.sales().registerSale(java.util.List.of(new com.laexclusiva.model.StockRequest(
                    product.getId(), com.laexclusiva.model.SalePresentation.UNIT, 1)), seller.getId(), "QA-PORTFOLIO",
                    new java.math.BigDecimal("1000.00"), "qa-modern-portfolio"));
            java.math.BigDecimal balance = sale.calculateBalance();
            for (int[] size : new int[][]{{1280, 800}, {1024, 768}, {800, 600}}) {
                FXMLLoader loader = loader("main_menu_view.fxml");
                BorderPane root = loader.load();
                MainController controller = loader.getController();
                controller.setApplicationServices(services); controller.initSession(session);
                new Scene(root, size[0], size[1]); root.applyCss(); root.layout();
                button(loader, "btnCredit").fire(); root.applyCss(); root.layout();
                ScrollPane view = assertInstanceOf(ScrollPane.class, root.getCenter());
                Parent content = (Parent) view.getContent();
                var customers = (javafx.scene.control.ComboBox<com.laexclusiva.model.Customer>) content.lookup("#customerCombo");
                customers.setValue(customers.getItems().stream().filter(c -> c.getId().equals("QA-PORTFOLIO")).findFirst().orElseThrow());
                var sales = (javafx.scene.control.TableView<com.laexclusiva.model.Sale>) content.lookup("#salesTable");
                assertEquals(1, sales.getItems().size());
                sales.getSelectionModel().selectFirst();
                assertEquals(sale.getId(), sales.getSelectionModel().getSelectedItem().getId());
                reveal(view, sales, 20); root.applyCss(); root.layout();
                var row = sales.lookupAll(".table-row-cell").stream()
                        .filter(n -> n instanceof javafx.scene.control.TableRow<?> r && r.getItem() == sales.getItems().get(0)).findFirst().orElseThrow();
                var bounds = row.localToScene(row.getBoundsInLocal());
                // Medir el nodo visible evita confundir su posición con la del contenido desplazado.
                var viewportNode = view.lookup(".viewport");
                var viewport = viewportNode.localToScene(viewportNode.getBoundsInLocal());
                assertTrue(bounds.getMinY() >= viewport.getMinY() - 1 && bounds.getMaxY() <= viewport.getMaxY() + 1,
                        "Tamaño=" + size[0] + "x" + size[1] + " fila=" + bounds + " viewport=" + viewport
                        + " scroll=" + view.getVvalue() + " contenido=" + view.getContent().getLayoutBounds());
                ((TextField) content.lookup("#paymentAmountField")).setText("200.00");
                snapshot(root, "portfolio-payment-" + size[0]);
                ((Button) content.lookup("#registerPaymentButton")).fire();
                balance = balance.subtract(new java.math.BigDecimal("200.00"));
                assertEquals(0, services.sales().findById(sale.getId()).calculateBalance().compareTo(balance));
                assertEquals(0, services.customers().getCustomerById("QA-PORTFOLIO").getBalance().compareTo(balance));
                assertEquals(1, services.inventory().availableUnits(product.getId()), "El abono no debe modificar existencias");
            }
            return null;
        });
    }

    private static void reveal(ScrollPane view, javafx.scene.Node target, double margin) {
        // El detalle de la selección puede cambiar la altura del contenido antes del siguiente pulso.
        view.applyCss(); view.layout();
        double top = view.getContent().sceneToLocal(target.localToScene(0, 0)).getY();
        double extent = view.getContent().getLayoutBounds().getHeight() - view.getViewportBounds().getHeight();
        if (extent > 0) view.setVvalue(Math.max(0, Math.min(1, (top - margin) / extent)));
        view.applyCss(); view.layout();
    }

    @Test
    void compactDashboardKeepsLogoutAndNavigationInsideSidebar() throws Exception {
        onFx(() -> {
            ApplicationServices services = ApplicationServices.create("memory", Map.of());
            services.products().registerAll(InitialCatalog.create());
            FXMLLoader loader = loader("main_menu_view.fxml");
            BorderPane root = loader.load();
            MainController controller = loader.getController();
            controller.setApplicationServices(services); controller.initSession(issue(services, UserRole.ADMINISTRATOR));
            new Scene(root, 800, 600); root.applyCss(); root.layout();
            snapshot(root, "dashboard-800x600");
            for (String id : new String[]{"btnDashboard", "btnCustomers", "btnCredit", "btnInventory", "btnPurchases", "btnAdminUsers", "btnLogout"}) {
                reveal((ScrollPane) root.getLeft(), button(loader, id), 0);
                var bounds = button(loader, id).localToScene(button(loader, id).getBoundsInLocal());
                var sidebar = root.getLeft().localToScene(root.getLeft().getBoundsInLocal());
                assertTrue(bounds.getMaxY() <= sidebar.getMaxY() + .5, id + " queda fuera del lateral");
            }
            button(loader, "btnInventory").fire(); root.applyCss(); root.layout();
            var table = (javafx.scene.control.TableView<?>) root.getCenter().lookup("#inventoryTable");
            assertNotNull(table); assertFalse(table.getItems().isEmpty());
            javafx.scene.control.ScrollBar horizontal = table.lookupAll(".scroll-bar").stream()
                    .filter(node -> node instanceof javafx.scene.control.ScrollBar bar && bar.getOrientation() == javafx.geometry.Orientation.HORIZONTAL)
                    .map(node -> (javafx.scene.control.ScrollBar) node).findFirst().orElseThrow();
            assertTrue(horizontal.isVisible()); assertTrue(horizontal.getMax() > horizontal.getMin());
            horizontal.setValue(horizontal.getMax()); root.layout();
            assertEquals(horizontal.getMax(), horizontal.getValue());
            snapshot(root, "inventory-800x600-last-columns");
            return null;
        });
    }

    @Test
    @SuppressWarnings("unchecked")
    void compactInventoryReservesSpaceForEveryContainerType() throws Exception {
        onFx(() -> {
            FXMLLoader loader = loader("inventory_view.fxml");
            Parent root = loader.load();
            new Scene(root, 560, 600); root.applyCss(); root.layout();
            var types = (javafx.scene.control.ComboBox<com.laexclusiva.model.ContainerType>) loader.getNamespace().get("containerTypeCombo");
            var cell = (javafx.scene.control.ListCell<?>) types.lookup(".list-cell");
            assertNotNull(cell);
            for (var type : com.laexclusiva.model.ContainerType.values()) {
                var text = new javafx.scene.text.Text(types.getConverter().toString(type));
                text.setFont(cell.getFont());
                assertTrue(text.getLayoutBounds().getWidth() + 4 <= types.getWidth() - 48,
                        "Espacio para texto, márgenes y flecha: " + type);
            }
            snapshot(root, "inventory-560x600");
            return null;
        });
    }

    @Test
    void compactFinancialFormsShowCompletePromptsAndKeepActionsInsideViewport() throws Exception {
        onFx(() -> {
            for (String name : new String[]{"inventory", "portfolio", "purchases"}) {
                FXMLLoader loader = loader(name + "_view.fxml");
                Parent root = loader.load();
                new Scene(root, 560, 600); root.applyCss(); root.layout();
                snapshot(root, name + "-560x600");
                var checks = new java.util.ArrayList<org.junit.jupiter.api.function.Executable>();
                for (var entry : loader.getNamespace().entrySet()) {
                    if (entry.getValue() instanceof TextField field && field.getPromptText() != null && !field.getPromptText().isEmpty()) {
                        javafx.scene.text.Text prompt = new javafx.scene.text.Text(field.getPromptText());
                        prompt.setFont(field.getFont());
                        double available = field.getWidth() - field.getInsets().getLeft() - field.getInsets().getRight();
                        checks.add(() -> assertTrue(prompt.getLayoutBounds().getWidth() + 4 <= available,
                                name + ": ayuda recortada en " + entry.getKey()));
                    }
                    if (entry.getValue() instanceof Button button) {
                        checks.add(() -> assertTrue(button.localToScene(button.getBoundsInLocal()).getMaxX() <= root.getLayoutBounds().getWidth() + .5,
                                name + ": acción fuera del viewport " + entry.getKey()));
                    }
                }
                assertAll(checks);
                if (name.equals("portfolio")) {
                    ScrollPane scroll = (ScrollPane) root;
                    TextField description = (TextField) loader.getNamespace().get("generalDebtDescriptionField");
                    double top = scroll.getContent().sceneToLocal(description.localToScene(0, 0)).getY();
                    double extent = scroll.getContent().getLayoutBounds().getHeight() - scroll.getViewportBounds().getHeight();
                    scroll.setVvalue(Math.max(0, Math.min(1, (top - 120) / extent))); root.layout();
                    var bounds = description.localToScene(description.getBoundsInLocal());
                    assertTrue(bounds.getMinY() >= 0 && bounds.getMaxY() <= 600);
                    snapshot(root, "portfolio-form-560x600");
                }
            }
            return null;
        });
    }

    @Test
    void dashboardCopyAndKeyboardFocusHaveSufficientContrast() throws Exception {
        onFx(() -> {
            FXMLLoader loader = loader("main_menu_view.fxml");
            BorderPane root = loader.load();
            new Scene(root, 1024, 768); root.applyCss(); root.layout();
            var banner = (javafx.scene.layout.Region) loader.getNamespace().get("welcomeBanner");
            var gradient = (javafx.scene.paint.LinearGradient) banner.getBackground().getFills().get(0).getFill();
            Label copy = (Label) banner.lookup(".hero-copy");
            for (var stop : gradient.getStops()) {
                assertTrue(contrast((Color) copy.getTextFill(), stop.getColor()) >= 4.5,
                        "Texto normal del banner debe contrastar incluso en el extremo más claro");
            }
            Button quick = button(loader, "quickCustomers");
            quick.pseudoClassStateChanged(javafx.css.PseudoClass.getPseudoClass("focused"), true);
            root.applyCss(); root.layout();
            Color ring = (Color) quick.getBorder().getStrokes().get(0).getTopStroke();
            Color card = (Color) ((javafx.scene.layout.Region) quick.getParent().getParent()).getBackground().getFills().get(0).getFill();
            assertTrue(contrast(ring, card) >= 3, "Foco visible contra la tarjeta blanca");
            assertTrue(contrast(ring, (Color) quick.getBackground().getFills().get(0).getFill()) >= 3);
            snapshot(root, "dashboard-accessibility-1024");
            return null;
        });
    }

    @Test
    void loginKeyboardTraversalPreservesFieldsAndSubmitAction() throws Exception {
        onFx(() -> {
            FXMLLoader loader = loader("login_view.fxml");
            Parent root = loader.load();
            var stage = new javafx.stage.Stage();
            try {
                Scene scene = new Scene(root, 560, 600); stage.setScene(scene); stage.show();
                root.applyCss(); root.layout();
                TextField username = (TextField) loader.getNamespace().get("usernameField");
                PasswordField password = (PasswordField) loader.getNamespace().get("passwordField");
                Button submit = button(loader, "loginButton");
                username.requestFocus(); assertSame(username, scene.getFocusOwner());
                tab(scene, false); assertSame(password, scene.getFocusOwner());
                tab(scene, false); assertSame(submit, scene.getFocusOwner());
                tab(scene, true); assertSame(password, scene.getFocusOwner());
                assertTrue(submit.isDefaultButton()); assertNotNull(submit.getOnAction());
                assertEquals("Usuario", username.getAccessibleText());
                assertEquals("Contraseña", password.getAccessibleText());
                snapshot(root, "login-keyboard-560x600");
                double enabledOpacity = submit.getOpacity();
                submit.setDisable(true); root.applyCss(); root.layout();
                assertTrue(submit.getOpacity() < enabledOpacity, "Estado deshabilitado distinguible");
                assertEquals(javafx.scene.Cursor.DEFAULT, submit.getCursor());
                snapshot(root, "login-disabled-560x600");
                submit.setDisable(false); root.applyCss(); root.layout();
                assertEquals(enabledOpacity, submit.getOpacity());
            } finally { stage.close(); }
            return null;
        });
    }

    private static void tab(Scene scene, boolean backwards) {
        javafx.event.Event.fireEvent(scene.getFocusOwner(), new javafx.scene.input.KeyEvent(
                javafx.scene.input.KeyEvent.KEY_PRESSED, "", "", javafx.scene.input.KeyCode.TAB,
                backwards, false, false, false));
    }

    private static double contrast(Color first, Color second) {
        double a = luminance(first), b = luminance(second);
        return (Math.max(a, b) + .05) / (Math.min(a, b) + .05);
    }

    @Test
    void approvedMascotLoadsUnchangedWithRealTransparency() throws Exception {
        try (var input = getClass().getResourceAsStream("/com/laexclusiva/ui/images/mascot/mascot-blue-transparent.png")) {
            assertNotNull(input);
            byte[] bytes = input.readAllBytes();
            String digest = java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(bytes));
            assertEquals("cd1baeb2f29aa6631d5fb47622809adc9a38a8a13779bc59fda9aa4616d7a315", digest,
                    "El recurso debe ser exactamente el original aprobado, sin reconstrucciones");
            javafx.scene.image.Image image = new javafx.scene.image.Image(new java.io.ByteArrayInputStream(bytes));
            assertFalse(image.isError());
            assertEquals(931, image.getWidth()); assertEquals(1690, image.getHeight());
            assertEquals(0, image.getPixelReader().getColor(0, 800).getOpacity());
            assertTrue(image.getPixelReader().getColor(465, 845).getOpacity() > .9);
        }
    }

    @Test
    void mascotFitsWideAndCompactBannersWithoutCroppingOrCoveringText() throws Exception {
        onFx(() -> {
            ApplicationServices services = ApplicationServices.create("memory", Map.of());
            UserSession session = issue(services, UserRole.ADMINISTRATOR);
            for (int[] size : new int[][]{{1280, 800}, {1024, 768}, {800, 600}, {700, 600},
                    {(int) javafx.stage.Screen.getPrimary().getVisualBounds().getWidth(),
                     (int) javafx.stage.Screen.getPrimary().getVisualBounds().getHeight()}}) {
                FXMLLoader loader = loader("main_menu_view.fxml");
                BorderPane root = loader.load();
                MainController controller = loader.getController();
                controller.setApplicationServices(services); controller.initSession(session);
                new Scene(root, size[0], size[1]); root.applyCss(); root.layout();
                javafx.scene.image.ImageView mascot = (javafx.scene.image.ImageView) loader.getNamespace().get("mascotImage");
                javafx.scene.layout.HBox banner = (javafx.scene.layout.HBox) loader.getNamespace().get("welcomeBanner");
                assertNotNull(mascot.getImage()); assertFalse(mascot.getImage().isError());
                assertTrue(mascot.isPreserveRatio()); assertNull(mascot.getViewport()); assertNull(mascot.getClip());
                var bounds = mascot.getBoundsInParent();
                assertEquals(931.0 / 1690, bounds.getWidth() / bounds.getHeight(), .001);
                assertTrue(bounds.getMinX() >= 0 && bounds.getMinY() >= 0);
                assertTrue(bounds.getMaxX() <= banner.getWidth() + .5);
                assertTrue(bounds.getMaxY() <= banner.getHeight() + .5);
                assertEquals(banner.getInsets().getRight(), banner.getWidth() - bounds.getMaxX(), 1,
                        "La mascota debe quedar al extremo derecho con el margen del banner");
                assertTrue(bounds.getWidth() <= banner.getWidth() * .22 + .5,
                        "La mascota debe reducirse proporcionalmente en ventanas compactas");
                assertFalse(bounds.intersects(banner.getChildren().get(0).getBoundsInParent()), "No debe tapar el texto");
                assertFalse(mascot.getAccessibleText().isBlank());
                snapshot(root, "dashboard-mascot-right-" + size[0] + "x" + size[1]);
            }
            return null;
        });
    }

    @Test
    void customerFormWrapsAtNarrowWidthWithoutChangingInjectedContainer() throws Exception {
        onFx(() -> {
            FXMLLoader loader = loader("customers_view.fxml");
            Parent root = loader.load();
            new Scene(root, 600, 700);
            root.applyCss(); root.layout();
            javafx.scene.layout.HBox registration = (javafx.scene.layout.HBox) loader.getNamespace().get("registrationPane");
            assertTrue(registration.getHeight() > 60, "El formulario debe distribuirse en varias filas");
            Button register = (Button) loader.getNamespace().get("registerCustomerButton");
            assertNotNull(register.getOnAction());
            assertTrue(register.localToScene(register.getBoundsInLocal()).getMaxX() <= 600);
            snapshot(root, "customers-compact");
            return null;
        });
    }

    private static void snapshot(Parent root, String name) throws Exception {
        WritableImage image = root.snapshot(null, null);
        BufferedImage output = new BufferedImage((int) image.getWidth(), (int) image.getHeight(), BufferedImage.TYPE_INT_ARGB);
        for (int y = 0; y < output.getHeight(); y++)
            for (int x = 0; x < output.getWidth(); x++) output.setRGB(x, y, image.getPixelReader().getArgb(x, y));
        Path directory = Path.of("target", "ui-review");
        Files.createDirectories(directory);
        ImageIO.write(output, "png", directory.resolve(name + ".png").toFile());
    }

    private static <T> T onFx(java.util.concurrent.Callable<T> action) throws Exception {
        FutureTask<T> task = new FutureTask<>(action);
        Platform.runLater(task);
        return task.get(45, TimeUnit.SECONDS);
    }
}
