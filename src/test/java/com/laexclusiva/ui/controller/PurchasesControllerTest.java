package com.laexclusiva.ui.controller;

import com.laexclusiva.model.BeerProduct;
import com.laexclusiva.model.ContainerType;
import com.laexclusiva.model.GoodsReceipt;
import com.laexclusiva.model.SalePresentation;
import com.laexclusiva.model.UserRole;
import com.laexclusiva.model.UserSession;
import com.laexclusiva.persistence.jdbc.JdbcPersistenceException;
import com.laexclusiva.persistence.jdbc.TransactionBoundary;
import com.laexclusiva.repository.InMemoryGoodsReceiptRepository;
import com.laexclusiva.repository.InMemoryInventoryRepository;
import com.laexclusiva.repository.InMemoryProductRepository;
import com.laexclusiva.repository.InMemoryPurchaseOrderRepository;
import com.laexclusiva.repository.InMemoryStockMovementRepository;
import com.laexclusiva.repository.InMemorySupplierRepository;
import com.laexclusiva.service.GoodsReceiptService;
import com.laexclusiva.service.ProductService;
import com.laexclusiva.service.PurchaseOrderService;
import com.laexclusiva.service.SupplierService;
import com.laexclusiva.testutil.IdentityTestFixture;
import com.laexclusiva.ui.ApplicationServices;
import java.math.BigDecimal;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import javafx.application.Platform;
import javafx.fxml.FXMLLoader;
import javafx.scene.control.Button;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Label;
import javafx.scene.control.TableView;
import javafx.scene.control.TextField;
import javafx.scene.layout.BorderPane;
import javafx.scene.control.ScrollPane;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/** Verifica las acciones JavaFX con servicios reales y repositorios en memoria. */
class PurchasesControllerTest {
    @BeforeAll
    static void startJavaFxToolkit() {
        try {
            Platform.startup(() -> {});
        } catch (IllegalStateException alreadyStarted) {
            // El resto de pruebas de interfaz comparte el mismo toolkit.
        }
        Platform.setImplicitExit(false);
    }

    @Test
    void loadsViewAndEmitsOrderWithoutStockThenReceivesInTwoSteps() throws Exception {
        onFxThread(() -> {
            Fixture fixture = new Fixture();
            FXMLLoader view = fixture.load(fixture.admin);
            assertNotNull(PurchasesController.load(fixture.suppliers, fixture.orders, fixture.receipts,
                    fixture.products, fixture.admin, fixture.identity.authorization()));
            createOrder(view);
            assertTrue(message(view, "messageLabel").contains("Pedido creado"));
            assertTrue(fixture.inventory.findAll().isEmpty());
            openOrder(view);
            queueReceipt(view, "2");
            button(view, "receiveButton").fire();
            assertTrue(message(view, "receiptMessageLabel").contains("Recepción confirmada"));
            assertTrue(message(view, "selectedOrderLabel").contains("Recepción parcial"));
            assertEquals(76, fixture.stock());
            queueReceipt(view, "2");
            button(view, "receiveButton").fire();
            assertTrue(message(view, "selectedOrderLabel").contains("Recibido"));
            assertEquals(152, fixture.stock());
            button(view, "refreshHistoryButton").fire();
            assertEquals(2, table(view, "historyTable").getItems().size());
            assertEquals(2, fixture.movements.findAll().size());
            return null;
        });
    }

    @Test
    void mainMenuOpensPurchasesUsingTheApplicationComposition() throws Exception {
        onFxThread(() -> {
            ApplicationServices services = ApplicationServices.create(ApplicationServices.MEMORY_MODE, java.util.Map.of());
            String password = "Purchases-Navigation-Only-2026";
            assertTrue(services.identity().bootstrapInitialAdministrator("navigation-admin", password));
            var session = services.identity().authentication().createSession("navigation-admin", password).orElseThrow();
            FXMLLoader main = new FXMLLoader(PurchasesControllerTest.class.getResource(
                    "/com/laexclusiva/ui/fxml/main_menu_view.fxml"));
            main.load();
            MainController controller = main.getController();
            controller.setApplicationServices(services);
            controller.initSession(session);

            Button purchases = (Button) main.getNamespace().get("btnPurchases");
            assertFalse(purchases.isDisable());
            purchases.fire();

            BorderPane root = (BorderPane) main.getRoot();
            assertInstanceOf(ScrollPane.class, root.getCenter(),
                    "El menú debe sustituir el panel central por la vista real de compras.");
            assertEquals("", ((Label) main.getNamespace().get("navigationMessage")).getText());
            return null;
        });
    }

