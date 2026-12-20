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
        boolean rmiOnline,
        int rmiPort,
        boolean rmiSslEnabled,
        String summaryText,
        String detailMessage
) {
    public HealthStatusDto(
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
        this(serverUp, sqliteConnected, sqliteDatabase, mlServiceOnline, mlServiceUrl,
                httpPort, tcpPort, udpPort, filePort, false, 1099, false, summaryText, detailMessage);
    }

    public static HealthStatusDto starting(String summary) {
        return new HealthStatusDto(false, false, "", false, "", 8080, 8888, 8889, 8890, false, 1099, false, summary, null);
    }
}
