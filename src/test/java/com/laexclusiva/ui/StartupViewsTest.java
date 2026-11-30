package com.laexclusiva.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.laexclusiva.ui.controller.InitialAdministratorController;
import com.laexclusiva.ui.controller.StartupErrorController;
import java.util.Arrays;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import javafx.application.Platform;
import javafx.fxml.FXMLLoader;
import javafx.scene.Parent;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.PasswordField;
import javafx.scene.control.TextField;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

class StartupViewsTest {
    @BeforeAll
    static void startToolkit() {
        try {
            Platform.startup(() -> Platform.setImplicitExit(false));
        } catch (IllegalStateException alreadyStarted) {
            // Las pruebas JavaFX comparten el toolkit.
        }
    }

    @Test
    void setupClearsPasswordsAndOnlySubmitsMatchingInput() throws Exception {
        onFx(() -> {
            var loader = view("initial_administrator_view.fxml");
            Parent root = loader.load();
            var scene = new Scene(root, 800, 600);
            scene.getStylesheets().add(App.class.getResource("/com/laexclusiva/ui/css/theme.css").toExternalForm());
            root.applyCss();
            root.layout();
            InitialAdministratorController controller = loader.getController();
            AtomicInteger submissions = new AtomicInteger();
            controller.configure((username, password) -> {
                try {
                    assertEquals("operador", username);
                    submissions.incrementAndGet();
                } finally {
                    Arrays.fill(password, '\0');
                }
            });
            var username = (TextField) root.lookup("#usernameField");
            var password = (PasswordField) root.lookup("#passwordField");
            var confirmation = (PasswordField) root.lookup("#confirmationField");
            var submit = (Button) root.lookup("#createButton");
            username.setText("operador");
            password.setText("secret-test-only");
            confirmation.setText("distinta");
            submit.fire();
            assertEquals(0, submissions.get());
            assertEquals("", password.getText());
            assertEquals("", confirmation.getText());
            password.setText("secret-test-only");
            confirmation.setText("secret-test-only");
            submit.fire();
            assertEquals(1, submissions.get());
            assertTrue(submit.isDisabled());
            controller.showFailure("Prueba");
            assertFalse(submit.isDisabled());
            assertEquals("", password.getText());
            assertEquals("", confirmation.getText());
            return null;
        });
    }

    @Test
    void blockedViewCanRetryOrExit() throws Exception {
        onFx(() -> {
            var loader = view("startup_error_view.fxml");
            Parent root = loader.load();
            new Scene(root, 1280, 800);
            StartupErrorController controller = loader.getController();
            AtomicInteger retries = new AtomicInteger();
            AtomicInteger exits = new AtomicInteger();
            controller.configure("Esquema incompatible.", retries::incrementAndGet, exits::incrementAndGet);
            root.applyCss();
            root.layout();
            for (var node : root.lookupAll(".button")) {
                ((Button) node).fire();
            }
            assertEquals(1, retries.get());
            assertEquals(1, exits.get());
            return null;
        });
    }

    private static FXMLLoader view(String name) {
        return new FXMLLoader(App.class.getResource("/com/laexclusiva/ui/fxml/" + name));
    }

    private static <T> T onFx(java.util.concurrent.Callable<T> action) throws Exception {
        var task = new FutureTask<>(action);
        Platform.runLater(task);
        return task.get(10, TimeUnit.SECONDS);
    }
}
