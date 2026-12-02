package com.laexclusiva.ui.controller;

import com.laexclusiva.model.*;
import com.laexclusiva.service.*;
import com.laexclusiva.repository.*;
import com.laexclusiva.persistence.jdbc.TransactionBoundary;
import com.laexclusiva.ui.ApplicationServices;
import java.math.BigDecimal;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import javafx.application.Platform;
import javafx.fxml.FXMLLoader;
import javafx.scene.*;
import javafx.scene.control.*;
import javafx.stage.Stage;
import org.junit.jupiter.api.*;
import static org.junit.jupiter.api.Assertions.*;

/** Fallos controlados sobre el repositorio en memoria, con sesiones emitidas y servicios reales. */
class CollectionsQuerySafetyTest {
    @BeforeAll static void start(){try{Platform.startup(()->{});}catch(IllegalStateException running){}Platform.setImplicitExit(false);}
    static final String CONFIRMED_REFRESH_FAILED="Seguimiento guardado correctamente. No se pudo actualizar la información. Actualice la consulta.";
    static class Fixture {
        final ApplicationServices services=ApplicationServices.create(ApplicationServices.MEMORY_MODE,Map.of());
        final InMemoryCustomerCollectionRepository repository=new InMemoryCustomerCollectionRepository();
        final UserSession admin,worker;
        final CollectionAssistantService assistant;
        String failProfile;
        boolean failHistory,failDashboard,historyAfterSave,dashboardAfterSave,loseSaveResponse,rejectSave;
        int writes;
        int saveCalls;
        RuntimeException lostSaveFailure;
        String lastCustomer;
        final LocalDate aDate=LocalDate.now().minusDays(3),bDate=LocalDate.now().plusDays(5);
        Fixture(){
            String password="Review-"+UUID.randomUUID();services.identity().bootstrapInitialAdministrator("query.admin",password);
            admin=services.identity().authentication().createSession("query.admin",password).orElseThrow();
            services.identity().userManagement().createUser(admin,new UserManagementService.CreateUserRequest("query.worker",password,UserRole.WORKER,true));
            worker=services.identity().authentication().createSession("query.worker",password).orElseThrow();
            services.customers().registerCustomer("A","Cliente A","3000000101","Calle 10 # 20-01");
            services.customers().registerCustomer("B","Cliente B","3000000102","Carrera 20 # 30-02");
            services.generalDebt().registerDebt("A",new BigDecimal("123456.75"),"Histórico","Saldo A","seed-A");
            services.generalDebt().registerDebt("B",new BigDecimal("25000"),"Histórico","Saldo B","seed-B");
            CustomerCollectionRepository faults=(CustomerCollectionRepository)java.lang.reflect.Proxy.newProxyInstance(getClass().getClassLoader(),new Class[]{CustomerCollectionRepository.class},(p,m,args)->{
                if(m.getName().equals("findProfile")&&Objects.equals(args[0],failProfile))throw new IllegalStateException("Consulta interrumpida");
                if(m.getName().equals("findFollowUps")&&failHistory)throw new IllegalStateException("Historial interrumpido");
                if(m.getName().equals("findReminders")&&failDashboard)throw new IllegalStateException("Tablero interrumpido");
                if(m.getName().equals("saveProfile")) saveCalls++;
                if(m.getName().equals("saveProfile")&&rejectSave)throw new IllegalArgumentException("Entrada rechazada antes de escribir");
                Object result;try{result=m.invoke(repository,args);}catch(java.lang.reflect.InvocationTargetException e){throw e.getCause();}
                if(m.getName().equals("saveProfile")){
                    writes++;lastCustomer=((CollectionProfile)args[0]).customerId();
                    failHistory=historyAfterSave;failDashboard=dashboardAfterSave;
                    if(lostSaveFailure != null)throw lostSaveFailure;
                    if(loseSaveResponse)throw new IllegalStateException("Respuesta perdida después de guardar");
                }return result;
            });
            TransactionBoundary direct=new TransactionBoundary(){public <T>T inTransaction(java.util.function.Supplier<T> action){return action.get();}};
            assistant=new CollectionAssistantService(services.customers(),services.sales(),services.generalDebt(),faults,new InMemoryAdministrativeAuditRepository(),services.authorization(),new DisabledEmailDeliveryProvider(),new AccountStatementPdfGenerator(),new ColombiaContactWindow(Set.of(),false),direct,Clock.system(ZoneId.of("America/Bogota")),null,false,false);
            assistant.saveProfile(admin,"A",null,CollectionChannel.PHONE,true,true,aDate,"Nota exclusiva A");
            assistant.saveProfile(admin,"B",null,CollectionChannel.PHONE,true,true,bDate,"Nota exclusiva B");writes=0;saveCalls=0;
        }
        FXMLLoader view(UserSession actor)throws Exception{
            return view(actor,800,600);
        }
        FXMLLoader view(UserSession actor,int width,int height)throws Exception{
            var f=new FXMLLoader(getClass().getResource("/com/laexclusiva/ui/fxml/collections_view.fxml"));f.load();
            Parent root=f.getRoot();new Scene(root,width,height);root.applyCss();root.layout();
            ((CollectionsController)f.getController()).configure(assistant,services.administrativeAudit(),services.customers().getAllCustomers(),actor,services.authorization());return f;
        }
    }
    @SuppressWarnings("unchecked") static void select(Fixture x,FXMLLoader f,String id){((ComboBox<Customer>)f.getNamespace().get("customerCombo")).setValue(id==null?null:x.services.customers().getCustomerById(id));}
    static Label label(FXMLLoader f,String id){return (Label)f.getNamespace().get(id);}
    static Button button(FXMLLoader f,String id){return (Button)f.getNamespace().get(id);}
    static TextField text(FXMLLoader f,String id){return (TextField)f.getNamespace().get(id);}
    static DatePicker date(FXMLLoader f){return (DatePicker)f.getNamespace().get("commitmentDatePicker");}
    static TableView<?> history(FXMLLoader f){return (TableView<?>)f.getNamespace().get("historyTable");}
    static void force(Button button){button.getOnAction().handle(new javafx.event.ActionEvent(button,button));}
    static void cleared(FXMLLoader f){assertNull(date(f).getValue());assertTrue(text(f,"noteField").getText().isEmpty());assertTrue(history(f).getItems().isEmpty());assertTrue(button(f,"saveProfileButton").isDisabled());}

