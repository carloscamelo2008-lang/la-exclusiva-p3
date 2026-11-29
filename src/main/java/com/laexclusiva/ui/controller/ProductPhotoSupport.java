package com.laexclusiva.ui.controller;

import com.laexclusiva.model.BeerProduct;
import com.laexclusiva.service.ProductImageStore;
import java.io.ByteArrayInputStream;
import java.util.Optional;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import java.util.function.Function;
import javafx.application.Platform;
import javafx.geometry.Rectangle2D;
import javafx.scene.control.*;
import javafx.scene.image.Image;
import javafx.scene.image.ImageView;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import javafx.stage.Screen;
import javafx.stage.Window;

/** Presentación asíncrona: no escribe fotos, referencias ni datos comerciales. */
final class ProductPhotoSupport {
    interface Request { void cancel(); }
    interface Loader {
        Request load(String reference, int size, Consumer<Image> completed);
        default Request load(String reference, int size, Consumer<Image> completed, Runnable busy) {
            return load(reference, size, completed);
        }
    }

    private static final AtomicInteger THREAD_ID = new AtomicInteger();
    private static final ThreadPoolExecutor WORKERS = new ThreadPoolExecutor(2, 2, 30, TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(64), action -> {
                Thread thread = new Thread(action, "product-photo-" + THREAD_ID.incrementAndGet());
                thread.setDaemon(true);
                return thread;
            }, new ThreadPoolExecutor.AbortPolicy());
    static { WORKERS.allowCoreThreadTimeOut(true); }
    private static final Semaphore RETRY_SLOTS = new Semaphore(64);
    private static final ScheduledThreadPoolExecutor RETRIES = new ScheduledThreadPoolExecutor(1, action -> {
        Thread thread = new Thread(action, "product-photo-retry"); thread.setDaemon(true); return thread;
    });
    static { RETRIES.setRemoveOnCancelPolicy(true); RETRIES.setKeepAliveTime(30, TimeUnit.SECONDS);
        RETRIES.allowCoreThreadTimeOut(true); }

    /** Dos lectores como máximo y cola acotada; nunca se ejecuta IO en el hilo JavaFX. */
    static final class AsyncLoader implements Loader {
        private final Function<String, Optional<byte[]>> reader;
        private final ThreadPoolExecutor workers;
        private final ScheduledThreadPoolExecutor retries;
        private final Semaphore retrySlots;
        AsyncLoader(ProductImageStore store) { this(store::readImage); }
        AsyncLoader(Function<String, Optional<byte[]>> reader) { this(reader, WORKERS, RETRIES, RETRY_SLOTS); }
        AsyncLoader(Function<String, Optional<byte[]>> reader, ThreadPoolExecutor workers,
                    ScheduledThreadPoolExecutor retries, Semaphore retrySlots) {
            this.reader = reader; this.workers = workers; this.retries = retries; this.retrySlots = retrySlots;
        }

        @Override public Request load(String reference, int size, Consumer<Image> completed) {
            return load(reference, size, completed, () -> {});
        }

