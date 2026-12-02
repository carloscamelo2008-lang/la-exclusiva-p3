package com.laexclusiva.ui.controller;

import com.laexclusiva.model.*;
import com.laexclusiva.service.*;
import java.time.LocalDate;
import java.util.List;
import javafx.fxml.FXMLLoader;
import javafx.scene.Parent;
import javafx.scene.Scene;
import javafx.scene.control.*;
import javafx.scene.layout.BorderPane;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

/** Solo fixtures en memoria, fallos controlados y sesiones emitidas por la autoridad real. */
class FollowupRecoveryTest {
    @BeforeAll static void start() { CollectionsQuerySafetyTest.start(); }
    static FollowupRecoveryContext context(CollectionsQuerySafetyTest.Fixture x) {
        return new FollowupRecoveryContext(x.admin, x.services.authorization());
    }
    static FXMLLoader view(CollectionsQuerySafetyTest.Fixture x, UserSession actor, FollowupRecoveryContext context,
                           int width, int height) throws Exception {
        FXMLLoader f = new FXMLLoader(FollowupRecoveryTest.class.getResource("/com/laexclusiva/ui/fxml/collections_view.fxml"));
        Parent root = f.load(); new Scene(root,width,height);root.applyCss();root.layout();
        ((CollectionsController)f.getController()).configure(x.assistant,x.services.administrativeAudit(),
                x.services.customers().getAllCustomers(),actor,x.services.authorization(),context);
        return f;
    }
    static FXMLLoader view(CollectionsQuerySafetyTest.Fixture x, FollowupRecoveryContext context) throws Exception {
        return view(x,x.admin,context,800,600);
    }
    static void lose(CollectionsQuerySafetyTest.Fixture x, FXMLLoader f) {
        CollectionsQuerySafetyTest.select(x,f,"A");
        x.loseSaveResponse=true;
        CollectionsQuerySafetyTest.text(f,"noteField").setText("Gestión cuyo resultado se verificará manualmente");
        CollectionsQuerySafetyTest.button(f,"saveProfileButton").fire();
        assertEquals(1,x.writes);
    }
    static FollowupRecoveryContext.ProfileIntent intent(String note) {
        return new FollowupRecoveryContext.ProfileIntent(CollectionChannel.PHONE,true,true,LocalDate.now().plusDays(2),note);
    }
    static FXMLLoader menu(CollectionsQuerySafetyTest.Fixture x) throws Exception {
        FXMLLoader loader=new FXMLLoader(FollowupRecoveryTest.class.getResource("/com/laexclusiva/ui/fxml/main_menu_view.fxml"));
        BorderPane root=loader.load();new Scene(root,1000,800);root.applyCss();root.layout();
        MainController main=loader.getController();main.setApplicationServices(x.services);main.setOnLogout(()->{});main.initSession(x.admin);
        return loader;
    }
    static FollowupRecoveryContext menuContext(FXMLLoader loader) throws Exception {
        var field=MainController.class.getDeclaredField("followupRecovery");field.setAccessible(true);
        return (FollowupRecoveryContext)field.get(loader.getController());
    }
    @Test void realMenuNavigationRestoresOriginalNoticeWithoutAutomaticWrites() throws Exception {
        CollectionsQuerySafetyTest.fx(()->{
            var x=new CollectionsQuerySafetyTest.Fixture();var menu=menu(x);var shared=menuContext(menu);
            var original=view(x,shared);lose(x,original);String reference=shared.notices().get(0).localReference();
            BorderPane root=menu.getRoot();root.setCenter(original.getRoot());javafx.scene.Node old=root.getCenter();
            ((Button)root.lookup("#btnDashboard")).fire();assertNotSame(old,root.getCenter());
            ((Button)root.lookup("#btnCollections")).fire();assertNotSame(old,root.getCenter());root.applyCss();root.layout();
            assertTrue(((Label)root.lookup("#uncertainWriteLabel")).getText().contains(reference));
            assertTrue(((Label)root.lookup("#uncertainWriteLabel")).getText().contains("cliente A"));
            assertTrue(((Button)root.lookup("#saveProfileButton")).isDisabled());
            assertEquals(1,x.writes);assertEquals(1,shared.notices().size());return null;
        });
    }
    @Test void newControllerKeepsPayloadAndReferenceButNotEditableDraft() throws Exception {
        CollectionsQuerySafetyTest.fx(()->{
            var x=new CollectionsQuerySafetyTest.Fixture();var shared=context(x);var first=view(x,shared);lose(x,first);
            var notice=shared.notices().get(0);var next=view(x,shared);
            assertEquals(notice,shared.notices().get(0));assertEquals("A",notice.customerId());
            assertEquals(x.admin.getAuthenticatedUserId(),notice.actorUserId());
            assertEquals(x.admin.getAuthenticatedAccountInstanceId(),notice.accountInstanceId());
            assertNotNull(notice.startedAt());assertTrue(notice.localReference().startsWith("LOCAL-SEGUIMIENTO-"));
            assertTrue(notice.profile().note().contains("verificará"));
            assertTrue(CollectionsQuerySafetyTest.text(next,"noteField").getText().isEmpty());
            CollectionsQuerySafetyTest.button(next,"reviewUncertainButton").fire();
            assertEquals(1,shared.notices().size());assertEquals(1,x.writes);
            assertFalse(CollectionsQuerySafetyTest.button(next,"acknowledgeUncertainButton").isDisabled());
            CollectionsQuerySafetyTest.force(CollectionsQuerySafetyTest.button(next,"saveProfileButton"));
            assertEquals(1,x.writes);return null;
        });
    }
    @Test void alreadyStartedDifferentCustomersKeepIndependentNotices() throws Exception {
        CollectionsQuerySafetyTest.fx(()->{
            var x=new CollectionsQuerySafetyTest.Fixture();var shared=context(x);
            var a=shared.begin("A",FollowupRecoveryContext.Operation.SAVE_PROFILE,intent("Gestión A"));
            var b=shared.begin("B",FollowupRecoveryContext.Operation.SAVE_PROFILE,intent("Gestión B"));
            shared.uncertain(a);shared.uncertain(b);assertEquals(2,shared.notices().size());
            var f=view(x,shared);
            @SuppressWarnings("unchecked") var combo=(ComboBox<FollowupRecoveryContext.Notice>)f.getNamespace().get("uncertainOperationCombo");
            assertEquals(2,combo.getItems().size());
            combo.setValue(combo.getItems().get(1));CollectionsQuerySafetyTest.button(f,"reviewUncertainButton").fire();
            assertTrue(CollectionsQuerySafetyTest.label(f,"uncertainWriteLabel").getText().contains("Gestión B"));
            CollectionsQuerySafetyTest.button(f,"acknowledgeUncertainButton").fire();
            assertEquals(List.of(a.localReference()),shared.notices().stream().map(FollowupRecoveryContext.Notice::localReference).toList());
            assertTrue(CollectionsQuerySafetyTest.button(f,"saveProfileButton").isDisabled());assertEquals(0,x.writes);return null;
        });
    }
    @Test void failedVerificationKeepsNoticeAndDoesNotEnableAcknowledgment() throws Exception {
        CollectionsQuerySafetyTest.fx(()->{
            var x=new CollectionsQuerySafetyTest.Fixture();var shared=context(x);var f=view(x,shared);lose(x,f);
            var before=shared.notices();x.failHistory=true;var next=view(x,shared);
            CollectionsQuerySafetyTest.button(next,"reviewUncertainButton").fire();
            assertEquals(before,shared.notices());assertTrue(CollectionsQuerySafetyTest.button(next,"acknowledgeUncertainButton").isDisabled());
            CollectionsQuerySafetyTest.force(CollectionsQuerySafetyTest.button(next,"acknowledgeUncertainButton"));
            assertEquals(before,shared.notices());assertEquals(1,x.writes);return null;
        });
    }
    @Test void successfulQueryDoesNotConfirmAndManualAcknowledgmentDoesNotReplay() throws Exception {
        CollectionsQuerySafetyTest.fx(()->{
            var x=new CollectionsQuerySafetyTest.Fixture();var shared=context(x);var f=view(x,shared);lose(x,f);
            var next=view(x,shared);CollectionsQuerySafetyTest.button(next,"reviewUncertainButton").fire();
            assertEquals(1,shared.notices().size());assertEquals(1,x.writes);
            CollectionsQuerySafetyTest.button(next,"acknowledgeUncertainButton").fire();
            assertTrue(shared.notices().isEmpty());assertTrue(CollectionsQuerySafetyTest.button(next,"saveProfileButton").isDisabled());
            CollectionsQuerySafetyTest.button(next,"refreshProfileButton").fire();
            CollectionsQuerySafetyTest.force(CollectionsQuerySafetyTest.button(next,"saveProfileButton"));assertEquals(1,x.writes);return null;
        });
    }
    @Test void anotherUserCannotReceiveContextAndMenuIdentitySwitchClearsOldNotices() throws Exception {
        CollectionsQuerySafetyTest.fx(()->{
            var x=new CollectionsQuerySafetyTest.Fixture();var menu=menu(x);var shared=menuContext(menu);
            var notice=shared.begin("A",FollowupRecoveryContext.Operation.SAVE_PROFILE,intent("Anterior"));shared.uncertain(notice);
            assertThrows(SecurityException.class,()->view(x,x.worker,shared,800,600));
            var previousView=view(x,shared);((BorderPane)menu.getRoot()).setCenter(previousView.getRoot());
            ((MainController)menu.getController()).initSession(x.worker);
            assertNotSame(previousView.getRoot(),((BorderPane)menu.getRoot()).getCenter());
            assertTrue(shared.notices().isEmpty());assertNotSame(shared,menuContext(menu));assertEquals(0,x.writes);return null;
        });
    }
    @Test void sameUserNewLoginAlsoCannotInheritNotices() throws Exception {
        CollectionsQuerySafetyTest.fx(()->{
            var x=new CollectionsQuerySafetyTest.Fixture();var shared=context(x);
            var a=shared.begin("A",FollowupRecoveryContext.Operation.SAVE_PROFILE,intent("Anterior"));shared.uncertain(a);
            // A second authentic session for the same account is issued using a new approved password.
            var account=x.services.identity().users().findById(x.admin.getAuthenticatedUserId().toString()).orElseThrow();
            String secret="New-session-"+java.util.UUID.randomUUID();account.setPasswordHash(com.laexclusiva.security.PasswordHasher.hash(secret));
            x.services.identity().users().update(account);
            var next=x.services.identity().authentication().createSession("query.admin",secret).orElseThrow();
            assertFalse(shared.belongsTo(next,x.services.authorization()));assertTrue(shared.notices().isEmpty());
            assertThrows(SecurityException.class,()->view(x,next,shared,800,600));return null;
        });
    }
    @Test void logoutClearsNoticesEvenIfLoginRecoveryFails() throws Exception {
        CollectionsQuerySafetyTest.fx(()->{
            var x=new CollectionsQuerySafetyTest.Fixture();var menu=menu(x);var shared=menuContext(menu);
            var a=shared.begin("A",FollowupRecoveryContext.Operation.SAVE_PROFILE,intent("Anterior"));shared.uncertain(a);
            ((MainController)menu.getController()).setOnLogout(()->{throw new IllegalStateException("Pantalla temporalmente no disponible");});
            BorderPane root=menu.getRoot();((Button)root.lookup("#btnLogout")).fire();
            assertTrue(shared.notices().isEmpty());assertFalse(shared.validate());assertFalse(x.admin.isValid());assertEquals(0,x.writes);return null;
        });
    }
    @Test void permissionRevocationClearsContextAndDisablesHiddenAdministrativeActions() throws Exception {
        CollectionsQuerySafetyTest.fx(()->{
            var x=new CollectionsQuerySafetyTest.Fixture();var shared=context(x);var f=view(x,shared);lose(x,f);
            var account=x.services.identity().users().findById(x.admin.getAuthenticatedUserId().toString()).orElseThrow();
            account.setRole(UserRole.WORKER);x.services.identity().users().update(account);
            CollectionsQuerySafetyTest.force(CollectionsQuerySafetyTest.button(f,"saveProfileButton"));
            assertTrue(shared.notices().isEmpty());assertFalse(shared.validate());assertEquals(1,x.writes);
            assertFalse(((Parent)f.getNamespace().get("administrationPane")).isVisible());return null;
        });
    }
    @Test void revokedSessionAndLateFailureCannotResurrectNotices() throws Exception {
        CollectionsQuerySafetyTest.fx(()->{
            var x=new CollectionsQuerySafetyTest.Fixture();var shared=context(x);
            var a=shared.begin("A",FollowupRecoveryContext.Operation.SAVE_PROFILE,intent("Anterior"));
            x.services.identity().authentication().revoke(x.admin);shared.uncertain(a);
            assertTrue(shared.notices().isEmpty());assertFalse(shared.validate());
            shared.confirmed(a);assertTrue(shared.notices().isEmpty());assertEquals(0,x.writes);return null;
        });
    }
    @Test void confirmedWriteWithFailedRefreshDoesNotBecomeUncertainAcrossViews() throws Exception {
        CollectionsQuerySafetyTest.fx(()->{
            var x=new CollectionsQuerySafetyTest.Fixture();var shared=context(x);var f=view(x,shared);
            CollectionsQuerySafetyTest.select(x,f,"A");x.historyAfterSave=true;
            CollectionsQuerySafetyTest.text(f,"noteField").setText("Confirmada una sola vez");
            CollectionsQuerySafetyTest.button(f,"saveProfileButton").fire();
            assertEquals(CollectionsQuerySafetyTest.CONFIRMED_REFRESH_FAILED,CollectionsQuerySafetyTest.label(f,"messageLabel").getText());
            assertTrue(shared.notices().isEmpty());var next=view(x,shared);x.failHistory=false;
            CollectionsQuerySafetyTest.select(x,next,"A");CollectionsQuerySafetyTest.force(CollectionsQuerySafetyTest.button(next,"saveProfileButton"));
            assertEquals(1,x.writes);return null;
        });
    }
    @Test void wrongSelectedClientCannotAcknowledgeAnotherCustomersNotice() throws Exception {
        CollectionsQuerySafetyTest.fx(()->{
            var x=new CollectionsQuerySafetyTest.Fixture();var shared=context(x);var f=view(x,shared);lose(x,f);
            CollectionsQuerySafetyTest.button(f,"reviewUncertainButton").fire();CollectionsQuerySafetyTest.select(x,f,"B");
            CollectionsQuerySafetyTest.force(CollectionsQuerySafetyTest.button(f,"acknowledgeUncertainButton"));
            assertEquals(1,shared.notices().size());assertEquals("A",shared.notices().get(0).customerId());assertEquals(1,x.writes);return null;
        });
    }
    @Test void preparationNoticeCannotBeBypassedByStartingAnotherOperation() throws Exception {
        CollectionsQuerySafetyTest.fx(()->{
            var x=new CollectionsQuerySafetyTest.Fixture();var shared=context(x);
            var batch=shared.begin(null,FollowupRecoveryContext.Operation.PREPARE_WEEKLY,null);shared.uncertain(batch);
            var f=view(x,shared);CollectionsQuerySafetyTest.select(x,f,"A");
            CollectionsQuerySafetyTest.force(CollectionsQuerySafetyTest.button(f,"prepareRemindersButton"));
            CollectionsQuerySafetyTest.force(CollectionsQuerySafetyTest.button(f,"saveProfileButton"));
            assertEquals(0,x.writes);assertEquals(1,shared.notices().size());
            CollectionsQuerySafetyTest.button(f,"reviewUncertainButton").fire();assertEquals(1,shared.notices().size());
            CollectionsQuerySafetyTest.button(f,"acknowledgeUncertainButton").fire();assertTrue(shared.notices().isEmpty());return null;
        });
    }
    @Test void temporaryAuthorizationReadFailureBlocksAccessWithoutErasingNotices() throws Exception {
        CollectionsQuerySafetyTest.fx(()->{
            var x=new CollectionsQuerySafetyTest.Fixture();boolean[] fail={false};
            var authority=new AuthorizationService(x.services.identity().sessions()) {
                @Override public AuthenticatedPrincipal currentPrincipal(UserSession session) {
                    if(fail[0]) throw new IllegalStateException("Consulta de identidad interrumpida");
                    return super.currentPrincipal(session);
                }
            };
            var shared=new FollowupRecoveryContext(x.admin,authority);
            var attempt=shared.begin("A",FollowupRecoveryContext.Operation.SAVE_PROFILE,intent("Original"));shared.uncertain(attempt);
            var original=shared.notices();fail[0]=true;assertTrue(shared.notices().isEmpty());assertTrue(shared.blocksWrites());
            fail[0]=false;assertEquals(original,shared.notices());assertFalse(shared.acknowledge("Referencia ajena"));
            assertEquals(original,shared.notices());return null;
        });
    }
    @Test void newSessionForSameUnchangedAccountStartsWithNoInheritedNotices() throws Exception {
        CollectionsQuerySafetyTest.fx(()->{
            var x=new CollectionsQuerySafetyTest.Fixture();String secret="Independent-"+java.util.UUID.randomUUID();
            x.services.identity().userManagement().createUser(x.admin,
                new UserManagementService.CreateUserRequest("second.admin",secret,UserRole.ADMINISTRATOR,true));
            var first=x.services.identity().authentication().createSession("second.admin",secret).orElseThrow();
            var second=x.services.identity().authentication().createSession("second.admin",secret).orElseThrow();
            var menu=menu(x);MainController main=menu.getController();main.initSession(first);
            var shared=menuContext(menu);var a=shared.begin("A",FollowupRecoveryContext.Operation.SAVE_PROFILE,intent("Anterior"));shared.uncertain(a);
            main.initSession(second);assertTrue(shared.notices().isEmpty());assertFalse(shared.validate());
            assertNotSame(shared,menuContext(menu));assertTrue(menuContext(menu).notices().isEmpty());assertTrue(first.isValid());return null;
        });
    }
    @Test void contextHasExplicitCapacityAndNeverEvictsOlderNotices() throws Exception {
        CollectionsQuerySafetyTest.fx(()->{
            var x=new CollectionsQuerySafetyTest.Fixture();var shared=context(x);
            for(int i=0;i<100;i++) shared.begin("CLIENT-"+i,FollowupRecoveryContext.Operation.SAVE_PROFILE,intent("Aviso "+i));
            var before=shared.notices();assertEquals(100,before.size());
            assertThrows(IllegalStateException.class,()->shared.begin("CLIENT-101",FollowupRecoveryContext.Operation.SAVE_PROFILE,intent("Nuevo")));
            assertEquals(before,shared.notices());shared.close();shared.uncertain(before.get(0));assertTrue(shared.notices().isEmpty());return null;
        });
    }

