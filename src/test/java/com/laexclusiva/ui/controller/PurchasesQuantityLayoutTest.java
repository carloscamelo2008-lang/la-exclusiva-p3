package com.laexclusiva.ui.controller;

import com.laexclusiva.model.*;
import com.laexclusiva.repository.*;
import com.laexclusiva.service.*;
import com.laexclusiva.testutil.IdentityTestFixture;
import java.math.BigDecimal;
import java.util.List;
import java.util.concurrent.*;
import javafx.application.Platform;
import javafx.fxml.FXMLLoader;
import javafx.scene.Scene;
import javafx.scene.control.*;
import javafx.scene.text.Text;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

/** Regresión de geometría con fuentes de distinta anchura; no sustituye la prueba visual existente. */
class PurchasesQuantityLayoutTest {
    @BeforeAll static void start() {
        try { Platform.startup(() -> {}); } catch (IllegalStateException alreadyRunning) { }
        Platform.setImplicitExit(false);
    }

    @Test void quantityPromptsFitForBothRolesAcrossSizesAndFontMetrics() throws Exception {
        FutureTask<Void> task = new FutureTask<>(() -> {
            var identity = new IdentityTestFixture();
            var admin = identity.issue(UserRole.ADMINISTRATOR).session();
            var worker = identity.issue(UserRole.WORKER).session();
            var products = new ProductService(new InMemoryProductRepository());
            var product = new BeerProduct("Q24", "Referencia de revisión", 330, 24, ContainerType.NON_RETURNABLE_CAN, null);
            for (var p : List.of(SalePresentation.UNIT, SalePresentation.HALF_BASKET, SalePresentation.FULL_BASKET)) product.definePrice(p, BigDecimal.ONE);
            products.register(product);
            var purchases = PurchasesModuleFactory.inMemory(products, new InMemoryInventoryRepository(),
                    new InMemoryStockMovementRepository(), identity.authorization(), identity.users());
            var supplier = purchases.suppliers().create(admin, "Proveedor aislado", null, null);
            purchases.orders().create(admin, supplier.id(), null, List.of(new PurchaseOrderService.OrderLineRequest("Q24", 2, 0)));
            var checks = new java.util.ArrayList<org.junit.jupiter.api.function.Executable>();
            for (var actor : List.of(admin, worker)) for (int[] size : new int[][]{{560,600},{800,600},{1280,800}})
                for (String family : List.of("System", "SansSerif", "Serif", "Monospaced")) for (int points : new int[]{13,16}) {
                    var loader = new FXMLLoader(getClass().getResource("/com/laexclusiva/ui/fxml/purchases_view.fxml"));
                    javafx.scene.Parent root = loader.load();
                    PurchasesController controller = loader.getController();
                    controller.configure(purchases.suppliers(), purchases.orders(), purchases.receipts(), products, actor, identity.authorization());
                    ((TableView<?>)loader.getNamespace().get("ordersTable")).getSelectionModel().selectFirst();
                    ((Button)loader.getNamespace().get("detailButton")).fire();
                    root.setStyle("-fx-font-family: '" + family + "'; -fx-font-size: " + points + "px;");
                    new Scene(root, size[0], size[1]); root.applyCss(); root.layout();
                    for (String id : List.of("orderBaskets", "orderLoose", "receiptBaskets", "receiptLoose")) {
                        TextField field = (TextField)loader.getNamespace().get(id);
                        Text prompt = new Text(field.getPromptText()); prompt.setFont(field.getFont());
                        double available = field.getWidth() - field.getInsets().getLeft() - field.getInsets().getRight();
                        double required = prompt.getLayoutBounds().getWidth() + 4;
                        String context = id + " " + size[0] + "px " + field.getFont() + " requerido=" + required + " disponible=" + available;
                        System.out.println("QUANTITY_METRICS " + (actor == admin ? "ADMINISTRATOR" : "WORKER") + " " + context);
                        checks.add(() -> assertTrue(required <= available, context));
                        var bounds = field.localToScene(field.getBoundsInLocal());
                        checks.add(() -> assertTrue(bounds.getMinX() >= 0 && bounds.getMaxX() <= size[0] + .5, context));
                        assertEquals(actor == worker, field.isDisabled(), "La métrica no cambia el permiso: " + id);
                    }
                }
            assertAll(checks);
            return null;
        });
        Platform.runLater(task); task.get(30, TimeUnit.SECONDS);
    }
}
