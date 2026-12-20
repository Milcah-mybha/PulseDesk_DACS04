package com.pulsedesk.client.model;

public record HealthStatusDto(
        boolean serverUp,
        boolean sqliteConnected,
        String sqliteDatabase,
        boolean mlServiceOnline,
        String mlServiceUrl,
        int httpPort,
        int tcpPort,
        int udpPort,
        int filePort,
        String summaryText,
        String detailMessage
) {
    public static HealthStatusDto starting(String summary) {
        return new HealthStatusDto(false, false, "", false, "", 8080, 8888, 8889, 8890, summary, null);
    }
}