    @Test void partiallyPreparedBatchRemainsUncertainEvenWhenFailureIsAnArgumentError() throws Exception {
        CollectionsQuerySafetyTest.fx(()->{
            var x=new CollectionsQuerySafetyTest.Fixture();var shared=context(x);int[] creations={0};
            var faults=(com.laexclusiva.repository.CustomerCollectionRepository)java.lang.reflect.Proxy.newProxyInstance(
                getClass().getClassLoader(),new Class[]{com.laexclusiva.repository.CustomerCollectionRepository.class},(proxy,method,args)->{
                    Object result;
                    try{result=method.invoke(x.repository,args);}catch(java.lang.reflect.InvocationTargetException cause){throw cause.getCause();}
                    if(method.getName().equals("createReminderIfAbsent")){creations[0]++;throw new IllegalArgumentException("Fallo después de preparar un cliente");}
                    return result;
                });
            var direct=new com.laexclusiva.persistence.jdbc.TransactionBoundary(){public <T>T inTransaction(java.util.function.Supplier<T> action){return action.get();}};
            var assistant=new CollectionAssistantService(x.services.customers(),x.services.sales(),x.services.generalDebt(),faults,
                new com.laexclusiva.repository.InMemoryAdministrativeAuditRepository(),x.services.authorization(),new DisabledEmailDeliveryProvider(),
                new AccountStatementPdfGenerator(),new ColombiaContactWindow(java.util.Set.of(),false),direct,
                java.time.Clock.system(java.time.ZoneId.of("America/Bogota")),null,false,false);
            var f=view(x,shared);
            ((CollectionsController)f.getController()).configure(assistant,x.services.administrativeAudit(),x.services.customers().getAllCustomers(),x.admin,x.services.authorization(),shared);
            CollectionsQuerySafetyTest.button(f,"prepareRemindersButton").fire();assertEquals(1,creations[0]);
            assertEquals(FollowupRecoveryContext.Operation.PREPARE_WEEKLY,shared.notices().get(0).operation());
            CollectionsQuerySafetyTest.force(CollectionsQuerySafetyTest.button(f,"prepareRemindersButton"));assertEquals(1,creations[0]);
            var next=view(x,shared);CollectionsQuerySafetyTest.button(next,"reviewUncertainButton").fire();
            assertEquals(1,shared.notices().size());assertEquals(1,creations[0]);
            CollectionsQuerySafetyTest.button(next,"acknowledgeUncertainButton").fire();assertTrue(shared.notices().isEmpty());
            assertEquals(1,creations[0]);return null;
        });
    }