    @Test
    void workerCanReadButCannotUseWriteControls() throws Exception {
        onFxThread(() -> {
            Fixture fixture = new Fixture();
            FXMLLoader view = fixture.load(fixture.worker);
            for (String id : List.of("createSupplierButton", "toggleSupplierButton", "createOrderButton",
                    "addOrderLineButton", "addReceiptLineButton", "receiveButton")) {
                assertTrue(button(view, id).isDisabled(), id);
                button(view, id).fire();
            }
            assertFalse(button(view, "refreshButton").isDisabled());
            assertEquals(1, table(view, "suppliersTable").getItems().size());
            assertTrue(fixture.orders.findAll(fixture.admin).isEmpty());
            return null;
        });
    }

    @Test
    void keepsConfirmationWhenOnlyTheRefreshFails() throws Exception {
        onFxThread(() -> {
            Fixture fixture = new Fixture();
            FXMLLoader view = fixture.load(fixture.admin);
            fixture.failCatalogRefresh = true;
            createOrder(view);
            String orderMessage = message(view, "messageLabel");
            assertTrue(orderMessage.contains("Pedido creado"));
            assertTrue(orderMessage.contains("No se pudo actualizar la vista"));
            assertFalse(orderMessage.contains("Resultado incierto"));
            assertTrue(fixture.inventory.findAll().isEmpty());
            fixture.failCatalogRefresh = false;
            button(view, "refreshButton").fire();

            openOrder(view);
            queueReceipt(view, "2");
            fixture.failCatalogRefresh = true;
            button(view, "receiveButton").fire();
            String receiptMessage = message(view, "receiptMessageLabel");
            assertTrue(receiptMessage.contains("Recepción confirmada"));
            assertTrue(receiptMessage.contains("No se pudo actualizar la vista"));
            assertEquals("", message(view, "receiptKeyLabel"));
            assertEquals(76, fixture.stock());
            return null;
        });
    }

    @Test
    void retriesUncertainCommitWithOriginalKeyAndQuantities() throws Exception {
        onFxThread(() -> {
            Fixture fixture = new Fixture();
            FXMLLoader view = fixture.load(fixture.admin);
            createOrder(view);
            openOrder(view);
            queueReceipt(view, "4");
            fixture.boundary.loseNextReceiptResponse = true;
            button(view, "receiveButton").fire();
            assertTrue(message(view, "receiptMessageLabel").contains("Resultado incierto"));
            var order = fixture.orders.findAll(fixture.admin).get(0);
            GoodsReceipt committed = fixture.receipts.findByPurchaseOrderId(fixture.admin, order.id()).get(0);
            assertTrue(message(view, "receiptKeyLabel").contains(committed.idempotencyKey()));
            assertTrue(button(view, "addReceiptLineButton").isDisabled());
            text(view, "receiptBaskets").setText("1");
            button(view, "refreshButton").fire();
            assertFalse(button(view, "receiveButton").isDisabled());
            assertTrue(message(view, "receiptMessageLabel").contains("Resultado incierto"));
            button(view, "receiveButton").fire();
            assertTrue(message(view, "receiptMessageLabel").contains("Recepción confirmada"));
            assertEquals("", message(view, "receiptKeyLabel"));
            assertEquals(152, fixture.stock());
            assertEquals(List.of(committed), fixture.receipts.findByPurchaseOrderId(fixture.admin, order.id()));
            assertEquals(1, fixture.movements.findAll().size());
            return null;
        });
    }

