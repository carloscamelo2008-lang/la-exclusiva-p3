package com.laexclusiva.ui.controller;

import com.laexclusiva.demo.InteractiveDemoData;
import com.laexclusiva.model.*;
import com.laexclusiva.service.*;
import com.laexclusiva.ui.ApplicationServices;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.*;
import java.util.concurrent.*;
import javafx.application.Platform;
import javafx.fxml.FXMLLoader;
import javafx.scene.*;
import javafx.scene.control.*;
import javafx.stage.Stage;
import org.junit.jupiter.api.*;
import static org.junit.jupiter.api.Assertions.*;

/** Fixtures aislados; no crea obligaciones generales ni modifica servicios. */
class PortfolioPresentationTest {
    private static ApplicationServices s;
    private static UserSession admin, worker, revocable;
    @BeforeAll static void start() throws Exception {
        String a="Fixture-"+UUID.randomUUID(), w="Fixture-"+UUID.randomUUID();
        s=InteractiveDemoData.create(InteractiveDemoData.configuration(null),a,w).services();
        admin=s.identity().authentication().createSession("admin",a).orElseThrow();
        worker=s.identity().authentication().createSession("elena.torres",w).orElseThrow();
        revocable=s.identity().authentication().createSession("elena.torres",w).orElseThrow();
        try { Platform.startup(()->{}); } catch (IllegalStateException alreadyStarted) { }
        Platform.setImplicitExit(false);
    }
    private static FXMLLoader view(UserSession actor, SalesWorkflow sales, CustomerGeneralDebtWorkflow general) throws Exception {
        var f=new FXMLLoader(PortfolioPresentationTest.class.getResource("/com/laexclusiva/ui/fxml/portfolio_view.fxml"));
        f.load(); PortfolioController c=f.getController(); c.setAuthorizationService(s.authorization());
        c.setGeneralObligationsQuery(s.generalObligations().orElseThrow()::findByCustomer); c.configure(s.customers(),sales,general,actor); c.showPortfolio(s.customers().getAllCustomers()); return f;
    }
    private static FXMLLoader view(UserSession actor)throws Exception { return view(actor,s.sales(),s.generalDebt()); }
    @SuppressWarnings("unchecked") private static <T> TableView<T> table(FXMLLoader f,String id){return (TableView<T>)f.getNamespace().get(id);}
    private static Label label(FXMLLoader f,String id){return (Label)f.getNamespace().get(id);}
    private static Button button(FXMLLoader f,String id){return (Button)f.getNamespace().get(id);}
    private static TextField text(FXMLLoader f,String id){return (TextField)f.getNamespace().get(id);}
    @SuppressWarnings("unchecked") private static ComboBox<Customer> customers(FXMLLoader f){return (ComboBox<Customer>)f.getNamespace().get("customerCombo");}
    private static Sale pending(){return s.sales().listAll().stream().filter(v->v.getCustomer()!=null&&v.calculateBalance().compareTo(new BigDecimal("100"))>0).findFirst().orElseThrow();}
    private static void select(FXMLLoader f,Sale sale){
        customers(f).getItems().stream().filter(c->c.getId().equals(sale.getCustomer().getId())).findFirst().ifPresent(customers(f)::setValue);
        TableView<Sale> sales=table(f,"salesTable");sales.getItems().stream().filter(v->v.getId().equals(sale.getId())).findFirst().ifPresent(sales.getSelectionModel()::select);
        assertEquals(sale.getId(),sales.getSelectionModel().getSelectedItem().getId());
    }
    private static int cashCount(){return s.cash().listMovements(null,null,null).size();}
    private static String money(BigDecimal amount){var f=java.text.NumberFormat.getNumberInstance(java.util.Locale.forLanguageTag("es-CO"));f.setMinimumFractionDigits(2);f.setMaximumFractionDigits(Math.max(2,amount.scale()));return "$ "+f.format(amount);}