        /** Hasta 20 reintentos cada 100 ms; máximo 64 solicitudes en espera compartidas. */
        @Override public Request load(String reference, int size, Consumer<Image> completed, Runnable busy) {
            final class Loading implements Request {
                private volatile boolean cancelled;
                private FutureTask<Void> task;
                private ScheduledFuture<?> retry;
                private int attempts;
                private boolean ownsRetrySlot;

                synchronized void submit() {
                    if (cancelled) return;
                    task = new FutureTask<>(() -> { read(); return null; });
                    try {
                        workers.execute(task);
                        releaseSlot();
                    } catch (RejectedExecutionException saturated) {
                        if (++attempts > 20 || (!ownsRetrySlot && !(ownsRetrySlot = retrySlots.tryAcquire()))) {
                            releaseSlot();
                            Platform.runLater(() -> { if (!cancelled) busy.run(); });
                            return;
                        }
                        try { retry = retries.schedule(this::submit, 100, TimeUnit.MILLISECONDS); }
                        catch (RejectedExecutionException stopped) {
                            releaseSlot();
                            Platform.runLater(() -> { if (!cancelled) busy.run(); });
                        }
                    }
                }

                private void releaseSlot() {
                    if (ownsRetrySlot) { ownsRetrySlot = false; retrySlots.release(); }
                }

                @Override public synchronized void cancel() {
                    cancelled = true;
                    if (retry != null) retry.cancel(false);
                    if (task != null) { task.cancel(true); workers.remove(task); }
                    releaseSlot();
                }

                private void read() {
                    Image image = null;
                    try {
                        var bytes = reader.apply(reference);
                        if (Thread.currentThread().isInterrupted() || cancelled) return;
                        if (bytes.isPresent()) {
                            Image decoded = new Image(new ByteArrayInputStream(bytes.get()), size, size, true, true);
                            if (!decoded.isError()) image = decoded;
                        }
                    } catch (RuntimeException unavailable) {
                        // El detalle del error o la ruta local no se filtran a la vista.
                    }
                    Image result = image;
                    if (!Thread.currentThread().isInterrupted() && !cancelled) {
                        Platform.runLater(() -> { if (!cancelled) completed.accept(result); });
                    }
                }
            }
            Loading loading = new Loading(); loading.submit(); return loading;
        }
    }

    /** Cada solicitud tiene una generación: una respuesta tardía no reutiliza una selección anterior. */
    static final class Presenter {
        private final ImageView image;
        private final Label status;
        private final Button enlarge;
        private final boolean miniature;
        private Loader loader;
        private Request pending;
        private long generation;
        private String reference;
        private String name;
        private BeerProduct selected;
        private boolean suspended;
        private Dialog<Void> dialog;

        Presenter(ImageView image, Label status, Button enlarge, Loader loader, boolean miniature) {
            this.image = image; this.status = status; this.enlarge = enlarge; this.loader = loader;
            this.miniature = miniature;
            image.setPreserveRatio(true);
            if (enlarge != null) enlarge.setDisable(true);
            image.sceneProperty().addListener((observable, previous, current) -> {
                if (previous != null && current == null) {
                    suspended = true;
                    cancel(); image.setImage(null);
                    if (enlarge != null) enlarge.setDisable(true);
                    if (dialog != null) dialog.close();
                } else if (current != null && suspended) {
                    suspended = false;
                    show(selected);
                }
            });
        }

        void setLoader(Loader loader) { cancel(); this.loader = loader; show(selected); }
        void cancel() { generation++; if (pending != null) { pending.cancel(); pending = null; } }

        void show(BeerProduct product) {
            // Una actualización o selección distinta invalida también el visor ya abierto.
            if (dialog != null && dialog.isShowing()) dialog.close();
            cancel(); image.setImage(null);
            selected = product == null ? null : product.copy();
            if (enlarge != null) enlarge.setDisable(true);
            reference = product == null ? null : product.getImageFilename();
            name = product == null ? "Producto" : product.getName() + " · " + product.getVolumeMl() + " ml";
            if (reference == null) { state(miniature ? "Sin foto" : "Sin fotografía"); return; }
            state(miniature ? "Cargando" : "Cargando fotografía…");
            long expected = generation;
            pending = loader.load(reference, miniature ? 64 : 320, loaded -> {
                if (expected != generation) return;
                pending = null;
                image.setImage(loaded);
                state(loaded == null ? (miniature ? "No disponible" : "Fotografía no disponible o alterada")
                        : (miniature ? "" : name));
                if (enlarge != null) enlarge.setDisable(loaded == null);
            }, () -> {
                if (expected != generation) return;
                pending = null;
                state(miniature ? "Ocupado" : "Carga ocupada. Vuelva a seleccionar el producto.");
            });
        }

        private void state(String text) {
            status.setText(text);
            if (miniature) {
                image.setManaged(image.getImage() != null);
                image.setVisible(image.getImage() != null);
                status.setTooltip(text.isBlank() ? null : new Tooltip(name + ": " + text));
            }
            image.setAccessibleText("Fotografía de " + name + (text.isBlank() ? "" : ": " + text));
            status.setAccessibleText(image.getAccessibleText());
            status.setVisible(!text.isBlank()); status.setManaged(!text.isBlank());
        }