    @Test void supplierSelectionEditingAndActivationStaySeparateFromOrders() throws Exception {
        onFxThread(() -> {
            Fixture f = new Fixture(); var v = f.load(f.admin);
            var second = f.suppliers.create(f.admin, "Distribuciones del Norte", "900001", "Contacto local");
            button(v,"refreshButton").fire();
            @SuppressWarnings("unchecked") ComboBox<com.laexclusiva.model.Supplier> combo=(ComboBox<com.laexclusiva.model.Supplier>)v.getNamespace().get("supplierCombo");
            combo.getSelectionModel().selectFirst();String first=message(v,"supplierInfoLabel");combo.setValue(second);
            assertNotEquals(first,message(v,"supplierInfoLabel"));assertTrue(message(v,"supplierInfoLabel").contains(second.name()));
            table(v,"suppliersTable").getSelectionModel().select(1);text(v,"supplierName").setText("Distribuciones del Oriente");
            button(v,"updateSupplierButton").fire();assertEquals("Distribuciones del Oriente",f.suppliers.findById(f.admin,second.id()).orElseThrow().name());
            table(v,"suppliersTable").getSelectionModel().select(1);button(v,"toggleSupplierButton").fire();
            assertFalse(f.suppliers.findById(f.admin,second.id()).orElseThrow().active());
            assertFalse(combo.getItems().stream().anyMatch(s->s.id().equals(second.id())));assertTrue(f.orders.findAll(f.admin).isEmpty());return null;
        });
    }

    @Test void draftLinesCanBeModifiedRemovedAndRejectOverflow() throws Exception {
        onFxThread(() -> {Fixture f=new Fixture();var v=f.load(f.admin);
            ((ComboBox<?>)v.getNamespace().get("productCombo")).getSelectionModel().selectFirst();text(v,"orderBaskets").setText("1");text(v,"orderLoose").setText("2");button(v,"addOrderLineButton").fire();
            assertEquals(1,table(v,"draftOrderTable").getItems().size());table(v,"draftOrderTable").getSelectionModel().selectFirst();
            text(v,"orderBaskets").setText("2");text(v,"orderLoose").setText("1");button(v,"updateOrderLineButton").fire();
            assertTrue(message(v,"orderSummaryLabel").contains("77 unidades"));
            text(v,"orderBaskets").setText(Integer.toString(Integer.MAX_VALUE));button(v,"addOrderLineButton").fire();
            assertEquals(1,table(v,"draftOrderTable").getItems().size());assertTrue(message(v,"messageLabel").contains("demasiado grande"));
            button(v,"removeOrderLineButton").fire();
            assertTrue(table(v,"draftOrderTable").getItems().isEmpty());return null;});
    }

    @Test void cancellingOrderConfirmationDoesNotWrite() throws Exception {
        onFxThread(() -> {Fixture f=new Fixture();var v=f.load(f.admin);PurchasesController c=v.getController();c.setConfirmation((t,s)->false);
            createOrder(v);assertTrue(f.orders.findAll(f.admin).isEmpty());assertTrue(f.inventory.findAll().isEmpty());
            assertEquals(1,table(v,"draftOrderTable").getItems().size());return null;});
    }

    @Test void cancellingReceiptAndCancellationDialogsDoesNotWrite() throws Exception {
        onFxThread(() -> {Fixture f=new Fixture();var v=f.load(f.admin);createOrder(v);openOrder(v);queueReceipt(v,"2");
            PurchasesController c=v.getController();c.setConfirmation((t,s)->false);button(v,"receiveButton").fire();button(v,"cancelOrderButton").fire();
            assertTrue(f.inventory.findAll().isEmpty());assertTrue(f.movements.findAll().isEmpty());assertEquals(com.laexclusiva.model.PurchaseOrderStatus.PENDING,f.orders.findAll(f.admin).get(0).status());return null;});
    }

    @Test void cancellingPartialOrderPreservesReceivedStockAndClosedOrdersCannotCancel() throws Exception {
        onFxThread(() -> {Fixture f=new Fixture();var v=f.load(f.admin);createOrder(v);openOrder(v);queueReceipt(v,"2");button(v,"receiveButton").fire();
            assertEquals(76,f.stock());button(v,"cancelOrderButton").fire();assertEquals(76,f.stock());assertEquals(1,f.movements.findAll().size());
            assertEquals(com.laexclusiva.model.PurchaseOrderStatus.CANCELLED,f.orders.findAll(f.admin).get(0).status());assertTrue(button(v,"cancelOrderButton").isDisabled());assertTrue(button(v,"receiveButton").isDisabled());return null;});
    }