    @Test void customerSelectionSynchronizesBothTablesAndSeparatedBalances()throws Exception{
        fx(()->{var f=view(admin);TableView<Customer> debtors=table(f,"portfolioTable");
            Customer c=debtors.getItems().get(0);debtors.getSelectionModel().select(c);
            assertEquals(c.getId(),customers(f).getValue().getId());
            var balance=s.generalDebt().findBalance(c.getId());
            assertEquals("Total pendiente: "+money(balance.aggregateBalance()),label(f,"aggregateDebtLabel").getText());
            assertEquals("Deuda de ventas: "+money(balance.outstandingSalesDebt()),label(f,"salesDebtLabel").getText());
            assertEquals("Deuda general: "+money(balance.generalDebt()),label(f,"generalDebtLabel").getText());
            assertTrue(PortfolioPresentationTest.<Sale>table(f,"salesTable").getItems().stream().allMatch(v->v.getCustomer().getId().equals(c.getId())));
            assertTrue(PortfolioPresentationTest.<GeneralDebtMovement>table(f,"generalDebtMovementsTable").getItems().stream().allMatch(v->v.customerId().equals(c.getId())));
            Customer other=debtors.getItems().stream().filter(v->!v.getId().equals(c.getId())).findFirst().orElseThrow();
            customers(f).setValue(other);assertEquals(other.getId(),debtors.getSelectionModel().getSelectedItem().getId());
            customers(f).setValue(null);assertTrue(table(f,"salesTable").getItems().isEmpty());assertTrue(table(f,"generalDebtMovementsTable").getItems().isEmpty());
            assertTrue(table(f,"salePaymentsTable").getItems().isEmpty());assertEquals("Total pendiente: —",label(f,"aggregateDebtLabel").getText());return null;});
    }

    @Test void selectedSaleShowsOnlyItsActualProductsAndPaymentHistory()throws Exception{
        fx(()->{var f=view(worker);Sale sale=s.sales().listAll().stream().filter(v->v.getCustomer()!=null&&v.calculateBalance().signum()>0&&!v.getPayments().isEmpty()).findFirst().orElseThrow();select(f,sale);
            String detail=label(f,"saleDetailLabel").getText();assertTrue(detail.contains(sale.getId()));
            assertTrue(detail.contains(money(sale.calculateTotal())));assertTrue(detail.contains(sale.getLines().get(0).getProduct().getName()));
            TableView<SalePayment> history=table(f,"salePaymentsTable");assertEquals(sale.getPayments().size(),history.getItems().size());
            for(int i=0;i<history.getItems().size();i++){assertEquals(sale.getPayments().get(i).getAmount(),history.getItems().get(i).getAmount());assertEquals(sale.getPayments().get(i).getTimestamp(),history.getItems().get(i).getTimestamp());}
            assertTrue(label(f,"paymentConfirmationLabel").getText().contains(sale.getId()));
            assertTrue(label(f,"paymentConfirmationLabel").getText().contains("Efectivo"));return null;});
    }

    @Test void missingHistoricReceiverAndMethodAreNotInvented()throws Exception{
        fx(()->{Sale original=pending();Sale legacy=Sale.reconstitute(original.getId(),original.getCreatedAt(),original.getSeller(),original.getCustomer(),original.getLines(),
                    List.of(new SalePayment(BigDecimal.ONE,original.getCreatedAt())));
            ForwardSales sales=new ForwardSales();sales.override=legacy;var f=view(admin,sales,s.generalDebt());select(f,legacy);
            assertEquals("No disponible",((TableColumn<?,?>)f.getNamespace().get("paymentReceiverColumn")).getCellData(0));
            assertEquals("No disponible",((TableColumn<?,?>)f.getNamespace().get("historyPaymentMethodColumn")).getCellData(0));return null;});
    }

