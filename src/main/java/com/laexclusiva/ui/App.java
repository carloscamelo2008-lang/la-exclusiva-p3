package com.laexclusiva.ui;

import com.laexclusiva.repository.UserRepository;
import com.laexclusiva.service.AuthenticationService;
import com.laexclusiva.ui.controller.LoginController;
import com.laexclusiva.ui.controller.StartupErrorController;
import com.laexclusiva.ui.controller.InitialAdministratorController;
import com.laexclusiva.persistence.jdbc.PostgresStartupVerifier.VerificationException;
import javafx.application.Application;
import javafx.application.Platform;
import atlantafx.base.theme.PrimerLight;
import javafx.concurrent.Task;
import javafx.fxml.FXMLLoader;
import javafx.scene.Parent;
import javafx.scene.Scene;
import javafx.stage.Stage;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.Arrays;
import java.util.concurrent.Callable;
import java.util.function.Consumer;
import javafx.geometry.Pos;
import javafx.scene.control.Label;
import javafx.scene.control.ProgressIndicator;
import javafx.scene.layout.VBox;

/** Punto de entrada JavaFX que selecciona una única composición de persistencia. */
public class App extends Application {

    private ApplicationServices applicationServices;
    private boolean compositionSelectedForStartup;

    /** Constructor reservado para el lanzador JavaFX, que selecciona persistencia desde el entorno. */
    public App() { }

    /**
     * Inyecta una composición explícita para recorridos controlados y pruebas.
     *
     * @param applicationServices composición compartida con controladores y servicios
     * @throws IllegalArgumentException si la composición es nula
     */
    public App(ApplicationServices applicationServices) {
        if (applicationServices == null) throw new IllegalArgumentException("La composición es obligatoria.");
        this.applicationServices = applicationServices;
        this.compositionSelectedForStartup = true;
    }

    public UserRepository getUserRepository() {
        return services().identity().users();
    }

    /** Reutiliza la autoridad compartida para todo el ciclo JavaFX. */
    public AuthenticationService getAuthenticationService() {
        return services().identity().authentication();
    }

    public void initializeInitialAdmin(String adminPass) {
        try {
            services().identity().bootstrapInitialAdministrator("admin", adminPass);
            compositionSelectedForStartup = true;
        } catch (IllegalArgumentException | IllegalStateException invalid) {
            throw new IllegalStateException("Defina LAEXCLUSIVA_INITIAL_ADMIN_PASSWORD con una contraseña que cumpla la política.");
        }
    }

    public void processInitialization() {
        ApplicationServices selected = services();
        if (selected.identity().users().findAll().isEmpty()) {
            String initialAdminPass = System.getenv("LAEXCLUSIVA_INITIAL_ADMIN_PASSWORD");
            String initialUsername = System.getenv().getOrDefault("LAEXCLUSIVA_INITIAL_ADMIN_USERNAME", "admin");
            try {
                selected.identity().bootstrapInitialAdministrator(initialUsername, initialAdminPass);
            } catch (IllegalArgumentException | IllegalStateException failure) {
                throw new IllegalStateException("Configure un usuario administrador y una contraseña inicial que cumpla la política.");
            }
        }
    }

    @Override
    public void start(Stage primaryStage) throws Exception {
        Application.setUserAgentStylesheet(new PrimerLight().getUserAgentStylesheet());
        if (compositionSelectedForStartup) {
            // Las composiciones inyectadas conservan su ruta interna para pruebas.
            processInitialization();
            showLogin(primaryStage);
            return;
        }
        startCommercial(primaryStage);
    }

    private record StartupResult(ApplicationServices services, boolean needsAdministrator) { }

    private void startCommercial(Stage stage) {
        applicationServices = null;
        var progress = new VBox(14, new ProgressIndicator(), new Label("Verificando PostgreSQL…"));
        progress.setAlignment(Pos.CENTER);
        progress.getStyleClass().add("login-content");
        showStartupScene(stage, "Verificando el arranque", progress);
        runInBackground(() -> {
            var selected = ApplicationServices.commercialFromEnvironment(System.getenv());
            return new StartupResult(selected, selected.identity().needsInitialAdministrator());
        }, result -> {
            applicationServices = result.services();
            try {
                if (result.needsAdministrator()) showInitialAdministrator(stage);
                else showLogin(stage);
            } catch (IOException failure) {
                showStartupFailure(stage, failure);
            }
        }, failure -> showStartupFailure(stage, failure));
    }

