package com.laexclusiva.ui.controller;

import com.laexclusiva.demo.InteractiveDemoData;
import com.laexclusiva.model.*;
import com.laexclusiva.service.ProductImageStore;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import java.util.function.Consumer;
import javax.imageio.ImageIO;
import javafx.application.Platform;
import javafx.fxml.FXMLLoader;
import javafx.scene.*;
import javafx.scene.control.*;
import javafx.scene.image.*;
import javafx.scene.layout.*;
import javafx.stage.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class ProductPhotoPresentationTest {
    @TempDir Path temporary;
    @BeforeAll static void toolkit(){try{Platform.startup(()->{});}catch(IllegalStateException started){}Platform.setImplicitExit(false);}
    private static BeerProduct product(String id,String ref){var p=new BeerProduct(id,id,330,24,ContainerType.NON_RETURNABLE_CAN,null);p.setImageFilename(ref);return p;}
    private static String reference(char c){return String.valueOf(c).repeat(64)+".png";}
    private static final class ManualLoader implements ProductPhotoSupport.Loader {
        final List<Consumer<Image>> callbacks=new ArrayList<>();int cancelled;
        public ProductPhotoSupport.Request load(String ref,int size,Consumer<Image> done){callbacks.add(done);return ()->cancelled++;}
    }

    @Test void lateResponsesCannotReplaceCurrentSelectionOrRestoreAnOldPhoto()throws Exception{
        fx(()->{var loader=new ManualLoader();var image=new ImageView();var status=new Label();var open=new Button();var presenter=new ProductPhotoSupport.Presenter(image,status,open,loader,false);
            var red=new WritableImage(20,30);var blue=new WritableImage(30,20);
            presenter.show(product("A",reference('a')));assertEquals("Cargando fotografía…",status.getText());assertTrue(open.isDisabled());
            presenter.show(product("B",reference('b')));assertEquals(1,loader.cancelled);loader.callbacks.get(0).accept(red);assertNull(image.getImage());
            loader.callbacks.get(1).accept(blue);assertSame(blue,image.getImage());assertEquals("B · 330 ml",status.getText());assertFalse(open.isDisabled());
            presenter.show(product("C",null));assertNull(image.getImage());assertEquals("Sin fotografía",status.getText());assertTrue(open.isDisabled());loader.callbacks.get(1).accept(blue);assertNull(image.getImage());return null;});
    }

    @Test void unavailableReadClearsImageAndDisablesEnlargement()throws Exception{
        fx(()->{var loader=new ManualLoader();var image=new ImageView();var status=new Label();var open=new Button();var p=new ProductPhotoSupport.Presenter(image,status,open,loader,false);p.show(product("A",reference('a')));loader.callbacks.get(0).accept(null);
            assertNull(image.getImage());assertEquals("Fotografía no disponible o alterada",status.getText());assertTrue(open.isDisabled());assertTrue(image.getAccessibleText().contains("A"));return null;});
    }

    @Test void blockedReaderDoesNotBlockJavaFxAndDecodesOffTheApplicationThread()throws Exception{
        ByteArrayOutputStream bytes=new ByteArrayOutputStream();ImageIO.write(new BufferedImage(160,80,BufferedImage.TYPE_INT_RGB),"png",bytes);
        CountDownLatch started=new CountDownLatch(1),release=new CountDownLatch(1);AtomicBoolean readOnFx=new AtomicBoolean();CompletableFuture<Image> done=new CompletableFuture<>();
        var loader=new ProductPhotoSupport.AsyncLoader(ref->{readOnFx.set(Platform.isFxApplicationThread());started.countDown();try{if(!release.await(5,TimeUnit.SECONDS))throw new IllegalStateException("Timeout");}catch(InterruptedException e){Thread.currentThread().interrupt();return Optional.empty();}return Optional.of(bytes.toByteArray());});
        ProductPhotoSupport.Request request=fx(()->loader.load(reference('a'),64,image->{assertTrue(Platform.isFxApplicationThread());done.complete(image);}));
        try{assertTrue(started.await(5,TimeUnit.SECONDS));assertEquals("pulse",fx(()->"pulse"));assertFalse(done.isDone());assertFalse(readOnFx.get());release.countDown();Image image=done.get(5,TimeUnit.SECONDS);assertNotNull(image);assertEquals(64,image.getWidth());assertEquals(32,image.getHeight());}finally{release.countDown();request.cancel();}
    }

    @Test void recycledThumbnailRejectsAnEarlierRowsCompletion()throws Exception{
        fx(()->{var loader=new ManualLoader();var cell=new ProductPhotoSupport.ThumbnailCell<Object>(loader);cell.updateItem(product("A",reference('a')),false);cell.updateItem(product("B",reference('b')),false);
            ImageView image=(ImageView)((VBox)cell.getGraphic()).getChildren().get(0);loader.callbacks.get(0).accept(new WritableImage(10,10));assertNull(image.getImage());var current=new WritableImage(20,20);loader.callbacks.get(1).accept(current);assertSame(current,image.getImage());
            cell.updateItem(null,true);assertNull(cell.getGraphic());loader.callbacks.get(1).accept(current);assertNull(image.getImage());return null;});
    }

    @Test void detachingPreviewCancelsPendingWorkAndReloadsOnReattach()throws Exception{
        fx(()->{var loader=new ManualLoader();var image=new ImageView();var open=new Button();var p=new ProductPhotoSupport.Presenter(image,new Label(),open,loader,false);VBox root=new VBox(image);new Scene(root);p.show(product("A",reference('a')));root.getChildren().clear();
            assertEquals(1,loader.cancelled);loader.callbacks.get(0).accept(new WritableImage(20,20));assertNull(image.getImage());assertTrue(open.isDisabled());
            root.getChildren().add(image);assertEquals(2,loader.callbacks.size());var current=new WritableImage(20,30);loader.callbacks.get(1).accept(current);assertSame(current,image.getImage());return null;});
    }

    @Test void enlargedDialogKeepsProportionsAndCancelsItsOwnRequestOnClose()throws Exception{
        fx(()->{var loader=new ManualLoader();var image=new ImageView();var p=new ProductPhotoSupport.Presenter(image,new Label(),new Button(),loader,false);p.show(product("Botella",reference('a')));loader.callbacks.get(0).accept(new WritableImage(30,100));
            Stage owner=new Stage();owner.setScene(new Scene(new VBox(image),560,600));owner.show();
            try{p.enlarge(owner);Window popup=Window.getWindows().stream().filter(w->w!=owner&&w.getScene()!=null&&w.getScene().lookup("#productPhotoDialog")!=null).findFirst().orElseThrow();
                var large=(ImageView)popup.getScene().lookup("#enlargedProductImage");loader.callbacks.get(1).accept(new WritableImage(300,1000));popup.getScene().getRoot().applyCss();popup.getScene().getRoot().layout();
                assertTrue(large.isPreserveRatio());assertEquals(300,large.getImage().getWidth());assertEquals(1000,large.getImage().getHeight());assertTrue(popup.getWidth()<=Screen.getPrimary().getVisualBounds().getWidth());assertTrue(popup.getHeight()<=Screen.getPrimary().getVisualBounds().getHeight());
                DialogPane pane=(DialogPane)popup.getScene().lookup("#productPhotoDialog");assertTrue(((Button)pane.lookupButton(ButtonType.CLOSE)).isCancelButton());((Button)pane.lookupButton(ButtonType.CLOSE)).fire();assertFalse(popup.isShowing());assertTrue(loader.cancelled>0);
            }finally{owner.close();}return null;});
    }

    @Test void realThumbnailsPreviewAndReadonlyZoomWorkForBothRolesAtReviewSizes()throws Exception{
        String adminPassword="Fixture-"+UUID.randomUUID(),workerPassword="Fixture-"+UUID.randomUUID();var s=InteractiveDemoData.create(InteractiveDemoData.configuration(null),adminPassword,workerPassword).services();
        var store=new ProductImageStore(temporary.resolve("photos"));Path source=temporary.resolve("photo.png");ImageIO.write(new BufferedImage(30,100,BufferedImage.TYPE_INT_RGB),"png",source.toFile());String ref=store.importImage(source);s.products().updateImageFilename("POKER_250",ref);
        for(String username:List.of("admin","elena.torres")){var session=s.identity().authentication().createSession(username,username.equals("admin")?adminPassword:workerPassword).orElseThrow();
            fx(()->{for(int[] size:new int[][]{{1280,800},{800,600},{560,600}}){
                var loader=new FXMLLoader(getClass().getResource("/com/laexclusiva/ui/fxml/inventory_view.fxml"));Parent root=loader.load();InventoryController c=loader.getController();c.setProductImageStore(store);c.setAuthorizationService(s.authorization());c.configure(s.products(),s.inventory(),session);new Scene(root,size[0],size[1]);root.applyCss();root.layout();
                TableView<?> table=(TableView<?>)loader.getNamespace().get("inventoryTable");assertEquals("Foto",table.getColumns().get(0).getText());assertEquals(6,table.getColumns().size());TableColumn<?,?> ids=(TableColumn<?,?>)loader.getNamespace().get("productIdColumn");int selected=-1;for(int i=0;i<table.getItems().size();i++)if("POKER_250".equals(ids.getCellData(i)))selected=i;assertTrue(selected>=0);table.getSelectionModel().select(selected);table.scrollTo(selected);root.layout();
                var view=(ImageView)loader.getNamespace().get("productImagePreview");await(()->view.getImage()!=null);assertEquals("Poker · 250 ml",((Label)loader.getNamespace().get("productImageStatus")).getText());
                assertEquals(54,table.getFixedCellSize());
                assertEquals(!username.equals("admin"),((Button)loader.getNamespace().get("chooseProductImageButton")).isDisabled());assertFalse(((Button)loader.getNamespace().get("enlargeProductImageButton")).isDisabled());
                await(()->root.lookupAll(".photo-thumbnail").stream().anyMatch(n->n instanceof VBox box&&((ImageView)box.getChildren().get(0)).getImage()!=null));
                assertTrue(root.lookupAll(".photo-thumbnail").stream().anyMatch(n->n instanceof VBox box&&((ImageView)box.getChildren().get(0)).getImage()!=null));
                Node photoButton=(Node)loader.getNamespace().get("enlargeProductImageButton");assertTrue(photoButton.localToScene(photoButton.getBoundsInLocal()).getMaxX()<=size[0]+1);assertTrue(view.isPreserveRatio());
                if(size[0]==1280){
                    ((Button)photoButton).fire();
                    Window popup=Window.getWindows().stream().filter(w->w.getScene()!=null&&w.getScene().lookup("#productPhotoDialog")!=null).findFirst().orElseThrow();
                    ImageView enlarged=(ImageView)popup.getScene().lookup("#enlargedProductImage");await(()->enlarged.getImage()!=null);assertTrue(enlarged.isPreserveRatio());
                    DialogPane pane=(DialogPane)popup.getScene().lookup("#productPhotoDialog");((Button)pane.lookupButton(ButtonType.CLOSE)).fire();assertFalse(popup.isShowing());
                }
            }return null;});
        }
    }

    @Test void alternateStatesUseCenteredBadgeWithoutAnEmptyImageSlot() throws Exception {
        fx(() -> {
            var loader = new ManualLoader();
            var cell = new ProductPhotoSupport.ThumbnailCell<Object>(loader);
            cell.updateItem(product("Sin imagen", null), false);
            VBox box = (VBox) cell.getGraphic();
            assertEquals(javafx.geometry.Pos.CENTER, box.getAlignment());
            assertFalse(box.getChildren().get(0).isManaged());
            Label state = (Label) box.getChildren().get(1);
            assertEquals("Sin foto", state.getText());
            assertTrue(state.getStyleClass().contains("photo-thumbnail-state"));
            cell.updateItem(product("Pendiente", reference('b')), false);
            assertEquals("Cargando", state.getText());
            loader.callbacks.get(0).accept(null);
            assertEquals("No disponible", state.getText());
            assertTrue(state.getTooltip().getText().contains("330 ml"));
            return null;
        });
    }

    @Test void replacingPhotoClosesOldZoomAndRejectsItsLateResult() throws Exception {
        fx(() -> {
            var loader = new ManualLoader(); var image = new ImageView();
            var presenter = new ProductPhotoSupport.Presenter(image, new Label(), new Button(), loader, false);
            presenter.show(product("Botella", reference('a')));
            loader.callbacks.get(0).accept(new WritableImage(20, 40));
            Stage owner = new Stage(); owner.setScene(new Scene(new VBox(image), 560, 600)); owner.show();
            try {
                presenter.enlarge(owner);
                Window popup = Window.getWindows().stream().filter(window -> window != owner
                        && window.getScene() != null && window.getScene().lookup("#productPhotoDialog") != null)
                        .findFirst().orElseThrow();
                assertTrue(((Stage) popup).getTitle().contains("330 ml"));
                presenter.show(product("Botella", reference('b')));
                assertFalse(popup.isShowing()); assertNull(image.getImage());
                loader.callbacks.get(1).accept(new WritableImage(30, 60));
                assertNull(image.getImage());
                var replacement = new WritableImage(50, 100);
                loader.callbacks.get(2).accept(replacement); assertSame(replacement, image.getImage());
            } finally { owner.close(); }
            return null;
        });
    }

    @Test void compactSalesKeepsFullProductTooltipSubtotalAndRegistrationReachable() throws Exception {
        String password = "Fixture-" + UUID.randomUUID();
        var s = InteractiveDemoData.create(InteractiveDemoData.configuration(null), password,
                "Fixture-" + UUID.randomUUID()).services();
        var session = s.identity().authentication().createSession("admin", password).orElseThrow();
        fx(() -> {
            var f = new FXMLLoader(getClass().getResource("/com/laexclusiva/ui/fxml/sales_view.fxml"));
            ScrollPane root = f.load();
            SalesController controller = f.getController();
            controller.setAuthorizationService(s.authorization());
            controller.configure(s.products(), s.inventory(), s.customers(), s.sellers(), s.sales(), session);
            Stage stage = new Stage(); stage.setScene(new Scene(root, 560, 600)); stage.show();
            try {
                root.applyCss(); root.layout();
                ComboBox<BeerProduct> combo = (ComboBox<BeerProduct>) f.getNamespace().get("productCombo");
                combo.setValue(s.products().findById("POKER_250"));
                assertTrue(combo.getWidth() > 480);
                assertTrue(combo.getTooltip().getText().contains("250 ml"));
                assertTrue(combo.getTooltip().getText().contains("POKER_250"));
                ((ComboBox<?>) f.getNamespace().get("sellerCombo")).getSelectionModel().selectFirst();
                ((Button) f.getNamespace().get("addLineButton")).fire();
                root.applyCss(); root.layout();
                TableView<?> cart = (TableView<?>) f.getNamespace().get("cartTable");
                assertEquals(1, cart.getItems().size());
                ScrollBar horizontal = cart.lookupAll(".scroll-bar").stream().filter(ScrollBar.class::isInstance)
                        .map(ScrollBar.class::cast).filter(bar -> bar.getOrientation() == javafx.geometry.Orientation.HORIZONTAL)
                        .findFirst().orElseThrow();
                assertTrue(horizontal.isVisible()); horizontal.setValue(horizontal.getMax()); root.layout();
                Node subtotal = cart.lookupAll(".column-header").stream()
                        .filter(node -> node.lookup(".label") instanceof Label label && label.getText().equals("Subtotal"))
                        .findFirst().orElseThrow();
                var header = subtotal.localToScene(subtotal.getBoundsInLocal());
                assertTrue(header.getMaxX() <= 560 && header.getMinX() >= 0);
                Button register = (Button) f.getNamespace().get("registerSaleButton");
                var contentBounds = register.localToScene(register.getBoundsInLocal());
                double target = contentBounds.getMinY() - root.localToScene(root.getViewportBounds()).getMinY();
                double overflow = root.getContent().getLayoutBounds().getHeight() - root.getViewportBounds().getHeight();
                root.setVvalue(Math.min(1, target / overflow)); root.layout();
                var visible = register.localToScene(register.getBoundsInLocal());
                assertTrue(visible.getMinY() >= 0 && visible.getMaxY() <= 600);
                assertFalse(register.isDisabled());
            } finally { stage.close(); }
            return null;
        });
    }

    private static final class SaturatedPool implements AutoCloseable {
        final CountDownLatch release = new CountDownLatch(1);
        final ThreadPoolExecutor workers = new ThreadPoolExecutor(1, 1, 1, TimeUnit.SECONDS,
                new ArrayBlockingQueue<>(1));
        final ScheduledThreadPoolExecutor retries = new ScheduledThreadPoolExecutor(1);
        final Semaphore slots = new Semaphore(1);
        SaturatedPool() throws Exception {
            retries.setRemoveOnCancelPolicy(true);
            var started = new CountDownLatch(1);
            workers.execute(() -> { started.countDown(); try { release.await(); }
                catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); } });
            assertTrue(started.await(5, TimeUnit.SECONDS)); workers.execute(() -> {});
        }
        public void close() throws Exception {
            release.countDown(); workers.shutdownNow(); retries.shutdownNow();
            assertTrue(workers.awaitTermination(5, TimeUnit.SECONDS));
            assertTrue(retries.awaitTermination(5, TimeUnit.SECONDS));
        }
    }

    @Test void temporarySaturationRecoversWithoutReportingAnUnavailablePhoto() throws Exception {
        var bytes = new ByteArrayOutputStream();
        ImageIO.write(new BufferedImage(30, 60, BufferedImage.TYPE_INT_RGB), "png", bytes);
        try (var pool = new SaturatedPool()) {
            var done = new CompletableFuture<Image>(); var busy = new AtomicBoolean();
            var loader = new ProductPhotoSupport.AsyncLoader(ref -> Optional.of(bytes.toByteArray()),
                    pool.workers, pool.retries, pool.slots);
            var request = fx(() -> loader.load(reference('a'), 64, done::complete, () -> busy.set(true)));
            assertFalse(done.isDone()); assertEquals(0, pool.slots.availablePermits());
            pool.release.countDown(); assertNotNull(done.get(5, TimeUnit.SECONDS));
            assertFalse(busy.get()); assertEquals(1, pool.slots.availablePermits()); request.cancel();
        }
    }

    @Test void persistentSaturationIsBoundedAndDistinctFromAnInvalidFile() throws Exception {
        try (var pool = new SaturatedPool()) {
            var busy = new CompletableFuture<Boolean>(); var completed = new AtomicBoolean();
            var reads = new AtomicInteger();
            var loader = new ProductPhotoSupport.AsyncLoader(ref -> { reads.incrementAndGet(); return Optional.empty(); },
                    pool.workers, pool.retries, pool.slots);
            var request = fx(() -> loader.load(reference('a'), 64, image -> completed.set(true),
                    () -> busy.complete(Platform.isFxApplicationThread())));
            // Una segunda petición no puede hacer crecer la cola de recuperación.
            var overflow = new CompletableFuture<Boolean>();
            var extra = fx(() -> loader.load(reference('b'), 64, image -> completed.set(true),
                    () -> overflow.complete(true)));
            assertTrue(overflow.get(5, TimeUnit.SECONDS));
            assertTrue(busy.get(5, TimeUnit.SECONDS)); assertFalse(completed.get()); assertEquals(0, reads.get());
            assertEquals(1, pool.slots.availablePermits()); assertTrue(pool.retries.getQueue().isEmpty());
            request.cancel(); extra.cancel();
        }
    }

    @Test void cancellingAWaitingRequestRemovesItsRetryAndNeverReadsOrPublishes() throws Exception {
        try (var pool = new SaturatedPool()) {
            var read = new AtomicBoolean(); var published = new AtomicBoolean();
            var loader = new ProductPhotoSupport.AsyncLoader(ref -> { read.set(true); return Optional.empty(); },
                    pool.workers, pool.retries, pool.slots);
            var request = fx(() -> loader.load(reference('a'), 64, image -> published.set(true),
                    () -> published.set(true)));
            request.cancel(); request.cancel();
            assertEquals(1, pool.slots.availablePermits()); assertTrue(pool.retries.getQueue().isEmpty());
            pool.release.countDown(); pool.workers.getQueue().clear();
            pool.workers.submit(() -> {}).get(5, TimeUnit.SECONDS); fx(() -> null);
            assertFalse(read.get()); assertFalse(published.get());
        }
    }

    @Test void staleBusyCallbackCannotChangeARecycledCellsCurrentState() throws Exception {
        fx(() -> {
            var busy = new ArrayList<Runnable>();
            ProductPhotoSupport.Loader loader = new ProductPhotoSupport.Loader() {
                public ProductPhotoSupport.Request load(String ref, int size, Consumer<Image> done) {
                    throw new AssertionError("Debe distinguir saturación");
                }
                public ProductPhotoSupport.Request load(String ref, int size, Consumer<Image> done, Runnable occupied) {
                    busy.add(occupied); return () -> {};
                }
            };
            var cell = new ProductPhotoSupport.ThumbnailCell<Object>(loader);
            cell.updateItem(product("A", reference('a')), false);
            cell.updateItem(product("B", reference('b')), false);
            var state = (Label) ((VBox) cell.getGraphic()).getChildren().get(1);
            busy.get(0).run(); assertEquals("Cargando", state.getText());
            busy.get(1).run(); assertEquals("Ocupado", state.getText());
            cell.updateItem(null, true); busy.get(1).run(); assertNull(cell.getGraphic());
            return null;
        });
    }

    @Test void differentPhotosInIsolatedCatalogRemainDistinctAndAlterationsAreNeverCached() throws Exception {
        var store = new ProductImageStore(temporary.resolve("different-photos"));
        var references = new ArrayList<String>();
        for (String filename : List.of("poker_250ml.jpg", "poker_750ml.jpg", "aguila_250ml.jpg",
                "costeñita_175ml.jpg", "costena_bacana_330ml.jpeg", "cola_pola_330ml.jpg")) {
            references.add(store.importImage(Path.of("docs/assets/catalogo-productos").resolve(filename)));
        }
        assertEquals(6, new HashSet<>(references).size());
        var reads = new AtomicInteger();
        var loader = new ProductPhotoSupport.AsyncLoader(ref -> { reads.incrementAndGet(); return store.readImage(ref); });
        fx(() -> {
            var cell = new ProductPhotoSupport.ThumbnailCell<Object>(loader);
            // 24 referencias sintéticas exclusivamente en memoria, seis fotografías originales distintas.
            for (int index = 0; index < 24; index++) {
                String ref = references.get(index % references.size());
                cell.updateItem(product("Aislado-" + index, ref), false);
                var view = (ImageView) ((VBox) cell.getGraphic()).getChildren().get(0);
                await(() -> view.getImage() != null);
                var expected = new Image(new java.io.ByteArrayInputStream(store.readImage(ref).orElseThrow()), 64, 64, true, true);
                var actual = view.getImage();
                assertEquals(expected.getWidth(), actual.getWidth()); assertEquals(expected.getHeight(), actual.getHeight());
                for (int part = 1; part <= 3; part++) {
                    int x = (int) (expected.getWidth() * part / 4), y = (int) (expected.getHeight() * part / 4);
                    assertEquals(expected.getPixelReader().getArgb(x, y), actual.getPixelReader().getArgb(x, y));
                }
            }
            String original = references.get(0);
            Files.copy(store.directory().resolve(references.get(1)), store.directory().resolve(original),
                    StandardCopyOption.REPLACE_EXISTING);
            cell.updateItem(product("Alterado", original), false);
            var state = (Label) ((VBox) cell.getGraphic()).getChildren().get(1);
            await(() -> state.getText().equals("No disponible"));
            assertNull(((ImageView) ((VBox) cell.getGraphic()).getChildren().get(0)).getImage());
            cell.updateItem(product("Actualizado", references.get(1)), false);
            var view = (ImageView) ((VBox) cell.getGraphic()).getChildren().get(0);
            await(() -> view.getImage() != null); cell.updateItem(null, true);
            return null;
        });
        assertEquals(26, reads.get());
    }

    private static <T>T fx(Callable<T> action)throws Exception{FutureTask<T> task=new FutureTask<>(action);Platform.runLater(task);return task.get(120,TimeUnit.SECONDS);}
    private static void await(java.util.function.BooleanSupplier ready){if(ready.getAsBoolean())return;Object key=new Object();long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(20);var timer=new javafx.animation.AnimationTimer(){public void handle(long now){if(ready.getAsBoolean()||System.nanoTime()>deadline){stop();Platform.exitNestedEventLoop(key,null);}}};timer.start();Platform.enterNestedEventLoop(key);assertTrue(ready.getAsBoolean(),"La carga asíncrona debe completarse");}
}