    @Test void fullPaymentUpdatesBalancesKeepsConfirmedHistoryAndCreatesOnlyOneReceipt()throws Exception{
        fx(()->{Sale sale=pending();var f=view(worker);select(f,sale);int cash=cashCount();
            BigDecimal aggregate=s.generalDebt().findBalance(sale.getCustomer().getId()).aggregateBalance();
            text(f,"paymentAmountField").setText(sale.calculateBalance().toPlainString());button(f,"registerPaymentButton").fire();
            assertTrue(label(f,"messageLabel").getText().contains("Abono registrado correctamente"));
            Sale paid=s.sales().findById(sale.getId());assertEquals(0,paid.calculateBalance().signum());assertEquals(cash+1,cashCount());
            assertEquals(0,s.generalDebt().findBalance(sale.getCustomer().getId()).aggregateBalance().compareTo(aggregate.subtract(sale.calculateBalance())));
            assertTrue(PortfolioPresentationTest.<Sale>table(f,"salesTable").getItems().stream().noneMatch(v->v.getId().equals(sale.getId())));
            assertEquals(paid.getPayments().size(),table(f,"salePaymentsTable").getItems().size());assertTrue(label(f,"saleDetailLabel").getText().contains(sale.getId()));return null;});
    }

    @Test void overpaymentIsRejectedWithoutBalanceHistoryOrCashChanges()throws Exception{
        fx(()->{Sale sale=pending();var f=view(admin);select(f,sale);int cash=cashCount();
            text(f,"paymentAmountField").setText(sale.calculateBalance().add(BigDecimal.ONE).toPlainString());button(f,"registerPaymentButton").fire();
            assertTrue(label(f,"messageLabel").getText().contains("Abono rechazado"));assertEquals(cash,cashCount());
            assertEquals(sale.calculateBalance(),s.sales().findById(sale.getId()).calculateBalance());
            assertEquals(sale.getPayments().size(),s.sales().findById(sale.getId()).getPayments().size());return null;});
    }

    @Test void uncertainPaymentKeepsReferenceAcrossReadRefreshAndReplaysOnlyOnce()throws Exception{
        fx(()->{Sale sale=pending();ForwardSales sales=new ForwardSales();var f=view(worker,sales,s.generalDebt());select(f,sale);
            text(f,"paymentAmountField").setText("10");int cash=cashCount();sales.lose=true;button(f,"registerPaymentButton").fire();
            assertTrue(label(f,"messageLabel").getText().contains("No se pudo confirmar"));assertTrue(label(f,"paymentStatusLabel").isVisible());assertTrue(label(f,"paymentStatusLabel").getText().contains("No se pudo confirmar"));String reference=label(f,"paymentOperationStateLabel").getText();
            assertTrue(reference.contains(sales.keys.get(0)));button(f,"refreshPortfolioButton").fire();
            assertEquals(reference,label(f,"paymentOperationStateLabel").getText());assertEquals("10",text(f,"paymentAmountField").getText());
            assertEquals(1,sales.keys.size());button(f,"registerPaymentButton").fire();assertEquals(2,sales.keys.size());assertEquals(sales.keys.get(0),sales.keys.get(1));
            assertEquals(cash+1,cashCount());assertTrue(label(f,"paymentOperationStateLabel").getText().isEmpty());return null;});
    }

    @Test void confirmedWriteWithFailedRefreshClearsStaleDetailAndDoesNotPayOnRefresh()throws Exception{
        fx(()->{Sale sale=pending();ForwardSales sales=new ForwardSales();ReadFailingGeneral general=new ReadFailingGeneral();var f=view(admin,sales,general);select(f,sale);
            text(f,"paymentAmountField").setText("1");int cash=cashCount();sales.after=()->general.fail=true;button(f,"registerPaymentButton").fire();
            assertTrue(label(f,"messageLabel").getText().contains("Abono registrado correctamente"));assertTrue(label(f,"messageLabel").getText().contains("No se pudo actualizar"));
            assertTrue(label(f,"paymentStatusLabel").getText().contains("No se pudo actualizar"));
            assertEquals("Total pendiente: no disponible",label(f,"aggregateDebtLabel").getText());assertTrue(table(f,"salePaymentsTable").getItems().isEmpty());
            general.fail=false;button(f,"refreshPortfolioButton").fire();assertEquals(1,sales.keys.size());assertEquals(cash+1,cashCount());return null;});
    }

