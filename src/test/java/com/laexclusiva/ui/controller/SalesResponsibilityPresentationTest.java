package com.laexclusiva.ui.controller;

import com.laexclusiva.demo.InteractiveDemoData;
import com.laexclusiva.model.*;
import com.laexclusiva.ui.ApplicationServices;
import java.math.BigDecimal;
import java.util.UUID;
import java.util.concurrent.*;
import javafx.application.Platform;
import javafx.fxml.FXMLLoader;
import javafx.scene.*;
import javafx.scene.control.*;
import javafx.stage.Stage;
import org.junit.jupiter.api.*;
import static org.junit.jupiter.api.Assertions.*;

/** Presentación del actor y asignación sin cambiar los contratos comerciales. */
class SalesResponsibilityPresentationTest {
    private static ApplicationServices services;
    private static UserSession admin, worker, unassigned;

    @BeforeAll static void prepare() throws Exception {
        String a = "Fixture-" + UUID.randomUUID(), w = "Fixture-" + UUID.randomUUID();
        services = InteractiveDemoData.create(InteractiveDemoData.configuration(null), a, w).services();
        admin = services.identity().authentication().createSession("admin", a).orElseThrow();
        worker = services.identity().authentication().createSession("elena.torres", w).orElseThrow();
        unassigned = services.identity().authentication().createSession("operador", w).orElseThrow();
        try { Platform.startup(() -> {}); } catch (IllegalStateException alreadyStarted) { }
        Platform.setImplicitExit(false);
    }

    private static FXMLLoader view(UserSession session) throws Exception {
        var f = new FXMLLoader(SalesResponsibilityPresentationTest.class.getResource("/com/laexclusiva/ui/fxml/sales_view.fxml"));
        f.load(); SalesController c = f.getController(); c.setAuthorizationService(services.authorization());
        c.configure(services.products(), services.inventory(), services.customers(), services.sellers(), services.sales(), session);
        return f;
    }
    private static Label label(FXMLLoader f, String id) { return (Label) f.getNamespace().get(id); }
    private static Button button(FXMLLoader f, String id) { return (Button) f.getNamespace().get(id); }
    @SuppressWarnings("unchecked") private static ComboBox<Seller> sellers(FXMLLoader f) {
        return (ComboBox<Seller>) f.getNamespace().get("sellerCombo");
    }
    @SuppressWarnings("unchecked") private static void addProduct(FXMLLoader f) {
        ((ComboBox<BeerProduct>) f.getNamespace().get("productCombo")).setValue(services.products().findById("POKER_250"));
        button(f, "addLineButton").fire();
        assertEquals(1, ((TableView<?>) f.getNamespace().get("cartTable")).getItems().size());
    }

    @Test void administratorKeepsAuthorizedSellerSelectionAndReadonlyIdentity() throws Exception {
        fx(() -> {
            var f = view(admin);
            assertEquals("admin · ID " + admin.getAuthenticatedUserId(), label(f, "authenticatedUserLabel").getText());
            assertEquals("Administrador", label(f, "authenticatedRoleLabel").getText());
            assertTrue(((Node) f.getNamespace().get("sellerSelectionPane")).isVisible());
            assertFalse(sellers(f).isDisabled());
            assertTrue(button(f, "registerSaleButton").isDisabled());
            sellers(f).getSelectionModel().selectFirst();
            assertFalse(button(f, "registerSaleButton").isDisabled());
            sellers(f).setValue(null);
            assertTrue(button(f, "registerSaleButton").isDisabled());
            assertEquals(services.sellers().getActiveSellers().size(), sellers(f).getItems().size());
            assertTrue(label(f, "sellerNoticeLabel").getText().contains("Seleccione un vendedor activo"));
            return null;
        });
    }

    @Test void workerSeesAssignedSellerWithoutAnEditableSelector() throws Exception {
        fx(() -> {
            var f = view(worker); var principal = services.authorization().currentPrincipal(worker);
            var assigned = services.sellers().getSellerById(principal.sellerId()).orElseThrow();
            assertEquals("Trabajador", label(f, "authenticatedRoleLabel").getText());
            assertTrue(label(f, "assignedSellerLabel").getText().contains(assigned.getName()));
            assertTrue(label(f, "assignedSellerLabel").getText().contains(assigned.getId()));
            assertFalse(((Node) f.getNamespace().get("sellerSelectionPane")).isManaged());
            assertTrue(sellers(f).isDisabled()); assertEquals(assigned.getId(), sellers(f).getValue().getId());
            assertFalse(button(f, "registerSaleButton").isDisabled());
            assertFalse(label(f, "sellerNoticeLabel").isVisible()); return null;
        });
    }

    private static void rejectedSaleKeepsCartKeyStockAndRecords(FXMLLoader f) {
        int count = services.sales().listAll().size();
        int stock = services.inventory().getStock("POKER_250").totalUnits();
        addProduct(f); String key = label(f, "saleOperationKeyLabel").getText();
        assertTrue(button(f, "registerSaleButton").isDisabled());
        button(f, "registerSaleButton").fire();
        assertEquals(count, services.sales().listAll().size());
        assertEquals(stock, services.inventory().getStock("POKER_250").totalUnits());
        assertEquals(key, label(f, "saleOperationKeyLabel").getText());
        assertEquals(1, ((TableView<?>) f.getNamespace().get("cartTable")).getItems().size());
    }