    @Test void cancelledQuantitiesAreNotPresentedAsReceivable() throws Exception {
        onFxThread(() -> {Fixture f=new Fixture();var v=f.load(f.admin);createOrder(v);openOrder(v);queueReceipt(v,"2");button(v,"receiveButton").fire();button(v,"cancelOrderButton").fire();
            TableView<?> lines=table(v,"orderLinesTable");
            assertEquals(0,lines.getColumns().stream().filter(c->c.getText().equals("Por recibir")).findFirst().orElseThrow().getCellData(0));
            assertEquals(76,lines.getColumns().stream().filter(c->c.getText().equals("No recibidas (canceladas)")).findFirst().orElseThrow().getCellData(0));
            assertEquals(76,((com.laexclusiva.model.PurchaseOrderLine)lines.getItems().get(0)).pendingEquivalentUnits());
            assertTrue(message(v,"selectedOrderLabel").contains("no están pendientes de recepción"));assertEquals(76,f.stock());return null;});
    }

    @Test void historicalCapacityAndOverReceiptArePresentedWithoutChangingRules() throws Exception {
        onFxThread(() -> {Fixture f=new Fixture();var v=f.load(f.admin);createOrder(v);
            var replacement=new BeerProduct("P38","Referencia actualizada",330,30,ContainerType.NON_RETURNABLE_CAN,null);
            for (SalePresentation presentation : List.of(SalePresentation.UNIT,SalePresentation.HALF_BASKET,SalePresentation.FULL_BASKET)) replacement.definePrice(presentation,BigDecimal.ONE);
            f.replacement = replacement;
            button(v,"refreshButton").fire();openOrder(v);queueReceipt(v,"5");assertTrue(table(v,"draftReceiptTable").getItems().isEmpty());
            assertTrue(message(v,"receiptMessageLabel").contains("supera"));queueReceipt(v,"2");assertTrue(message(v,"receiptSummaryLabel").contains("38 u/canasta histórica"));button(v,"receiveButton").fire();assertEquals(76,f.stock());return null;});
    }

    @Test void revokedSessionDuringConfirmationCannotEmitOrReceive() throws Exception {
        onFxThread(() -> {Fixture f=new Fixture();var v=f.load(f.admin);PurchasesController c=v.getController();
            c.setConfirmation((t,s)->{f.admin.invalidate();return true;});createOrder(v);assertTrue(f.inventory.findAll().isEmpty());
            assertTrue(f.orderRepository.findAll().isEmpty(),"Una sesión revocada durante la confirmación no debe crear el pedido");
            assertTrue(message(v,"messageLabel").contains("permiso"));return null;});
        onFxThread(() -> {Fixture f=new Fixture();var v=f.load(f.admin);createOrder(v);openOrder(v);queueReceipt(v,"1");PurchasesController c=v.getController();
            c.setConfirmation((t,s)->{f.admin.invalidate();return true;});button(v,"receiveButton").fire();assertTrue(f.inventory.findAll().isEmpty());return null;});
    }

    @Test void uncertainCompleteReceiptSurvivesQueryFailureFilteringAndChangedFields() throws Exception {
        onFxThread(() -> {Fixture f=new Fixture();var v=f.load(f.admin);createOrder(v);openOrder(v);queueReceipt(v,"4");text(v,"receiptNotes").setText("Entrega completa");
            f.boundary.loseNextReceiptResponse=true;button(v,"receiveButton").fire();String key=message(v,"receiptKeyLabel");String summary=message(v,"receiptSummaryLabel");
            f.failCatalogRefresh=true;button(v,"refreshButton").fire();assertEquals(key,message(v,"receiptKeyLabel"));assertEquals(summary,message(v,"receiptSummaryLabel"));assertFalse(button(v,"receiveButton").isDisabled());
            assertTrue(table(v,"ordersTable").getItems().isEmpty());assertTrue(button(v,"createOrderButton").isDisabled());
            text(v,"receiptNotes").setText("Texto posterior");text(v,"receiptBaskets").setText("1");
            f.failCatalogRefresh=false;@SuppressWarnings("unchecked") ComboBox<String> filter=(ComboBox<String>)v.getNamespace().get("statusFilter");filter.setValue("Pendiente");
            assertTrue(table(v,"ordersTable").getItems().isEmpty());
            assertTrue(message(v,"receiptEvidenceLabel").contains("El intento sigue incierto"));
            assertTrue(message(v,"receiptEvidenceLabel").contains("Reintentar recepción"));
            assertEquals(key,message(v,"receiptKeyLabel"));button(v,"receiveButton").fire();
            var order=f.orders.findAll(f.admin).get(0);var history=f.receipts.findByPurchaseOrderId(f.admin,order.id());assertEquals(1,history.size());assertEquals("Entrega completa",history.get(0).notes());
            assertEquals(152,f.stock());assertEquals(1,f.movements.findAll().size());assertEquals("",message(v,"receiptKeyLabel"));return null;});
    }