    @Test void workerKeepsCrossSellerPortfolioPermissionAndGeneralPaymentsStaySeparate()throws Exception{
        fx(()->{String seller=s.authorization().currentPrincipal(worker).sellerId();Sale sale=s.sales().listAll().stream().filter(v->v.getCustomer()!=null&&v.calculateBalance().signum()>0&&!v.getSeller().getId().equals(seller)).findFirst().orElseThrow();
            var f=view(worker);select(f,sale);assertFalse(button(f,"registerGeneralDebtButton").isVisible());assertTrue(button(f,"payGeneralDebtButton").isVisible());assertFalse(button(f,"registerPaymentButton").isDisabled());
            Customer c=customers(f).getItems().stream().filter(v->s.generalDebt().findBalance(v.getId()).generalDebt().compareTo(BigDecimal.ONE)>0).findFirst().orElseThrow();customers(f).setValue(c);
            BigDecimal salesBefore=s.sales().outstandingSalesDebt(c.getId());int cash=cashCount();
            text(f,"generalDebtAmountField").setText("1");text(f,"generalDebtCategoryField").setText("Abonos");text(f,"generalDebtDescriptionField").setText("Abono de revisión aislada");
            @SuppressWarnings("unchecked") ComboBox<PaymentMethod> method=(ComboBox<PaymentMethod>)f.getNamespace().get("generalDebtPaymentMethodCombo");method.setValue(PaymentMethod.EFECTIVO);
            assertTrue(label(f,"generalPaymentConfirmationLabel").getText().contains("Destino: deuda histórica"));button(f,"payGeneralDebtButton").fire();
            assertEquals(salesBefore,s.sales().outstandingSalesDebt(c.getId()));assertEquals(cash+1,cashCount());assertTrue(label(f,"messageLabel").getText().contains("solo a deuda general"));return null;});
    }

    @Test void bothRolesCanReachSaleHistoryAndPaymentControlsAtRequestedSizes()throws Exception{
        fx(()->{for(var actor:new UserSession[]{admin,worker})for(int[] size:new int[][]{{1280,800},{800,600},{560,600}}){var f=view(actor);select(f,pending());ScrollPane root=f.getRoot();Stage stage=new Stage();stage.setScene(new Scene(root,size[0],size[1]));stage.show();
            try{root.applyCss();root.layout();assertTrue(root.getContent().getLayoutBounds().getHeight()>root.getViewportBounds().getHeight());
                Node target=button(f,"registerPaymentButton");double y=root.getContent().sceneToLocal(target.localToScene(target.getBoundsInLocal())).getMinY();
                root.setVvalue(Math.min(1,Math.max(0,(y-30)/(root.getContent().getLayoutBounds().getHeight()-root.getViewportBounds().getHeight()))));root.layout();
                var bounds=target.localToScene(target.getBoundsInLocal());assertTrue(bounds.getMinY()>=0&&bounds.getMaxY()<=size[1]);assertTrue(bounds.getMaxX()<=size[0]);
                assertEquals(actor==admin,button(f,"registerGeneralDebtButton").isVisible());
            }finally{stage.close();}}return null;});
    }

    @Test void revokedSessionCannotRevealPaymentDetailsOrSendAnAbono()throws Exception{
        fx(()->{var f=view(revocable);Sale sale=pending();select(f,sale);
            s.identity().authentication().revoke(revocable);TableView<Sale> sales=table(f,"salesTable");
            sales.getSelectionModel().clearSelection();select(f,sale);
            assertTrue(table(f,"salePaymentsTable").getItems().isEmpty());
            assertFalse(label(f,"saleDetailLabel").getText().contains(sale.getId()));
            assertTrue(button(f,"registerPaymentButton").isDisabled());
            int cash=cashCount();Button pay=button(f,"registerPaymentButton");pay.getOnAction().handle(new javafx.event.ActionEvent(pay,pay));
            assertEquals(cash,cashCount());return null;});
    }

