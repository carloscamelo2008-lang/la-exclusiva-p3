package com.laexclusiva.ui;

import javafx.scene.control.Dialog;
import javafx.scene.control.DialogPane;

/** Aplica la hoja corporativa a ventanas JavaFX independientes de la escena principal. */
public final class ThemeSupport {
    private static final String STYLESHEET = "/com/laexclusiva/ui/css/theme.css";

    private ThemeSupport() { }

    public static void apply(Dialog<?> dialog) {
        if (dialog == null) throw new IllegalArgumentException("El diálogo es obligatorio.");
        apply(dialog.getDialogPane());
    }

    public static void apply(DialogPane pane) {
        if (pane == null) throw new IllegalArgumentException("El panel del diálogo es obligatorio.");
        var resource = ThemeSupport.class.getResource(STYLESHEET);
        if (resource == null) throw new IllegalStateException("No se encontró el tema comercial.");
        String stylesheet = resource.toExternalForm();
        if (!pane.getStylesheets().contains(stylesheet)) pane.getStylesheets().add(stylesheet);
    }
}
