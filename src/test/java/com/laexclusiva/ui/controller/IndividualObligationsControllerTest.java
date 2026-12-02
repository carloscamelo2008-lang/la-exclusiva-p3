package com.laexclusiva.ui.controller;

import com.laexclusiva.model.*;
import java.math.BigDecimal;
import java.util.*;
import java.util.concurrent.*;
import javafx.application.Platform;
import javafx.fxml.FXMLLoader;
import javafx.scene.control.*;
import org.junit.jupiter.api.*;
import static org.junit.jupiter.api.Assertions.*;

/** Regresiones JavaFX con servicios y Caja en memoria; no conecta PostgreSQL. */
class IndividualObligationsControllerTest {
    @BeforeAll static void start() { try { Platform.startup(() -> { }); } catch (IllegalStateException started) { } Platform.setImplicitExit(false); }
    static void fx(Callable<Void> operation) throws Exception {var t=new FutureTask<>(operation); Platform.runLater(t); t.get(30,TimeUnit.SECONDS);}
    static class Fixture {
        final CollectionsQuerySafetyTest.Fixture base=new CollectionsQuerySafetyTest.Fixture();
        final com.laexclusiva.service.CustomerGeneralObligationService service=base.services.generalObligations().orElseThrow();
        final GeneralObligation a=service.create(base.admin,"A","Obligación A",new BigDecimal("100"),UUID.randomUUID().toString());
        final GeneralObligation b=service.create(base.admin,"B","Obligación B",new BigDecimal("200"),UUID.randomUUID().toString());
        final IndividualObligationsController.Recovery recovery=new IndividualObligationsController.Recovery();
        FXMLLoader view(UserSession actor) throws Exception {
            var loader=new FXMLLoader(getClass().getResource("/com/laexclusiva/ui/fxml/individual_obligations_view.fxml"));loader.load();
            IndividualObligationsController c=loader.getController();c.configure(service,base.services.authorization(),actor,recovery,()->{});c.setConfirmation(message->true);c.showCustomer("A");return loader;
        }
        BigDecimal paid() {return service.findByCustomer(base.admin,"A").individual().get(0).obligation().pendingAmount();}
    }
    @SuppressWarnings("unchecked") static ComboBox<CustomerGeneralObligations.Individual> combo(FXMLLoader f){return (ComboBox<CustomerGeneralObligations.Individual>)f.getNamespace().get("obligationCombo");}
    static TextField amount(FXMLLoader f){return (TextField)f.getNamespace().get("obligationAmount");}
    static Button pay(FXMLLoader f){return (Button)f.getNamespace().get("obligationPay");}
    static Label message(FXMLLoader f){return (Label)f.getNamespace().get("obligationMessage");}