    @Test void fullPaymentLostResponseCanRecoverAfterRefreshRemovesPendingSale()throws Exception{
        fx(()->{Sale sale=pending();ForwardSales sales=new ForwardSales();var f=view(worker,sales,s.generalDebt());select(f,sale);
            text(f,"paymentAmountField").setText(sale.calculateBalance().toPlainString());int cash=cashCount();sales.lose=true;
            button(f,"registerPaymentButton").fire();assertEquals(cash+1,cashCount());String reference=label(f,"paymentOperationStateLabel").getText();
            button(f,"refreshPortfolioButton").fire();
            assertTrue(PortfolioPresentationTest.<Sale>table(f,"salesTable").getItems().stream().noneMatch(v->v.getId().equals(sale.getId())));
            assertFalse(button(f,"registerPaymentButton").isDisabled(),"Debe poder recuperar el intento aunque la venta esté pagada");
            assertEquals(reference,label(f,"paymentOperationStateLabel").getText());button(f,"registerPaymentButton").fire();
            assertEquals(2,sales.keys.size());assertEquals(sales.keys.get(0),sales.keys.get(1));assertEquals(cash+1,cashCount());
            assertEquals(sales.payloads.get(0),sales.payloads.get(1));
            assertEquals(List.of(sale.getId(),sale.calculateBalance(),sales.keys.get(0),PaymentMethod.EFECTIVO),sales.payloads.get(0));
            assertTrue(label(f,"paymentOperationStateLabel").getText().isEmpty());
            table(f,"salesTable").getSelectionModel().clearSelection();Button pay=button(f,"registerPaymentButton");
            pay.getOnAction().handle(new javafx.event.ActionEvent(pay,pay));assertEquals(2,sales.keys.size());assertEquals(cash+1,cashCount());return null;});
    }

    @Test void switchingCustomersClearsPreviousSaleProductsAndPayments()throws Exception{
        fx(()->{var f=view(admin);Sale first=s.sales().listAll().stream().filter(v->v.getCustomer()!=null&&v.calculateBalance().signum()>0&&!v.getPayments().isEmpty()).findFirst().orElseThrow();
            Sale second=s.sales().listAll().stream().filter(v->v.getCustomer()!=null&&v.calculateBalance().signum()>0&&!v.getPayments().isEmpty()&&!v.getCustomer().getId().equals(first.getCustomer().getId())).findFirst().orElseThrow();
            select(f,first);assertFalse(table(f,"salePaymentsTable").getItems().isEmpty());
            customers(f).getItems().stream().filter(c->c.getId().equals(second.getCustomer().getId())).findFirst().ifPresent(customers(f)::setValue);
            assertTrue(table(f,"salePaymentsTable").getItems().isEmpty());assertFalse(label(f,"saleDetailLabel").getText().contains(first.getId()));
            select(f,second);assertTrue(label(f,"saleDetailLabel").getText().contains(second.getId()));
            assertEquals(second.getPayments(),table(f,"salePaymentsTable").getItems());return null;});
    }

    @Test void switchingSalesReplacesDistinctProductsAndPayments()throws Exception{
        fx(()->{Sale first=pending();Sale source=s.sales().listAll().stream().filter(v->!v.getLines().get(0).getProduct().getId().equals(first.getLines().get(0).getProduct().getId())).findFirst().orElseThrow();
            Sale second=Sale.reconstitute("SECOND-SALE",first.getCreatedAt(),first.getSeller(),first.getCustomer(),source.getLines(),List.of(new SalePayment(BigDecimal.ONE,first.getCreatedAt())));
            ForwardSales sales=new ForwardSales();sales.overrides=List.of(first,second);var f=view(worker,sales,s.generalDebt());select(f,first);select(f,second);
            assertFalse(label(f,"saleDetailLabel").getText().contains(first.getId()));
            assertFalse(label(f,"saleDetailLabel").getText().contains(first.getLines().get(0).getProduct().getName()+" "+first.getLines().get(0).getProduct().getVolumeMl()+" ml"));
            assertTrue(label(f,"saleDetailLabel").getText().contains(second.getLines().get(0).getProduct().getName()));
            assertEquals(second.getPayments(),table(f,"salePaymentsTable").getItems());return null;});
    }