        void enlarge(Window owner) {
            if (reference == null || image.getImage() == null) return;
            if (dialog != null && dialog.isShowing()) { dialog.getDialogPane().requestFocus(); return; }
            dialog = new Dialog<>();
            if (owner != null) dialog.initOwner(owner);
            dialog.setTitle("Fotografía · " + name); dialog.setHeaderText(name); dialog.setResizable(true);
            dialog.getDialogPane().setId("productPhotoDialog");
            dialog.getDialogPane().getStylesheets().add(ProductPhotoSupport.class.getResource(
                    "/com/laexclusiva/ui/css/theme.css").toExternalForm());
            dialog.getDialogPane().getStyleClass().add("photo-dialog");
            dialog.getDialogPane().getButtonTypes().add(ButtonType.CLOSE);
            ((Button) dialog.getDialogPane().lookupButton(ButtonType.CLOSE)).setText("Cerrar");
            ImageView large = new ImageView(); large.setId("enlargedProductImage"); large.setPreserveRatio(true); large.setSmooth(true);
            Label message = new Label("Cargando fotografía…"); message.setWrapText(true);
            StackPane frame = new StackPane(large, message); frame.getStyleClass().add("photo-large-frame"); frame.setMinSize(0,0);
            var screens = owner == null ? java.util.List.<Screen>of() : Screen.getScreensForRectangle(
                    owner.getX(), owner.getY(), owner.getWidth(), owner.getHeight());
            Rectangle2D area = screens.isEmpty() ? Screen.getPrimary().getVisualBounds() : screens.get(0).getVisualBounds();
            double availableWidth = Math.min(area.getWidth(), owner == null ? area.getWidth() : owner.getWidth());
            double availableHeight = Math.min(area.getHeight(), owner == null ? area.getHeight() : owner.getHeight());
            frame.setPrefSize(Math.min(720, Math.max(160, availableWidth - 80)),
                    Math.min(560, Math.max(100, availableHeight - 180)));
            large.fitWidthProperty().bind(frame.widthProperty().subtract(24));
            large.fitHeightProperty().bind(frame.heightProperty().subtract(24));
            dialog.getDialogPane().setContent(frame);
            Dialog<Void> opened = dialog;
            String selectedName = name;
            Request loading = loader.load(reference, 1400, loaded -> {
                if (!opened.isShowing()) return;
                large.setImage(loaded); large.setAccessibleText("Fotografía ampliada de " + selectedName);
                message.setText(loaded == null ? "Fotografía no disponible o alterada" : "");
                message.setVisible(loaded == null);
            }, () -> {
                if (!opened.isShowing()) return;
                message.setText("Carga ocupada. Cierre y vuelva a abrir la fotografía.");
                message.setVisible(true);
            });
            dialog.setOnHidden(event -> loading.cancel());
            dialog.show();
        }
    }

    static final class ThumbnailCell<T> extends TableCell<T, BeerProduct> {
        private final ImageView image = new ImageView();
        private final Label status = new Label();
        private final VBox box = new VBox(2, image, status);
        private final Presenter presenter;
        ThumbnailCell(Loader loader) {
            getStyleClass().add("photo-cell");
            image.setFitWidth(40); image.setFitHeight(42); image.setSmooth(true);
            setAlignment(javafx.geometry.Pos.CENTER);
            box.getStyleClass().add("photo-thumbnail"); box.setAlignment(javafx.geometry.Pos.CENTER);
            status.setWrapText(true); status.setMaxWidth(62); status.getStyleClass().add("photo-thumbnail-state");
            presenter = new Presenter(image,status,null,loader,true);
        }
        @Override protected void updateItem(BeerProduct product, boolean empty) {
            super.updateItem(product,empty); presenter.show(empty ? null : product);
            setText(null); setGraphic(empty || product == null ? null : box);
        }
    }
}