    @Test void missingAssignmentHasPersistentNoticeAndDoesNotWriteASale() throws Exception {
        fx(() -> {
            var f = view(unassigned);
            assertTrue(label(f, "sellerNoticeLabel").isVisible());
            assertTrue(label(f, "sellerNoticeLabel").getText().contains("no tiene vendedor asignado"));
            assertNull(sellers(f).getValue()); rejectedSaleKeepsCartKeyStockAndRecords(f);
            assertTrue(label(f, "sellerNoticeLabel").getText().contains("administrador")); return null;
        });
    }

    @Test void inactiveAssignedSellerIsExplainedAndCannotBeUsed() throws Exception {
        String id = services.authorization().currentPrincipal(worker).sellerId();
        services.sellers().setActive(id, false);
        try {
            fx(() -> {
                var f = view(worker);
                assertTrue(label(f, "sellerNoticeLabel").getText().contains("está inactivo"));
                assertTrue(label(f, "assignedSellerLabel").getText().contains("Inactivo"));
                assertNull(sellers(f).getValue()); rejectedSaleKeepsCartKeyStockAndRecords(f); return null;
            });
        } finally { services.sellers().setActive(id, true); }
    }

    @Test void workerSaleKeepsAmountsPaymentSellerAndInventoryBehavior() throws Exception {
        fx(() -> {
            var f = view(worker); int count = services.sales().listAll().size();
            int stock = services.inventory().getStock("POKER_250").totalUnits(); addProduct(f);
            BigDecimal price = services.products().priceFor("POKER_250", SalePresentation.UNIT);
            ((TextField) f.getNamespace().get("initialPaymentField")).setText(price.toPlainString());
            String key = label(f, "saleOperationKeyLabel").getText(); button(f, "registerSaleButton").fire();
            assertTrue(label(f, "messageLabel").getText().contains("Venta registrada"));
            assertEquals(count + 1, services.sales().listAll().size());
            assertEquals(stock - 1, services.inventory().getStock("POKER_250").totalUnits());
            var sale = services.sales().listAll().stream().filter(v -> label(f, "messageLabel").getText().contains(v.getId())).findFirst().orElseThrow();
            assertEquals(0, price.compareTo(sale.calculateTotal())); assertEquals(0, sale.calculateBalance().signum());
            assertEquals(services.authorization().currentPrincipal(worker).sellerId(), sale.getSeller().getId());
            assertEquals(1, sale.getPayments().size());
            assertEquals(worker.getAuthenticatedUserId(), sale.getPayments().get(0).getReceivedByUserId());
            assertNotEquals(key, label(f, "saleOperationKeyLabel").getText()); return null;
        });
    }

    @Test void sectionsRemainInsideViewportAtAllRequestedSizesForBothRoles() throws Exception {
        fx(() -> {
            for (var session : new UserSession[]{admin, worker}) for (int[] size : new int[][]{{1280,800},{800,600},{560,600}}) {
                var f = view(session); Parent root = f.getRoot(); Stage stage = new Stage();
                stage.setScene(new Scene(root, size[0], size[1])); stage.show();
                try {
                    root.applyCss(); root.layout(); assertEquals(5, root.lookupAll(".sales-section").size());
                    for (Node card : root.lookupAll(".sales-section")) {
                        var bounds = card.localToScene(card.getBoundsInLocal());
                        assertTrue(bounds.getMinX() >= 0 && bounds.getMaxX() <= size[0] + 1);
                    }
                    assertTrue(((ScrollPane) root).getContent().getLayoutBounds().getHeight() > root.getLayoutBounds().getHeight());
                } finally { stage.close(); }
            }
            return null;
        });
    }

    @Test void administratorSelectionMustRemainActiveAndAuthorized() throws Exception {
        fx(() -> {
            var f = view(admin); Seller selected = services.sellers().getActiveSellers().get(0);
            sellers(f).setValue(selected); assertFalse(button(f, "registerSaleButton").isDisabled());
            String key = label(f, "saleOperationKeyLabel").getText();
            services.sellers().setActive(selected.getId(), false);
            try {
                ((TextField) f.getNamespace().get("initialPaymentField")).setText("1");
                assertTrue(button(f, "registerSaleButton").isDisabled());
                assertEquals(key, label(f, "saleOperationKeyLabel").getText());
            } finally { services.sellers().setActive(selected.getId(), true); }
            sellers(f).setValue(null); sellers(f).setValue(selected);
            assertFalse(button(f, "registerSaleButton").isDisabled()); return null;
        });
    }