    @Test void uncertainPaymentRejectsChangedMethodThenRecoversOriginalPayload()throws Exception{
        fx(()->{Sale sale=pending();ForwardSales sales=new ForwardSales();var f=view(admin,sales,s.generalDebt());select(f,sale);text(f,"paymentAmountField").setText("2");sales.lose=true;
            int cash=cashCount();button(f,"registerPaymentButton").fire();String reference=label(f,"paymentOperationStateLabel").getText();
            @SuppressWarnings("unchecked") ComboBox<PaymentMethod> method=(ComboBox<PaymentMethod>)f.getNamespace().get("paymentMethodCombo");method.setValue(PaymentMethod.TRANSFERENCIA);
            button(f,"registerPaymentButton").fire();assertEquals(1,sales.keys.size());assertEquals(reference,label(f,"paymentOperationStateLabel").getText());
            method.setValue(PaymentMethod.EFECTIVO);button(f,"registerPaymentButton").fire();assertEquals(2,sales.keys.size());
            assertEquals(sales.keys.get(0),sales.keys.get(1));assertEquals(cash+1,cashCount());return null;});
    }

    @Test void revokedSessionCannotRecoverAnUncertainFullPayment()throws Exception{
        fx(()->{String password="Fixture-"+UUID.randomUUID();var local=InteractiveDemoData.create(InteractiveDemoData.configuration(null),password,password).services();
            // Autoridad independiente para revocar sin afectar las sesiones de otros casos.
            String actorName="elena.torres";
            UserSession actor=local.identity().authentication().createSession(actorName,password).orElseThrow();
            Sale sale=local.sales().listAll().stream().filter(v->v.getCustomer()!=null&&v.calculateBalance().signum()>0).findFirst().orElseThrow();
            List<String> keys=new ArrayList<>();SalesWorkflow proxy=(SalesWorkflow)java.lang.reflect.Proxy.newProxyInstance(SalesWorkflow.class.getClassLoader(),new Class[]{SalesWorkflow.class},(p,m,args)->{
                Object result;try{result=m.invoke(local.sales(),args);}catch(java.lang.reflect.InvocationTargetException ex){throw ex.getCause();}
                if(m.getName().equals("registerPayment")){keys.add((String)args[2]);throw new IllegalStateException("Respuesta perdida");}return result;});
            var f=new FXMLLoader(PortfolioPresentationTest.class.getResource("/com/laexclusiva/ui/fxml/portfolio_view.fxml"));f.load();PortfolioController c=f.getController();c.setAuthorizationService(local.authorization());c.configure(local.customers(),proxy,local.generalDebt(),actor);c.showPortfolio(local.customers().getAllCustomers());select(f,sale);
            text(f,"paymentAmountField").setText(sale.calculateBalance().toPlainString());button(f,"registerPaymentButton").fire();String reference=label(f,"paymentOperationStateLabel").getText();
            local.identity().authentication().revoke(actor);Button pay=button(f,"registerPaymentButton");pay.getOnAction().handle(new javafx.event.ActionEvent(pay,pay));
            assertEquals(1,keys.size());assertTrue(pay.isDisabled());assertEquals(reference,label(f,"paymentOperationStateLabel").getText());assertEquals(0,local.sales().findById(sale.getId()).calculateBalance().signum());return null;});
    }

    @Test void confirmationPrecedesButtonAndInvalidAmountHasNoInventedResult()throws Exception{
        fx(()->{var f=view(admin);Sale sale=pending();select(f,sale);text(f,"paymentAmountField").setText("1");
            assertTrue(label(f,"paymentConfirmationLabel").getText().contains(sale.getCustomer().getName()));
            assertTrue(label(f,"paymentConfirmationLabel").getText().contains(money(sale.calculateBalance().subtract(BigDecimal.ONE))));
            var parent=button(f,"registerPaymentButton").getParent();assertTrue(parent.getChildrenUnmodifiable().indexOf(label(f,"paymentConfirmationLabel"))<parent.getChildrenUnmodifiable().indexOf(button(f,"registerPaymentButton")));
            text(f,"paymentAmountField").setText("inválido");assertTrue(label(f,"paymentConfirmationLabel").getText().contains("Saldo resultante: No disponible"));return null;});
    }