    @Test void filteredReadCannotUnlockUncertainOrderCreation() throws Exception {
        onFxThread(() -> {Fixture f=new Fixture();var v=f.load(f.admin);f.boundary.loseNextOrderResponse=true;createOrder(v);
            @SuppressWarnings("unchecked") ComboBox<String> filter=(ComboBox<String>)v.getNamespace().get("statusFilter");filter.setValue("Recibido");
            assertTrue(table(v,"ordersTable").getItems().isEmpty());assertTrue(button(v,"verifyUncertainButton").isDisabled());
            Button verify=button(v,"verifyUncertainButton");verify.getOnAction().handle(new javafx.event.ActionEvent(verify,verify));
            assertTrue(button(v,"createOrderButton").isDisabled());assertEquals(1,f.orderRepository.findAll().size());
            f.failCatalogRefresh=true;filter.setValue("Todos");assertTrue(verify.isDisabled());
            f.failCatalogRefresh=false;button(v,"refreshButton").fire();assertEquals(1,table(v,"ordersTable").getItems().size());assertFalse(verify.isDisabled());
            PurchasesController c=v.getController();c.setConfirmation((t,s)->false);verify.fire();assertTrue(button(v,"createOrderButton").isDisabled());
            c.setConfirmation((t,s)->true);verify.fire();assertFalse(button(v,"createOrderButton").isDisabled());assertEquals(1,f.orderRepository.findAll().size());return null;});
    }

    @Test void failedQueriesAndAnotherSelectionCannotReplaceReceiptIntent() throws Exception {
        onFxThread(() -> {Fixture f=new Fixture();var v=f.load(f.admin);createOrder(v);openOrder(v);queueReceipt(v,"4");text(v,"receiptNotes").setText("Notas originales");
            f.boundary.loseNextReceiptResponse=true;button(v,"receiveButton").fire();String key=message(v,"receiptKeyLabel"),summary=message(v,"receiptSummaryLabel");
            var other=f.orders.create(f.admin,f.suppliers.findActive(f.admin).get(0).id(),"Otro pedido",List.of(new PurchaseOrderService.OrderLineRequest("P38",1,0)));
            f.failCatalogRefresh=true;button(v,"refreshButton").fire();assertEquals(key,message(v,"receiptKeyLabel"));assertEquals(summary,message(v,"receiptSummaryLabel"));
            f.failCatalogRefresh=false;button(v,"refreshButton").fire();table(v,"ordersTable").getSelectionModel().selectLast();
            Button detail=button(v,"detailButton");detail.getOnAction().handle(new javafx.event.ActionEvent(detail,detail));
            assertEquals(key,message(v,"receiptKeyLabel"));assertEquals(summary,message(v,"receiptSummaryLabel"));button(v,"receiveButton").fire();
            assertTrue(f.receipts.findByPurchaseOrderId(f.admin,other.order().id()).isEmpty());assertEquals(152,f.stock());assertEquals(1,f.movements.findAll().size());return null;});
    }

    @Test void emissionConfirmationHasOneStockNoticeAndCancelsWithoutWriting() throws Exception {
        onFxThread(() -> {Fixture f=new Fixture();var v=f.load(f.admin);PurchasesController c=v.getController();int[] calls={0};
            c.setConfirmation((t,s)->{calls[0]++;String notice="Emitir no aumenta existencias";assertTrue(s.contains(notice));assertEquals(s.indexOf(notice),s.lastIndexOf(notice));return false;});
            createOrder(v);assertEquals(1,calls[0]);assertTrue(f.orderRepository.findAll().isEmpty());return null;});
    }