    @Test void confirmationReusesSaleAmountsAndNeverInventsABalanceForInvalidInput() throws Exception {
        fx(() -> {
            var f = view(worker); int count = services.sales().listAll().size();
            int stock = services.inventory().getStock("POKER_250").totalUnits();
            String key = label(f, "saleOperationKeyLabel").getText();
            assertEquals("Saldo fiado: —", label(f, "creditBalanceSummaryLabel").getText());
            addProduct(f);
            ComboBox<?> customer = (ComboBox<?>) f.getNamespace().get("customerCombo");
            customer.getSelectionModel().selectFirst();
            TextField payment = (TextField) f.getNamespace().get("initialPaymentField");
            payment.setText("1000");
            assertEquals("Pago inicial: $ 1.000,00", label(f, "initialPaymentSummaryLabel").getText());
            assertEquals("Saldo fiado: $ 1.500,00", label(f, "creditBalanceSummaryLabel").getText());
            payment.setText("1000.001");
            assertEquals("Pago inicial: $ 1000.001 (valor exacto)", label(f, "initialPaymentSummaryLabel").getText());
            assertEquals("Saldo fiado: $ 1499.999 (valor exacto)", label(f, "creditBalanceSummaryLabel").getText());
            payment.setText("1000");
            assertTrue(label(f, "customerSummaryLabel").getText().contains(((Customer) customer.getValue()).getName()));
            @SuppressWarnings("unchecked") ComboBox<PaymentMethod> method = (ComboBox<PaymentMethod>) f.getNamespace().get("initialPaymentMethodCombo");
            method.setValue(PaymentMethod.TRANSFERENCIA);
            assertEquals("Medio de pago seleccionado: Transferencia", label(f, "paymentMethodSummaryLabel").getText());
            payment.setText("2500");
            assertEquals("Saldo fiado: $ 0,00", label(f, "creditBalanceSummaryLabel").getText());
            for (String invalid : new String[]{"", "abc", "-1", "2501"}) {
                payment.setText(invalid);
                assertEquals("Pago inicial: —", label(f, "initialPaymentSummaryLabel").getText());
                assertEquals("Saldo fiado: —", label(f, "creditBalanceSummaryLabel").getText());
                assertTrue(label(f, "confirmationNoticeLabel").isVisible());
                assertEquals("Total: $ 2.500,00", label(f, "totalLabel").getText());
            }
            customer.getSelectionModel().clearSelection(); payment.setText("1000");
            assertEquals("Saldo fiado: —", label(f, "creditBalanceSummaryLabel").getText());
            payment.setText("2500");
            assertEquals("Saldo fiado: $ 0,00", label(f, "creditBalanceSummaryLabel").getText());
            assertEquals("Cliente: Sin seleccionar", label(f, "customerSummaryLabel").getText());
            assertEquals(key, label(f, "saleOperationKeyLabel").getText());
            assertEquals(count, services.sales().listAll().size());
            assertEquals(stock, services.inventory().getStock("POKER_250").totalUnits());
            TableView<?> cart = (TableView<?>) f.getNamespace().get("cartTable");
            cart.getSelectionModel().selectFirst(); button(f, "removeLineButton").fire();
            assertTrue(cart.getItems().isEmpty()); assertEquals("Total: $ 0,00", label(f, "totalLabel").getText());
            assertEquals("Saldo fiado: —", label(f, "creditBalanceSummaryLabel").getText());
            return null;
        });
    }

    @Test void cartPresentationLabelsAreSpanishWithoutChangingAmountsOrCodes() throws Exception {
        fx(() -> {
            var f = view(worker);
            @SuppressWarnings("unchecked") ComboBox<BeerProduct> products = (ComboBox<BeerProduct>) f.getNamespace().get("productCombo");
            products.setValue(services.products().findById("POKER_250"));
            @SuppressWarnings("unchecked") ComboBox<SalePresentation> presentation = (ComboBox<SalePresentation>) f.getNamespace().get("presentationCombo");
            BigDecimal total = BigDecimal.ZERO;
            for (SalePresentation p : new SalePresentation[]{SalePresentation.UNIT, SalePresentation.HALF_BASKET, SalePresentation.FULL_BASKET}) {
                presentation.setValue(p); button(f, "addLineButton").fire();
                total = total.add(services.products().priceFor("POKER_250", p));
            }
            var column = (TableColumn<?, ?>) f.getNamespace().get("cartPresentationColumn");
            assertEquals("Unidad", column.getCellData(0));
            assertEquals("Media canasta", column.getCellData(1));
            assertEquals("Canasta completa", column.getCellData(2));
            var format = java.text.NumberFormat.getNumberInstance(java.util.Locale.forLanguageTag("es-CO"));
            format.setMinimumFractionDigits(2); format.setMaximumFractionDigits(2);
            assertEquals("Total: $ " + format.format(total), label(f, "totalLabel").getText());
            assertEquals("HALF_BASKET", SalePresentation.HALF_BASKET.code()); return null;
        });
    }

    private static <T> T fx(Callable<T> work) throws Exception {
        FutureTask<T> task = new FutureTask<>(work); Platform.runLater(task); return task.get(30, TimeUnit.SECONDS);
    }
}