    @Test void administratorAndWorkerPayOnlySelectedObligation() throws Exception {fx(()->{
        for(boolean worker:new boolean[]{false,true}) {
            var x=new Fixture();var f=x.view(worker?x.base.worker:x.base.admin);combo(f).getSelectionModel().selectFirst();amount(f).setText("20.00");assertFalse(pay(f).isDisabled());pay(f).fire();
            assertEquals(0,new BigDecimal("80").compareTo(x.paid()));
            assertEquals(0,new BigDecimal("200").compareTo(x.service.findByCustomer(x.base.admin,"B").individual().get(0).obligation().pendingAmount()));
            assertEquals(1,x.service.findByCustomer(x.base.admin,"A").individual().get(0).payments().size());
        }return null;});}
    @Test void selectionChangeOverpaymentAndCancellationNeverWrite() throws Exception {fx(()->{
        var x=new Fixture();var f=x.view(x.base.admin);combo(f).getSelectionModel().selectFirst();amount(f).setText("101");assertTrue(pay(f).isDisabled());
        amount(f).setText("10");((IndividualObligationsController)f.getController()).setConfirmation(t->false);pay(f).fire();assertEquals(0,new BigDecimal("100").compareTo(x.paid()));
        ((IndividualObligationsController)f.getController()).showCustomer("B");assertNull(combo(f).getValue());assertTrue(pay(f).isDisabled());return null;});}
    @Test void lostResponseSurvivesNewControllerAndReplaysExactlyOnce() throws Exception {fx(()->{
        var x=new Fixture();var f=x.view(x.base.worker);combo(f).getSelectionModel().selectFirst();amount(f).setText("100");
        var field=IndividualObligationsController.class.getDeclaredField("paymentOperation");field.setAccessible(true);
        field.set(f.getController(),(java.util.function.Consumer<IndividualObligationsController.Intent>)intent->{x.service.pay(x.base.worker,intent.obligationId(),intent.amount(),intent.method(),intent.key());throw new IllegalStateException("Respuesta perdida");});
        pay(f).fire();var original=x.recovery.pending();assertNotNull(original);assertEquals(0,x.paid().signum());
        var next=x.view(x.base.worker);assertFalse(pay(next).isDisabled());assertTrue(amount(next).isDisabled());pay(next).fire();assertNull(x.recovery.pending());
        var payments=x.service.findByCustomer(x.base.admin,"A").individual().get(0).payments();assertEquals(1,payments.size());assertEquals(original.key(),payments.get(0).idempotencyKey());
        var cash=x.base.services.authorization().execute(x.base.admin,Permission.VIEW_CASH,()->x.base.services.cash().listMovements(null,null,CashCategory.GENERAL_DEBT_PAYMENT));
        assertEquals(1,cash.size());return null;});}
    @Test void changingUserOrRevokingSessionCannotReuseIntent() throws Exception {fx(()->{
        var x=new Fixture();x.view(x.base.worker);x.recovery.begin(new IndividualObligationsController.Intent("A",x.a.id(),BigDecimal.TEN,PaymentMethod.TRANSFERENCIA,"original"));
        x.view(x.base.admin);assertNull(x.recovery.pending());
        var f=x.view(x.base.worker);combo(f).getSelectionModel().selectFirst();amount(f).setText("10");x.base.worker.invalidate();pay(f).fire();assertNull(x.recovery.pending());assertEquals(0,new BigDecimal("100").compareTo(x.paid()));return null;});}
    @Test void confirmedWriteWithFailedRefreshIsNeverRepeated() throws Exception {fx(()->{
        var x=new Fixture();var f=x.view(x.base.admin);((IndividualObligationsController)f.getController()).configure(x.service,x.base.services.authorization(),x.base.admin,x.recovery,()->{throw new IllegalStateException("Consulta fallida");});
        combo(f).getSelectionModel().selectFirst();amount(f).setText("10");pay(f).fire();assertNull(x.recovery.pending());assertTrue(message(f).getText().contains("Abono confirmado"));assertTrue(pay(f).isDisabled());assertEquals(1,x.service.findByCustomer(x.base.admin,"A").individual().get(0).payments().size());return null;});}
    @Test void twoObligationsOfSameCustomerRemainIndependent() throws Exception {fx(()->{
        var x=new Fixture();var other=x.service.create(x.base.admin,"A","Segunda obligación",new BigDecimal("60"),UUID.randomUUID().toString());
        var f=x.view(x.base.worker);combo(f).getSelectionModel().selectFirst();amount(f).setText("20");pay(f).fire();
        var result=x.service.findByCustomer(x.base.admin,"A").individual();assertEquals(2,result.size());
        assertEquals(0,new BigDecimal("60").compareTo(result.stream().filter(row->row.obligation().id()==other.id()).findFirst().orElseThrow().obligation().pendingAmount()));return null;});}
    @Test void recoveringAWhileViewingBDoesNotPublishAsObligationsUnderB() throws Exception {fx(()->{
        var x=new Fixture();var f=x.view(x.base.worker);
        x.recovery.begin(new IndividualObligationsController.Intent("A",x.a.id(),BigDecimal.TEN,PaymentMethod.TRANSFERENCIA,UUID.randomUUID().toString()));
        ((IndividualObligationsController)f.getController()).showCustomer("B");pay(f).fire();
        assertEquals(0,new BigDecimal("90").compareTo(x.paid()));
        assertTrue(combo(f).getItems().stream().allMatch(row->row.obligation().customerId().equals("B")));
        assertNull(combo(f).getValue());return null;});}
    @Test void writtenPaymentThenArgumentOrSecurityExceptionRetainsExactIntentAndOneReceipt() throws Exception { fx(() -> {
        for (RuntimeException failure : List.of(new IllegalArgumentException("Respuesta posterior"), new SecurityException("Respuesta posterior"))) {
            var x = new Fixture(); var f = x.view(x.base.worker);
            combo(f).getSelectionModel().selectFirst(); amount(f).setText("100.00");
            @SuppressWarnings("unchecked") var method = (ComboBox<PaymentMethod>) f.getNamespace().get("obligationMethod");
            method.setValue(PaymentMethod.TRANSFERENCIA);
            var submitted = new java.util.concurrent.atomic.AtomicReference<IndividualObligationsController.Intent>();
            var field = IndividualObligationsController.class.getDeclaredField("paymentOperation"); field.setAccessible(true);
            field.set(f.getController(), (java.util.function.Consumer<IndividualObligationsController.Intent>) intent -> {
                submitted.set(intent);
                x.service.pay(x.base.worker, intent.obligationId(), intent.amount(), intent.method(), intent.key());
                throw failure;
            });
            pay(f).fire(); var original = submitted.get();
            assertNotNull(original); assertSame(original, x.recovery.pending());
            assertEquals("A", original.customerId()); assertEquals(x.a.id(), original.obligationId());
            assertEquals(new BigDecimal("100.00"), original.amount()); assertEquals(PaymentMethod.TRANSFERENCIA, original.method());
            assertTrue(message(f).getText().startsWith("Resultado incierto"));
            assertEquals(0, x.paid().signum());
            var next = x.view(x.base.worker);
            assertSame(original, x.recovery.pending());
            assertTrue(amount(next).isDisabled()); assertTrue(combo(next).isDisabled());
            amount(next).setText("999.00");
            @SuppressWarnings("unchecked") var nextMethod = (ComboBox<PaymentMethod>) next.getNamespace().get("obligationMethod");
            assertTrue(nextMethod.isDisabled()); nextMethod.setValue(PaymentMethod.TARJETA);
            field.set(next.getController(), (java.util.function.Consumer<IndividualObligationsController.Intent>) intent -> {
                assertSame(original, intent);
                x.service.pay(x.base.worker, intent.obligationId(), intent.amount(), intent.method(), intent.key());
            });
            pay(next).fire(); assertNull(x.recovery.pending());
            var payments = x.service.findByCustomer(x.base.admin, "A").individual().get(0).payments();
            assertEquals(1, payments.size()); assertEquals(original.key(), payments.get(0).idempotencyKey());
            assertEquals(original.amount(), payments.get(0).amount()); assertEquals(original.method(), payments.get(0).paymentMethod());
            var cash = x.base.services.authorization().execute(x.base.admin, Permission.VIEW_CASH,
                    () -> x.base.services.cash().listMovements(null, null, CashCategory.GENERAL_DEBT_PAYMENT));
            assertEquals(1, cash.size()); assertEquals(0, original.amount().compareTo(cash.get(0).amount()));
            assertEquals(original.method(), cash.get(0).paymentMethod());
        }
        return null;
    }); }
}