    @Test void multiProductSummariesFillAvailableWidthAtRequestedSizes() throws Exception {
        onFxThread(() -> {Fixture f=new Fixture();var second=new BeerProduct("P24","Otra bebida",500,24,ContainerType.NON_RETURNABLE_CAN,null);
            for(var p:List.of(SalePresentation.UNIT,SalePresentation.HALF_BASKET,SalePresentation.FULL_BASKET))second.definePrice(p,BigDecimal.ONE);f.products.register(second);
            for(var actor:List.of(f.admin,f.worker))for(int[] size:new int[][]{{1280,800},{800,600},{560,600}}){var v=f.load(actor);PurchasesController c=v.getController();c.setConfirmation((t,s)->false);
                if(actor==f.admin){
                    @SuppressWarnings("unchecked") ComboBox<BeerProduct> combo=(ComboBox<BeerProduct>)v.getNamespace().get("productCombo");
                    combo.setValue(combo.getItems().stream().filter(p->p.getId().equals("P38")).findFirst().orElseThrow());text(v,"orderBaskets").setText("1");button(v,"addOrderLineButton").fire();
                    combo.setValue(combo.getItems().stream().filter(p->p.getId().equals("P24")).findFirst().orElseThrow());text(v,"orderBaskets").setText("2");button(v,"addOrderLineButton").fire();
                    assertTrue(message(v,"orderSummaryLabel").contains("Otra bebida 500 ml"));assertTrue(message(v,"orderSummaryLabel").contains("Producto ficticio 330 ml"));}
                javafx.stage.Stage stage=new javafx.stage.Stage();stage.setScene(new javafx.scene.Scene(v.getRoot(),size[0],size[1]));stage.show();
                try{javafx.scene.Parent root=v.getRoot();root.applyCss();root.layout();for(String id:List.of("orderSummaryLabel","receiptSummaryLabel")){Label label=(Label)v.getNamespace().get(id);
                    javafx.scene.layout.Region parent=(javafx.scene.layout.Region)label.getParent();double available=parent.getWidth()-parent.getInsets().getLeft()-parent.getInsets().getRight();
                    assertTrue(label.getWidth()>=available-1,id+" no aprovecha el ancho disponible: "+label.getWidth()+" / "+available);assertTrue(label.getWidth()<=size[0]);}
                    assertEquals(actor==f.worker,button(v,"createOrderButton").isDisabled());
                }finally{stage.close();}}
            assertTrue(f.orderRepository.findAll().isEmpty());return null;});
    }

    @Test void uncertainOrderCreationRequiresExplicitReadAndAcknowledgement() throws Exception {
        onFxThread(() -> {Fixture f=new Fixture();var v=f.load(f.admin);f.boundary.loseNextOrderResponse=true;createOrder(v);
            assertTrue(message(v,"messageLabel").contains("Resultado incierto"));assertEquals(1,f.orders.findAll(f.admin).size());
            assertTrue(button(v,"verifyUncertainButton").isDisabled());
            Button create=button(v,"createOrderButton");create.getOnAction().handle(new javafx.event.ActionEvent(create,create));assertEquals(1,f.orders.findAll(f.admin).size());
            button(v,"refreshButton").fire();assertTrue(create.isDisabled());button(v,"verifyUncertainButton").fire();assertFalse(create.isDisabled());assertEquals(1,f.orders.findAll(f.admin).size());return null;});
    }

    @Test void uncertainSupplierCreationIsNotAutomaticallyRepeated() throws Exception {
        onFxThread(() -> {Fixture f=new Fixture();var v=f.load(f.admin);f.boundary.loseNextSupplierResponse=true;text(v,"supplierName").setText("Distribuidora Central");button(v,"createSupplierButton").fire();
            assertEquals(2,f.suppliers.findAll(f.admin).size());assertTrue(button(v,"createSupplierButton").isDisabled());
            button(v,"refreshButton").fire();assertEquals(2,f.suppliers.findAll(f.admin).size());assertTrue(button(v,"createSupplierButton").isDisabled());return null;});
    }

    private static void createOrder(FXMLLoader view) {
        ((ComboBox<?>) view.getNamespace().get("supplierCombo")).getSelectionModel().selectFirst();
        ((ComboBox<?>) view.getNamespace().get("productCombo")).getSelectionModel().selectFirst();
        text(view, "orderBaskets").setText("4");
        assertTrue(message(view, "equivalenceLabel").contains("152"));
        button(view, "addOrderLineButton").fire();
        button(view, "createOrderButton").fire();
    }

    private static void openOrder(FXMLLoader view) {
        table(view, "ordersTable").getSelectionModel().selectFirst();
        button(view, "detailButton").fire();
    }

    private static void queueReceipt(FXMLLoader view, String baskets) {
        table(view, "orderLinesTable").getSelectionModel().selectFirst();
        text(view, "receiptBaskets").setText(baskets);
        button(view, "addReceiptLineButton").fire();
    }

    private static Button button(FXMLLoader view, String id) {
        return (Button) view.getNamespace().get(id);
    }

