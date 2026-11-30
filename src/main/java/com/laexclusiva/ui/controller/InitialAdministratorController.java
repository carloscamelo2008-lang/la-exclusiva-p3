package com.laexclusiva.ui.controller;

import java.util.Arrays;
import java.util.function.BiConsumer;
import javafx.fxml.FXML;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.PasswordField;
import javafx.scene.control.TextField;

public final class InitialAdministratorController {
    @FXML private TextField usernameField;
    @FXML private PasswordField passwordField;
    @FXML private PasswordField confirmationField;
    @FXML private Button createButton;
    @FXML private Label messageLabel;
    private BiConsumer<String, char[]> create;

    /** La operación receptora toma la propiedad de la contraseña y limpia el arreglo al terminar. */
    public void configure(BiConsumer<String, char[]> create) {
        this.create = create;
    }

    @FXML
    private void submit() {
        if (createButton.isDisabled()) return;
        char[] password = passwordField.getText().toCharArray();
        char[] confirmation = confirmationField.getText().toCharArray();
        boolean matches = Arrays.equals(password, confirmation);
        Arrays.fill(confirmation, '\0');
        clearPasswords();
        String username = usernameField.getText();
        if (!matches || password.length == 0 || username.isBlank()) {
            Arrays.fill(password, '\0');
            showFailure("Completa los campos y verifica que ambas contraseñas coincidan.");
            return;
        }
        createButton.setDisable(true);
        usernameField.setDisable(true);
        passwordField.setDisable(true);
        confirmationField.setDisable(true);
        messageLabel.setText("Creando la cuenta…");
        try {
            create.accept(username, password);
        } catch (RuntimeException failure) {
            Arrays.fill(password, '\0');
            showFailure("No se pudo iniciar el alta.");
        }
    }

    public void showFailure(String message) {
        clearPasswords();
        createButton.setDisable(false);
        usernameField.setDisable(false);
        passwordField.setDisable(false);
        confirmationField.setDisable(false);
        messageLabel.setText(message);
        passwordField.requestFocus();
    }

    private void clearPasswords() {
        passwordField.setText("");
        confirmationField.setText("");
    }
}