    private void showStartupFailure(Stage stage, Throwable failure) {
        applicationServices = null;
        String message = failure instanceof VerificationException verification
                ? switch (verification.getFailure()) {
                    case CONNECTION_FAILED -> "No se pudo conectar con PostgreSQL local. Comprueba que el servicio esté activo.";
                    case INCOMPATIBLE_SCHEMA -> "El esquema comercial es incompatible. Comprueba que estén aplicadas las migraciones hasta V118.";
                    case INSUFFICIENT_PRIVILEGES -> "El usuario de PostgreSQL no tiene los permisos mínimos requeridos.";
                }
                : failure instanceof IllegalArgumentException
                    ? "Revisa el modo PostgreSQL, la URL local y las credenciales de la aplicación."
                    : "No se pudo completar el arranque comercial. Comprueba el servicio y la configuración de PostgreSQL.";
        try {
            var loader = new FXMLLoader(getClass().getResource("/com/laexclusiva/ui/fxml/startup_error_view.fxml"));
            Parent root = loader.load();
            StartupErrorController controller = loader.getController();
            controller.configure(message, () -> startCommercial(stage), Platform::exit);
            showStartupScene(stage, "Arranque bloqueado", root);
        } catch (IOException unavailable) {
            Platform.exit();
        }
    }

    private void showInitialAdministrator(Stage stage) throws IOException {
        var loader = new FXMLLoader(getClass().getResource("/com/laexclusiva/ui/fxml/initial_administrator_view.fxml"));
        Parent root = loader.load();
        InitialAdministratorController controller = loader.getController();
        var identity = services().identity();
        controller.configure((username, password) -> runInBackground(() -> {
            try {
                return identity.bootstrapInitialAdministrator(username, new String(password));
            } finally {
                Arrays.fill(password, '\0');
            }
        }, created -> {
            try {
                // Si otra instancia ya creó una cuenta, ambos caminos continúan al login.
                showLogin(stage);
            } catch (IOException failure) {
                showStartupFailure(stage, failure);
            }
        }, failure -> controller.showFailure(failure instanceof IllegalArgumentException
                ? "Revisa el nombre de usuario y la política de contraseñas."
                : "No se pudo confirmar el alta. Si ya se creó una cuenta, el próximo intento abrirá el login.")));
        showStartupScene(stage, "Primer administrador", root);
    }

    private void showStartupScene(Stage stage, String title, Parent root) {
        var scene = new Scene(root, 540, 450);
        scene.getStylesheets().add(getClass().getResource("/com/laexclusiva/ui/css/theme.css").toExternalForm());
        stage.setTitle("La Exclusiva · " + title);
        stage.setMinWidth(400);
        stage.setMinHeight(370);
        stage.setScene(scene);
        stage.show();
    }

    private static <T> void runInBackground(Callable<T> operation, Consumer<T> success, Consumer<Throwable> failure) {
        Task<T> task = new Task<>() {
            @Override protected T call() throws Exception { return operation.call(); }
        };
        task.setOnSucceeded(event -> success.accept(task.getValue()));
        task.setOnFailed(event -> failure.accept(task.getException()));
        Thread worker = new Thread(task, "la-exclusiva-arranque");
        worker.setDaemon(true);
        worker.start();
    }

    private void showLogin(Stage primaryStage) throws IOException {
        FXMLLoader loader = new FXMLLoader(getClass().getResource("/com/laexclusiva/ui/fxml/login_view.fxml"));
        Parent root = loader.load();

        LoginController loginController = loader.getController();
        loginController.setApplicationServices(applicationServices);
        loginController.setOnLogout(() -> {
            try {
                showLogin(primaryStage);
            } catch (IOException failure) {
                throw new UncheckedIOException(failure);
            }
        });

        // Libera la ventana nativa y sus cambios de maximización pendientes antes de mostrar el Login.
        primaryStage.hide();
        primaryStage.setTitle("La Exclusiva - Iniciar Sesión");
        primaryStage.setMaximized(false);
        primaryStage.setMinWidth(400);
        primaryStage.setMinHeight(370);
        primaryStage.setScene(new Scene(root, 400, 340));
        primaryStage.sizeToScene();
        primaryStage.centerOnScreen();
        primaryStage.show();
    }

    /** Impide acceder a repositorios antes de que el arranque seleccione su composición. */
    private ApplicationServices services() {
        if (applicationServices == null) throw new IllegalStateException(
                "La composición de persistencia todavía no fue seleccionada.");
        return applicationServices;
    }

    public static void main(String[] args) {
        launch(args);
    }
}