    @Test void compatibilityReconfigurationKeepsSameSessionNoticeAndClearsItOnIdentityChange() throws Exception {
        CollectionsQuerySafetyTest.fx(()->{
            var x=new CollectionsQuerySafetyTest.Fixture();var f=x.view(x.admin);lose(x,f);
            var field=CollectionsController.class.getDeclaredField("recovery");field.setAccessible(true);
            CollectionsController controller=f.getController();var shared=(FollowupRecoveryContext)field.get(controller);
            var before=shared.notices();
            controller.configure(x.assistant,x.services.administrativeAudit(),x.services.customers().getAllCustomers(),x.admin,x.services.authorization());
            assertSame(shared,field.get(controller));assertEquals(before,shared.notices());
            controller.configure(x.assistant,x.services.administrativeAudit(),x.services.customers().getAllCustomers(),x.worker,x.services.authorization());
            assertTrue(shared.notices().isEmpty());assertTrue(CollectionsQuerySafetyTest.history(f).getItems().isEmpty());
            assertTrue(((ComboBox<?>)f.getNamespace().get("customerCombo")).getItems().isEmpty());
            assertFalse(((Parent)f.getNamespace().get("administrationPane")).isVisible());assertEquals(1,x.writes);return null;
        });
    }

    @Test void profileWrittenThenArgumentOrSecurityExceptionKeepsManualNoticeWithoutRetry() throws Exception {
        CollectionsQuerySafetyTest.fx(() -> {
            for (RuntimeException failure : List.of(new IllegalArgumentException("Respuesta posterior"), new SecurityException("Respuesta posterior"))) {
                var x = new CollectionsQuerySafetyTest.Fixture();
                var shared = context(x); var f = view(x, shared);
                CollectionsQuerySafetyTest.select(x, f, "A");
                var commitment = x.aDate.plusDays(5);
                CollectionsQuerySafetyTest.date(f).setValue(commitment);
                CollectionsQuerySafetyTest.text(f, "noteField").setText("Gestión original de A");
                x.lostSaveFailure = failure;
                CollectionsQuerySafetyTest.button(f, "saveProfileButton").fire();
                assertEquals(1, x.writes); assertEquals(1, x.saveCalls);
                assertEquals(commitment, x.repository.findProfile("A").orElseThrow().commitmentDate());
                assertTrue(CollectionsQuerySafetyTest.label(f, "messageLabel").getText().startsWith("Resultado incierto"));
                var notice = shared.notices().get(0);
                assertEquals(FollowupRecoveryContext.Status.UNCERTAIN, notice.status());
                assertEquals("A", notice.customerId());
                assertEquals("Gestión original de A", notice.profile().note());
                assertEquals(commitment, notice.profile().commitment());
                assertTrue(shared.blocksWrites());
                CollectionsQuerySafetyTest.force(CollectionsQuerySafetyTest.button(f, "saveProfileButton"));
                var next = view(x, shared);
                CollectionsQuerySafetyTest.select(x, next, "B");
                CollectionsQuerySafetyTest.text(next, "noteField").setText("Otra gestión");
                CollectionsQuerySafetyTest.force(CollectionsQuerySafetyTest.button(next, "saveProfileButton"));
                assertEquals(List.of(notice), shared.notices());
                assertEquals(1, x.writes); assertEquals(1, x.saveCalls);
                assertTrue(CollectionsQuerySafetyTest.button(next, "saveProfileButton").isDisabled());
            }
            return null;
        });
    }
}
