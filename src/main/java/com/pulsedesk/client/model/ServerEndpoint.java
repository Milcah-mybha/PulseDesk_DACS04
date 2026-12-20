package com.pulsedesk.client.model;

public record ServerEndpoint(
        String host,
        int httpPort,
        int tcpPort,
        int udpPort,
        int filePort,
        int rmiPort,
        String serverName,
        EndpointSource source
) {
    public ServerEndpoint(
            String host,
            int httpPort,
            int tcpPort,
            int udpPort,
            int filePort,
            String serverName,
            EndpointSource source
    ) {
        this(host, httpPort, tcpPort, udpPort, filePort, 1099, serverName, source);
    }

    public static ServerEndpoint defaultLocal() {
        return new ServerEndpoint("127.0.0.1", 8080, 8888, 8889, 8890, 1099, "PulseDesk Local", EndpointSource.LOCAL_EMBEDDED);
    }

    public String httpOrigin() {
        return "http://" + host + ":" + httpPort;
    }

    public String apiRoot() {
        return httpOrigin() + "/api";
    }
}