    @Test void failedAtoBQueryClearsDataAndCannotWriteToB()throws Exception{fx(()->{
        var x=new Fixture();var f=x.view(x.admin);select(x,f,"A");assertEquals(x.aDate,date(f).getValue());
        text(f,"noteField").setText("Borrador de A");x.failProfile="B";select(x,f,"B");cleared(f);
        assertTrue(label(f,"profileQueryStateLabel").getText().startsWith("Consulta fallida"));force(button(f,"saveProfileButton"));
        assertEquals(0,x.writes);assertEquals(x.bDate,x.repository.findProfile("B").orElseThrow().commitmentDate());return null;});}
    @Test void emptySelectionClearsDependentDataAndBlocksSave()throws Exception{fx(()->{
        var x=new Fixture();var f=x.view(x.admin);select(x,f,"A");select(x,f,null);cleared(f);force(button(f,"saveProfileButton"));assertEquals(0,x.writes);return null;});}
    @Test void manualRefreshRecoversBUsingOnlyBsProfileAndHistory()throws Exception{fx(()->{
        var x=new Fixture();var f=x.view(x.admin);select(x,f,"A");x.failProfile="B";select(x,f,"B");x.failProfile=null;
        button(f,"refreshProfileButton").fire();assertEquals(x.bDate,date(f).getValue());
        assertTrue(history(f).getItems().stream().map(v->(CollectionFollowUp)v).allMatch(v->v.customerId().equals("B")));
        assertTrue(history(f).getItems().stream().map(v->(CollectionFollowUp)v).anyMatch(v->"Nota exclusiva B".equals(v.note())));
        assertTrue(label(f,"profileQueryStateLabel").getText().contains("Cliente: B"));assertTrue(label(f,"historyTitleLabel").getText().contains("Cliente B"));assertTrue(label(f,"profileQueryStateLabel").getText().matches(".*\\d{2}/\\d{2}/\\d{4} \\d{2}:\\d{2}:\\d{2}.*"));
        text(f,"noteField").setText("Nueva gestión B");button(f,"saveProfileButton").fire();assertEquals(1,x.writes);assertEquals("B",x.lastCustomer);assertEquals(x.bDate,x.repository.findProfile("B").orElseThrow().commitmentDate());return null;});}
    @Test void partiallyLoadedProfileIsNotPublishedWhenHistoryFails()throws Exception{fx(()->{
        var x=new Fixture();var f=x.view(x.admin);select(x,f,"A");x.failHistory=true;select(x,f,"B");cleared(f);assertEquals(0,x.writes);return null;});}
    @Test void confirmedSaveThenHistoryFailureRemainsConfirmedAndCannotRepeat()throws Exception{fx(()->{
        var x=new Fixture();var f=x.view(x.admin);select(x,f,"A");x.historyAfterSave=true;text(f,"noteField").setText("Gestión confirmada");button(f,"saveProfileButton").fire();
        assertEquals(1,x.writes);assertEquals(CONFIRMED_REFRESH_FAILED,label(f,"messageLabel").getText());cleared(f);force(button(f,"saveProfileButton"));assertEquals(1,x.writes);
        assertEquals(1,x.repository.findFollowUps("A").stream().filter(e->"Gestión confirmada".equals(e.note())).count());
        x.failHistory=false;x.historyAfterSave=false;button(f,"refreshProfileButton").fire();assertEquals(1,x.writes);assertFalse(history(f).getItems().isEmpty());assertTrue(button(f,"saveProfileButton").isDisabled());return null;});}
    @Test void confirmedSaveThenDashboardFailureRemainsConfirmedAndRefreshDoesNotWrite()throws Exception{fx(()->{
        var x=new Fixture();var f=x.view(x.admin);select(x,f,"A");x.dashboardAfterSave=true;text(f,"noteField").setText("Guardado con fallo de tablero");button(f,"saveProfileButton").fire();
        assertEquals(1,x.writes);assertEquals(CONFIRMED_REFRESH_FAILED,label(f,"messageLabel").getText());assertTrue(button(f,"saveProfileButton").isDisabled());
        assertTrue(label(f,"dashboardQueryStateLabel").getText().startsWith("Consulta fallida"));
        x.failDashboard=false;x.dashboardAfterSave=false;button(f,"refreshProfileButton").fire();force(button(f,"saveProfileButton"));assertEquals(1,x.writes);return null;});}
    @Test void successfulSaveClearsDraftAndEvenForcedRepeatDoesNotWrite()throws Exception{fx(()->{
        var x=new Fixture();var f=x.view(x.admin);select(x,f,"A");text(f,"noteField").setText("Una sola gestión");button(f,"saveProfileButton").fire();
        assertEquals(1,x.writes);assertTrue(label(f,"messageLabel").getText().startsWith("Seguimiento guardado correctamente"));
        assertTrue(text(f,"noteField").getText().isEmpty());force(button(f,"saveProfileButton"));assertEquals(1,x.writes);return null;});}
    @Test void revokedSessionBetweenQueryAndSaveCannotWriteOrKeepAdministrativeControls()throws Exception{fx(()->{
        var x=new Fixture();var f=x.view(x.admin);select(x,f,"A");text(f,"noteField").setText("No autorizada");x.services.identity().authentication().revoke(x.admin);
        force(button(f,"saveProfileButton"));assertEquals(0,x.writes);assertFalse(((Node)f.getNamespace().get("administrationPane")).isVisible());cleared(f);return null;});}
    @Test void workerCannotReadOrWriteAdministrativeFieldsEvenByInvokingHandler()throws Exception{fx(()->{
        var x=new Fixture();var f=x.view(x.worker);assertFalse(((Node)f.getNamespace().get("administrationPane")).isVisible());
        select(x,f,"A");text(f,"noteField").setText("Intento prohibido");force(button(f,"saveProfileButton"));assertEquals(0,x.writes);assertTrue(history(f).getItems().isEmpty());return null;});}
    @Test void uncertainWriteCannotBeRetriedOrBypassedByChangingCustomer()throws Exception{fx(()->{
        var x=new Fixture();var f=x.view(x.admin);select(x,f,"A");text(f,"noteField").setText("Gestión de respuesta perdida");x.loseSaveResponse=true;button(f,"saveProfileButton").fire();
        assertEquals(1,x.writes);assertTrue(label(f,"messageLabel").getText().contains("No se pudo confirmar"));
        select(x,f,"B");force(button(f,"saveProfileButton"));force(button(f,"acknowledgeUncertainButton"));assertEquals(1,x.writes);
        assertTrue(label(f,"uncertainWriteLabel").getText().contains("cliente A"));assertTrue(button(f,"acknowledgeUncertainButton").isDisabled());
        select(x,f,"A");button(f,"refreshProfileButton").fire();assertFalse(button(f,"acknowledgeUncertainButton").isDisabled());
        button(f,"acknowledgeUncertainButton").fire();assertTrue(button(f,"saveProfileButton").isDisabled());button(f,"refreshProfileButton").fire();force(button(f,"saveProfileButton"));assertEquals(1,x.writes);return null;});}
    @Test void serviceValidationExceptionCannotProveThatNoWriteOccurred()throws Exception{fx(()->{
        var x=new Fixture();var f=x.view(x.admin);select(x,f,"A");text(f,"noteField").setText("Entrada inválida");x.rejectSave=true;button(f,"saveProfileButton").fire();
        assertEquals(0,x.writes);assertEquals(1,x.saveCalls);assertTrue(label(f,"messageLabel").getText().startsWith("Resultado incierto"));assertTrue(label(f,"uncertainWriteLabel").isVisible());force(button(f,"saveProfileButton"));assertEquals(1,x.saveCalls);return null;});}
    @Test void currentSelectionMustMatchSuccessfullyQueriedIdentity()throws Exception{fx(()->{
        var x=new Fixture();var f=x.view(x.admin);select(x,f,"A");text(f,"noteField").setText("Borrador de A");
        ((ComboBox<?>)f.getNamespace().get("customerCombo")).setOnAction(null);select(x,f,"B");force(button(f,"saveProfileButton"));assertEquals(0,x.writes);return null;});}
    @Test void amountsDatesAndControlsRemainReadableAtAllRequestedSizes()throws Exception{fx(()->{
        var x=new Fixture();for(var actor:List.of(x.admin,x.worker))for(int[] size:new int[][]{{1280,800},{800,600},{560,600}}){var f=x.view(actor,size[0],size[1]);Parent root=f.getRoot();Stage stage=new Stage();stage.setScene(root.getScene());stage.show();
            try{if(actor==x.admin)select(x,f,"A");root.applyCss();root.layout();
                assertTrue(root.getStyleClass().contains("collections-workspace"));
                assertNotNull(label(f,"dashboardQueryStateLabel").getBackground(),"Los estados deben aplicar su estilo real");
                @SuppressWarnings("unchecked") var amounts=(TableColumn<CollectionRecommendation,String>)f.getNamespace().get("balanceColumn");
                var recommendation=x.assistant.dashboard(actor).recommendations().stream().filter(r->r.customerId().equals("A")).findFirst().orElseThrow();assertEquals("COP 123.456,75",amounts.getCellObservableValue(recommendation).getValue());
                assertTrue(label(f,"dashboardQueryStateLabel").getText().contains("Última consulta exitosa"));
                if(actor==x.admin){for(String id:List.of("customerCombo","refreshProfileButton","channelCombo","commitmentDatePicker","noteField","saveProfileButton")){
                    Node target=(Node)f.getNamespace().get(id);var pane=(ScrollPane)f.getNamespace().get("collectionsScroll");double range=pane.getContent().getLayoutBounds().getHeight()-pane.getViewportBounds().getHeight();double y=pane.getContent().sceneToLocal(target.localToScene(0,0)).getY();
                    pane.setVvalue(range<=0?0:Math.min(1,Math.max(0,(y-15)/range)));pane.layout();var bounds=target.localToScene(target.getBoundsInLocal());assertTrue(bounds.getMinX()>=0&&bounds.getMaxX()<=size[0]+1,id);assertTrue(bounds.getMinY()>=0&&bounds.getMaxY()<=size[1],id);
                }}else assertFalse(((Node)f.getNamespace().get("administrationPane")).isManaged());
            }finally{stage.close();}}
        return null;});}
    static <T>T fx(Callable<T> action)throws Exception{FutureTask<T> task=new FutureTask<>(action);Platform.runLater(task);return task.get(60,TimeUnit.SECONDS);}
}
