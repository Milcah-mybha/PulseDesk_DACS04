package com.pulsedesk.client;

import javafx.application.Application;

/**
 * Điểm khởi chạy không kế thừa Application để tương thích mọi môi trường JVM 17 + JavaFX.
 */
public final class PulseDeskLauncher {

    private PulseDeskLauncher() {}

    public static void main(String[] args) {
        Application.launch(PulseDeskApp.class, args);
    }
}