    @Test void newControllerRecoversPartialPaymentWithOriginalReferenceAndOneReceipt()throws Exception{
        fx(()->{Sale sale=pending();ForwardSales sales=new ForwardSales();var recovery=new PortfolioPaymentRecovery(worker,s.authorization());
            var first=viewWithRecovery(worker,sales,recovery);select(first,sale);text(first,"paymentAmountField").setText("3");
            @SuppressWarnings("unchecked") ComboBox<PaymentMethod> method=(ComboBox<PaymentMethod>)first.getNamespace().get("paymentMethodCombo");method.setValue(PaymentMethod.TRANSFERENCIA);
            int cash=cashCount();sales.lose=true;button(first,"registerPaymentButton").fire();String key=label(first,"paymentOperationStateLabel").getText();
            var second=viewWithRecovery(worker,sales,recovery);assertNotSame(first.getController(),second.getController());
            assertEquals(key,label(second,"paymentOperationStateLabel").getText());assertEquals("3",text(second,"paymentAmountField").getText());
            button(second,"registerPaymentButton").fire();assertEquals(2,sales.keys.size());assertEquals(sales.payloads.get(0),sales.payloads.get(1));assertEquals(cash+1,cashCount());
            assertNull(recovery.find(worker,s.authorization()));return null;});
    }

    @Test void recoveryDoesNotCrossAccountsOrRevokedSessions()throws Exception{
        fx(()->{var recovery=new PortfolioPaymentRecovery(admin,s.authorization());
            recovery.begin(admin,s.authorization(),new PortfolioPaymentRecovery.Intent("sale","customer","Cliente",BigDecimal.ONE,PaymentMethod.TRANSFERENCIA,"key"));
            assertThrows(SecurityException.class,()->viewWithRecovery(worker,new ForwardSales(),recovery));
            assertNull(recovery.find(admin,s.authorization()));
            var identity=new com.laexclusiva.testutil.IdentityTestFixture();var actor=identity.issue(UserRole.ADMINISTRATOR).session();
            var local=new PortfolioPaymentRecovery(actor,identity.authorization());local.begin(actor,identity.authorization(),new PortfolioPaymentRecovery.Intent("sale","customer","Cliente",BigDecimal.ONE,PaymentMethod.EFECTIVO,"key"));
            actor.invalidate();assertThrows(SecurityException.class,()->local.find(actor,identity.authorization()));return null;});
    }

    @Test void menuNavigationKeepsOriginalIntentAcrossPortfolioControllers()throws Exception{
        fx(()->{var menu=new FXMLLoader(PortfolioPresentationTest.class.getResource("/com/laexclusiva/ui/fxml/main_menu_view.fxml"));
            javafx.scene.layout.BorderPane root=menu.load();MainController controller=menu.getController();controller.setApplicationServices(s);
            ForwardSales workflow=new ForwardSales();var field=MainController.class.getDeclaredField("salesWorkflow");field.setAccessible(true);field.set(controller,workflow);
            controller.initSession(worker);button(menu,"btnCredit").fire();Parent first=(Parent)((ScrollPane)root.getCenter()).getContent();
            @SuppressWarnings("unchecked") ComboBox<Customer> customer=(ComboBox<Customer>)first.lookup("#customerCombo");
            Sale sale=pending();customer.setValue(customer.getItems().stream().filter(c->c.getId().equals(sale.getCustomer().getId())).findFirst().orElseThrow());
            @SuppressWarnings("unchecked") TableView<Sale> sales=(TableView<Sale>)first.lookup("#salesTable");
            sales.getSelectionModel().select(sales.getItems().stream().filter(v->v.getId().equals(sale.getId())).findFirst().orElseThrow());
            ((TextField)first.lookup("#paymentAmountField")).setText("4");
            @SuppressWarnings("unchecked") ComboBox<PaymentMethod> method=(ComboBox<PaymentMethod>)first.lookup("#paymentMethodCombo");method.setValue(PaymentMethod.TRANSFERENCIA);
            int cash=cashCount();workflow.lose=true;((Button)first.lookup("#registerPaymentButton")).fire();
            String reference=((Label)first.lookup("#paymentOperationStateLabel")).getText();
            button(menu,"btnDashboard").fire();button(menu,"btnCredit").fire();Parent second=(Parent)((ScrollPane)root.getCenter()).getContent();assertNotSame(first,second);
            assertEquals(reference,((Label)second.lookup("#paymentOperationStateLabel")).getText());
            ((Button)second.lookup("#registerPaymentButton")).fire();
            assertEquals(2,workflow.payloads.size());assertEquals(workflow.payloads.get(0),workflow.payloads.get(1));assertEquals(cash+1,cashCount());return null;});
    }

