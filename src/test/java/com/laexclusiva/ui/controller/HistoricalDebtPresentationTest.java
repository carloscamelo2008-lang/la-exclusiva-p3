package com.laexclusiva.ui.controller;

import com.laexclusiva.model.*;
import com.laexclusiva.service.*;
import com.laexclusiva.testutil.IdentityTestFixture;
import com.laexclusiva.ui.ApplicationServices;
import java.math.BigDecimal;
import java.time.Clock;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import javafx.application.Platform;
import javafx.fxml.FXMLLoader;
import javafx.scene.control.*;
import org.junit.jupiter.api.*;
import static org.junit.jupiter.api.Assertions.*;

/** Consulta el contrato real en memoria; no reconstruye saldos ni escribe datos persistentes. */
class HistoricalDebtPresentationTest {
    @BeforeAll static void start(){try{Platform.startup(()->{});}catch(IllegalStateException running){}Platform.setImplicitExit(false);}
    static final class Fixture {
        final ApplicationServices services=ApplicationServices.create(ApplicationServices.MEMORY_MODE,Map.of());
        final IdentityTestFixture identity=new IdentityTestFixture();
        final UserSession admin=identity.issue(UserRole.ADMINISTRATOR).session(), worker=identity.issue(UserRole.WORKER).session();
        final CustomerGeneralObligationService obligations=CustomerGeneralObligationService.inMemory(
                (InMemoryCustomerGeneralDebtWorkflow)services.generalDebt(),Clock.systemUTC(),identity.authorization());
        final String customer="HISTORY-CLIENT";
        Fixture(String historical,String individual){
            services.customers().registerCustomer(customer,"Cliente de revisión","3000000101","Calle 10 # 20-01");
            if(new BigDecimal(historical).signum()>0)services.generalDebt().registerDebt(customer,new BigDecimal(historical),"Histórico","Saldo anterior","seed-history");
            if(new BigDecimal(individual).signum()>0)obligations.create(admin,customer,"Obligación dirigida",new BigDecimal(individual),"seed-individual");
        }
        FXMLLoader view(UserSession actor)throws Exception{return view(actor,services.generalDebt());}
        FXMLLoader view(UserSession actor,CustomerGeneralDebtWorkflow workflow)throws Exception{
            var f=new FXMLLoader(getClass().getResource("/com/laexclusiva/ui/fxml/portfolio_view.fxml"));f.load();PortfolioController c=f.getController();
            c.setAuthorizationService(identity.authorization());c.setGeneralObligationsQuery(obligations::findByCustomer);
            c.configure(services.customers(),services.sales(),workflow,actor);c.showPortfolio(services.customers().getAllCustomers());return f;
        }
        int cash(){return services.cash().listMovements(null,null,null).size();}
    }
    static Label label(FXMLLoader f,String id){return (Label)f.getNamespace().get(id);}
    static Button button(FXMLLoader f,String id){return (Button)f.getNamespace().get(id);}
    static void request(FXMLLoader f,String amount){
        ((TextField)f.getNamespace().get("generalDebtAmountField")).setText(amount);
        ((TextField)f.getNamespace().get("generalDebtCategoryField")).setText("Abonos");
        ((TextField)f.getNamespace().get("generalDebtDescriptionField")).setText("Abono histórico");
        @SuppressWarnings("unchecked") var method=(ComboBox<PaymentMethod>)f.getNamespace().get("generalDebtPaymentMethodCombo");method.setValue(PaymentMethod.TRANSFERENCIA);
    }
    static String money(String amount){var nf=java.text.NumberFormat.getNumberInstance(Locale.forLanguageTag("es-CO"));nf.setMinimumFractionDigits(2);return "$ "+nf.format(new BigDecimal(amount));}
    @Test void historicalOnlyUsesRealHistoricalBalanceForBothRoles()throws Exception{fx(()->{
        for(var role:UserRole.values()){var x=new Fixture("100","0");var f=x.view(role==UserRole.ADMINISTRATOR?x.admin:x.worker);request(f,"25");
            assertEquals("Saldo histórico abonable: "+money("100"),label(f,"historicalDebtLabel").getText());
            assertTrue(label(f,"generalPaymentConfirmationLabel").getText().contains("Saldo histórico resultante del abono: "+money("75")));
            assertFalse(button(f,"payGeneralDebtButton").isDisabled());}return null;});}
    @Test void individualOnlyDisablesHistoricalPaymentForBothRoles()throws Exception{fx(()->{
        for(var actorRole:UserRole.values()){var x=new Fixture("0","200");var f=x.view(actorRole==UserRole.ADMINISTRATOR?x.admin:x.worker);request(f,"25");
            assertTrue(label(f,"generalDebtLabel").getText().contains(money("200")));assertTrue(button(f,"payGeneralDebtButton").isDisabled());
            assertTrue(label(f,"generalPaymentConfirmationLabel").getText().contains("requieren un abono dirigido"));int cash=x.cash();
            var pay=button(f,"payGeneralDebtButton");pay.getOnAction().handle(new javafx.event.ActionEvent(pay,pay));assertEquals(cash,x.cash());
            assertEquals(0,x.obligations.findByCustomer(x.admin,x.customer).historical().pendingAmount().signum());}return null;});}
    @Test void mixedBalanceEstimatesAndPaysHistoricalPartOnly()throws Exception{fx(()->{
        var x=new Fixture("100","200");var f=x.view(x.worker);request(f,"25");
        assertEquals("Deuda general: "+money("300"),label(f,"generalDebtLabel").getText());
        assertTrue(label(f,"generalPaymentConfirmationLabel").getText().contains("Saldo histórico resultante del abono: "+money("75")));
        @SuppressWarnings("unchecked") var rows=(TableView<GeneralDebtMovement>)f.getNamespace().get("generalDebtMovementsTable");assertTrue(rows.getItems().stream().allMatch(m->m.obligationId()==null));
        int cash=x.cash();button(f,"payGeneralDebtButton").fire();var state=x.obligations.findByCustomer(x.worker,x.customer);
        assertEquals(0,new BigDecimal("75").compareTo(state.historical().pendingAmount()));assertEquals(0,new BigDecimal("200").compareTo(state.individual().get(0).obligation().pendingAmount()));
        assertEquals(cash+1,x.cash());assertEquals(1,state.historical().movements().stream().filter(m->m.type()==GeneralDebtMovementType.PAYMENT).count());return null;});}
    @Test void fullyPaidHistoryWithPendingObligationRemainsDisabled()throws Exception{fx(()->{
        var x=new Fixture("100","200");x.services.generalDebt().registerPayment(x.customer,new BigDecimal("100"),"Abono","Pago anterior","paid-history",PaymentMethod.EFECTIVO);
        var f=x.view(x.admin);request(f,"1");assertEquals("Saldo histórico abonable: "+money("0"),label(f,"historicalDebtLabel").getText());
        assertTrue(button(f,"payGeneralDebtButton").isDisabled());assertTrue(label(f,"generalDebtLabel").getText().contains(money("200")));return null;});}
    @Test void amountAboveHistoryCannotConsumeIndividualDebt()throws Exception{fx(()->{
        var x=new Fixture("50","200");var f=x.view(x.admin);request(f,"75");int cash=x.cash();button(f,"payGeneralDebtButton").fire();
        assertTrue(label(f,"messageLabel").getText().contains("saldo histórico abonable"));assertTrue(label(f,"generalPaymentConfirmationLabel").getText().contains("No disponible"));
        assertEquals(cash,x.cash());assertEquals(0,new BigDecimal("50").compareTo(x.obligations.findByCustomer(x.admin,x.customer).historical().pendingAmount()));return null;});}
    @Test void freshHistoricalReadRejectsStalePositiveSnapshot()throws Exception{fx(()->{
        var x=new Fixture("50","200");var f=x.view(x.worker);request(f,"25");
        x.services.generalDebt().registerPayment(x.customer,new BigDecimal("50"),"Abono","Pago concurrente","concurrent",PaymentMethod.EFECTIVO);int cash=x.cash();
        button(f,"payGeneralDebtButton").fire();assertEquals(cash,x.cash());assertTrue(label(f,"messageLabel").getText().contains("saldo histórico abonable"));return null;});}
    @Test void failedHistoricalQueryClearsAvailabilityAndDoesNotWrite()throws Exception{fx(()->{
        var x=new Fixture("50","200");var f=x.view(x.admin);request(f,"25");((PortfolioController)f.getController()).setGeneralObligationsQuery((actor,id)->{throw new IllegalStateException("Consulta interrumpida");});
        int cash=x.cash();button(f,"refreshPortfolioButton").fire();assertTrue(button(f,"payGeneralDebtButton").isDisabled());
        assertTrue(label(f,"historicalDebtLabel").getText().contains("no disponible"));assertFalse(label(f,"generalPaymentConfirmationLabel").getText().contains(money("25")));
        var pay=button(f,"payGeneralDebtButton");pay.getOnAction().handle(new javafx.event.ActionEvent(pay,pay));assertEquals(cash,x.cash());return null;});}
    @Test void registeringGeneralDebtStillCreatesOnlyHistoricalCharge()throws Exception{fx(()->{
        var x=new Fixture("0","200");var f=x.view(x.admin);request(f,"30");button(f,"registerGeneralDebtButton").fire();
        var state=x.obligations.findByCustomer(x.admin,x.customer);assertEquals(0,new BigDecimal("30").compareTo(state.historical().pendingAmount()));
        assertEquals(1,state.individual().size());assertEquals(0,new BigDecimal("200").compareTo(state.individual().get(0).obligation().pendingAmount()));
        assertEquals(0,x.cash());assertTrue(label(f,"messageLabel").getText().contains("Deuda general registrada"));return null;});}
    @Test void missingQueryNeverFallsBackToAggregatedBalance()throws Exception{fx(()->{
        var x=new Fixture("50","200");var f=x.view(x.admin);((PortfolioController)f.getController()).setGeneralObligationsQuery(null);
        button(f,"refreshPortfolioButton").fire();request(f,"25");assertTrue(button(f,"payGeneralDebtButton").isDisabled());
        assertTrue(label(f,"historicalDebtLabel").getText().contains("no disponible"));return null;});}
    @Test void uncertainFullHistoricalPaymentCanRetryAfterRefreshWithZeroHistory()throws Exception{fx(()->{
        var x=new Fixture("50","200");var lost=new AtomicBoolean(true);var payloads=new ArrayList<List<Object>>();
        CustomerGeneralDebtWorkflow proxy=(CustomerGeneralDebtWorkflow)java.lang.reflect.Proxy.newProxyInstance(getClass().getClassLoader(),new Class[]{CustomerGeneralDebtWorkflow.class},(p,m,a)->{
            Object value;try{value=m.invoke(x.services.generalDebt(),a);}catch(java.lang.reflect.InvocationTargetException e){throw e.getCause();}
            if(m.getName().equals("registerPayment")){payloads.add(List.of(a.clone()));if(lost.getAndSet(false))throw new IllegalStateException("Réponse perdue");}return value;});
        var f=x.view(x.worker,proxy);request(f,"50");int cash=x.cash();button(f,"payGeneralDebtButton").fire();String key=label(f,"generalDebtOperationKeyLabel").getText();
        button(f,"refreshPortfolioButton").fire();assertFalse(button(f,"payGeneralDebtButton").isDisabled());assertEquals(key,label(f,"generalDebtOperationKeyLabel").getText());
        button(f,"payGeneralDebtButton").fire();assertEquals(2,payloads.size());assertEquals(payloads.get(0),payloads.get(1));assertEquals(cash+1,x.cash());
        assertTrue(button(f,"payGeneralDebtButton").isDisabled());return null;});}
    static <T>T fx(Callable<T> c)throws Exception{FutureTask<T> t=new FutureTask<>(c);Platform.runLater(t);return t.get(30,TimeUnit.SECONDS);}
}