    private static TextField text(FXMLLoader view, String id) {
        return (TextField) view.getNamespace().get(id);
    }

    private static TableView<?> table(FXMLLoader view, String id) {
        return (TableView<?>) view.getNamespace().get(id);
    }

    private static String message(FXMLLoader view, String id) {
        return ((Label) view.getNamespace().get(id)).getText();
    }

    private static <T> T onFxThread(Callable<T> operation) throws Exception {
        FutureTask<T> task = new FutureTask<>(operation);
        Platform.runLater(task);
        return task.get(15, TimeUnit.SECONDS);
    }

    private static final class Fixture {
        private final IdentityTestFixture identity = new IdentityTestFixture();
        private final UserSession admin = identity.issue(UserRole.ADMINISTRATOR).session();
        private final UserSession worker = identity.issue(UserRole.WORKER).session();
        private final InMemoryProductRepository catalog = new InMemoryProductRepository();
        private final InMemoryInventoryRepository inventory = new InMemoryInventoryRepository();
        private final InMemoryStockMovementRepository movements = new InMemoryStockMovementRepository();
        private final InMemoryPurchaseOrderRepository orderRepository = new InMemoryPurchaseOrderRepository();
        private final TestBoundary boundary = new TestBoundary();
        private boolean failCatalogRefresh;
        private BeerProduct replacement;
        private final ProductService products = new ProductService(catalog) {
            @Override public BeerProduct findById(String id) {
                return replacement != null && replacement.getId().equals(id) ? replacement.copy() : super.findById(id);
            }
            @Override
            public List<BeerProduct> listAll() {
                if (failCatalogRefresh) throw new JdbcPersistenceException("Fallo de lectura simulado.");
                return replacement == null ? super.listAll() : List.of(replacement.copy());
            }
        };
        private final SupplierService suppliers;
        private final PurchaseOrderService orders;
        private final GoodsReceiptService receipts;

        private Fixture() {
            var product = new BeerProduct("P38", "Producto ficticio", 330, 38,
                    ContainerType.NON_RETURNABLE_CAN, null);
            for (SalePresentation presentation : List.of(
                    SalePresentation.UNIT, SalePresentation.HALF_BASKET, SalePresentation.FULL_BASKET)) {
                product.definePrice(presentation, BigDecimal.ONE);
            }
            products.register(product);
            var supplierRepository = new InMemorySupplierRepository();
            var authorization = identity.authorization();
            suppliers = new SupplierService(supplierRepository, authorization, boundary);
            orders = new PurchaseOrderService(orderRepository, supplierRepository, products, authorization, boundary,
                    identity.users());
            receipts = new GoodsReceiptService(orderRepository, new InMemoryGoodsReceiptRepository(), products,
                    authorization, boundary, inventory, movements, identity.users());
            suppliers.create(admin, "Proveedor ficticio", null, null);
        }

        private FXMLLoader load(UserSession session) throws Exception {
            var loader = new FXMLLoader(PurchasesControllerTest.class.getResource(
                    "/com/laexclusiva/ui/fxml/purchases_view.fxml"));
            loader.load();
            PurchasesController controller = loader.getController();
            controller.setConfirmation((title, summary) -> true);
            controller.configure(suppliers, orders, receipts, products, session, identity.authorization());
            return loader;
        }

        private int stock() {
            return inventory.findByProductId("P38").orElseThrow().totalUnits();
        }
    }

    private static final class TestBoundary implements TransactionBoundary {
        private boolean loseNextReceiptResponse;
        private boolean loseNextOrderResponse, loseNextSupplierResponse;

        @Override
        public <T> T inTransaction(Supplier<T> operation) {
            T result = operation.get();
            if (loseNextOrderResponse && result instanceof com.laexclusiva.repository.PurchaseOrderRepository.OrderWithLines) {
                loseNextOrderResponse=false;throw new JdbcPersistenceException("Respuesta de pedido perdida.");
            }
            if (loseNextSupplierResponse && result instanceof com.laexclusiva.model.Supplier) {
                loseNextSupplierResponse=false;throw new JdbcPersistenceException("Respuesta de proveedor perdida.");
            }
            if (loseNextReceiptResponse && result instanceof GoodsReceipt) {
                loseNextReceiptResponse = false;
                throw new JdbcPersistenceException("Respuesta de confirmación perdida.");
            }
            return result;
        }
    }
}