    private static FXMLLoader viewWithRecovery(UserSession actor,SalesWorkflow sales,PortfolioPaymentRecovery recovery)throws Exception{
        var f=new FXMLLoader(PortfolioPresentationTest.class.getResource("/com/laexclusiva/ui/fxml/portfolio_view.fxml"));f.load();
        PortfolioController c=f.getController();c.setAuthorizationService(s.authorization());c.setPaymentRecovery(recovery);
        c.setGeneralObligationsQuery(s.generalObligations().orElseThrow()::findByCustomer); c.configure(s.customers(),sales,s.generalDebt(),actor);c.showPortfolio(s.customers().getAllCustomers());return f;
    }

    private static final class ForwardSales implements SalesWorkflow {
        final List<String> keys=new ArrayList<>();boolean lose;Runnable after=()->{};Sale override;List<Sale> overrides;
        final List<List<Object>> payloads=new ArrayList<>();
        public Sale registerSale(List<StockRequest> l,String seller,String c,BigDecimal a){return s.sales().registerSale(l,seller,c,a);}
        public Sale registerSale(List<StockRequest> l,String seller,String c,BigDecimal a,String k,PaymentMethod m){return s.sales().registerSale(l,seller,c,a,k,m);}
        public Sale registerPayment(String id,BigDecimal amount,String key,PaymentMethod method){keys.add(key);payloads.add(List.of(id,amount,key,method));Sale result=s.sales().registerPayment(id,amount,key,method);after.run();if(lose){lose=false;throw new IllegalStateException("Respuesta perdida de fixture");}return result;}
        public Sale findById(String id){return s.sales().findById(id);}
        public List<Sale> listAll(){return overrides!=null?overrides:override==null?s.sales().listAll():List.of(override);}
        public BigDecimal outstandingSalesDebt(String id){return s.sales().outstandingSalesDebt(id);}
        public boolean supportsDurableIdempotency(){return false;}
    }
    private static final class ReadFailingGeneral implements CustomerGeneralDebtWorkflow {
        boolean fail;
        public CustomerDebtBreakdown findBalance(String id){if(fail)throw new IllegalStateException("Consulta fallida de fixture");return s.generalDebt().findBalance(id);}
        public GeneralDebtMovement registerDebt(String id,BigDecimal a,String c,String d,String k){return s.generalDebt().registerDebt(id,a,c,d,k);}
        public GeneralDebtMovement registerPayment(String id,BigDecimal a,String c,String d,String k,PaymentMethod m){return s.generalDebt().registerPayment(id,a,c,d,k,m);}
        public List<GeneralDebtMovement> listMovements(String id,LocalDate from,LocalDate through,String c){return s.generalDebt().listMovements(id,from,through,c);}
        public boolean supportsDurableIdempotency(){return false;}
    }
    private static <T>T fx(Callable<T> action)throws Exception{FutureTask<T> task=new FutureTask<>(action);Platform.runLater(task);return task.get(30,TimeUnit.SECONDS);}
}
