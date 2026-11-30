package com.laexclusiva.ui.controller;

import javafx.fxml.FXML;
import javafx.scene.control.Label;

public final class StartupErrorController {
    @FXML private Label messageLabel;
    private Runnable retry;
    private Runnable exit;

    public void configure(String message, Runnable retry, Runnable exit) {
        messageLabel.setText(message);
        this.retry = retry;
        this.exit = exit;
    }

    @FXML private void retry() { retry.run(); }
    @FXML private void exit() { exit.run(); }
}
