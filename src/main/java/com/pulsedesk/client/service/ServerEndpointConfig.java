package com.pulsedesk.client.service;

import com.pulsedesk.client.model.EndpointSource;
import com.pulsedesk.client.model.ServerEndpoint;

import java.io.File;
import java.io.FileInputStream;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.InterfaceAddress;
import java.net.NetworkInterface;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.util.Enumeration;
import java.util.LinkedHashSet;
import java.util.Properties;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Cấu hình địa chỉ & cổng PulseDesk Server phía Client:
 * Ưu tiên: Biến môi trường/sysprop -> pulsedesk-client.properties -> cấu hình IP lưu cục bộ (.properties)
 *          -> Tự dò tìm LAN qua UDP 8891 -> 127.0.0.1 fallback.
 */
public final class ServerEndpointConfig {

    public static final String DISCOVER_REQUEST = "PULSEDESK_DISCOVER_V1";
    public static final String DISCOVER_RESPONSE_PREFIX = "PULSEDESK_SERVER_V1|";
    public static final int DEFAULT_DISCOVERY_PORT = 8891;
    private static final String CLIENT_PROPS_FILE = "pulsedesk-client.properties";

    public record NormalizedHost(String host, Integer port) {}

    private static final AtomicBoolean INITIALIZED = new AtomicBoolean(false);
    private static volatile ServerEndpoint current = ServerEndpoint.defaultLocal();
    private static volatile LocalClientConfig localConfig = new LocalClientConfig();

    private ServerEndpointConfig() {}

    public static void setLocalConfig(LocalClientConfig config) {
        if (config != null) {
            localConfig = config;
        }
    }

    public static LocalClientConfig getLocalConfig() {
        return localConfig;
    }

    public static ServerEndpoint getCurrent() {
        return current;
    }

    public static String httpOrigin() {
        return current.httpOrigin();
    }

    public static String apiRoot() {
        return current.apiRoot();
    }

    public static boolean isLocalHost() {
        return isLocalAddress(current.host());
    }

    public static boolean isClientOnlyMode() {
        return "true".equalsIgnoreCase(System.getenv("PULSEDESK_CLIENT_ONLY"))
                || "true".equalsIgnoreCase(System.getProperty("pulsedesk.clientOnly"));
    }

    public static boolean isLocalAddress(String host) {
        if (host == null || host.isBlank()) return true;
        String h = host.trim().toLowerCase();
        return h.equals("127.0.0.1") || h.equals("localhost") || h.equals("::1");
    }

    public static NormalizedHost normalizeHost(String raw) {
        if (raw == null) return new NormalizedHost("", null);
        String cleaned = raw.trim();
        if (cleaned.isEmpty()) return new NormalizedHost("", null);
        if (cleaned.startsWith("http://")) cleaned = cleaned.substring(7);
        else if (cleaned.startsWith("https://")) cleaned = cleaned.substring(8);

        int slash = cleaned.indexOf('/');
        if (slash >= 0) cleaned = cleaned.substring(0, slash);
        int q = cleaned.indexOf('?');
        if (q >= 0) cleaned = cleaned.substring(0, q);
        cleaned = cleaned.trim();

        if (cleaned.startsWith("[")) {
            int endBracket = cleaned.indexOf(']');
            if (endBracket > 0) {
                String hostPart = cleaned.substring(1, endBracket);
                String rest = cleaned.substring(endBracket + 1);
                if (rest.startsWith(":")) {
                    Integer p = parseValidPort(rest.substring(1));
                    return new NormalizedHost(hostPart, p);
                }
                return new NormalizedHost(hostPart, null);
            }
        }

        int colonIdx = cleaned.lastIndexOf(':');
        if (colonIdx > 0 && cleaned.indexOf(':') == colonIdx) {
            String hostPart = cleaned.substring(0, colonIdx).trim();
            Integer p = parseValidPort(cleaned.substring(colonIdx + 1).trim());
            return new NormalizedHost(hostPart, p);
        }
        return new NormalizedHost(cleaned, null);
    }

    public static void initialize() {
        initialize(false);
    }

    public static void initialize(boolean force) {
        if (!force && !INITIALIZED.compareAndSet(false, true)) return;

        // 1. Env / System Property
        String envRaw = firstNonBlank(System.getProperty("pulsedesk.server.host"), System.getenv("PULSEDESK_SERVER_HOST"));
        if (!envRaw.isEmpty()) {
            NormalizedHost nh = normalizeHost(envRaw);
            if (!nh.host().isEmpty()) {
                int httpPort = parsePortOrDefault(firstNonBlank(System.getProperty("pulsedesk.http.port"), System.getenv("PULSEDESK_HTTP_PORT")),
                        nh.port() != null ? nh.port() : 8080);
                int tcpPort = parsePortOrDefault(firstNonBlank(System.getProperty("pulsedesk.tcp.port"), System.getenv("PULSEDESK_TCP_PORT")), 8888);
                int udpPort = parsePortOrDefault(firstNonBlank(System.getProperty("pulsedesk.udp.port"), System.getenv("PULSEDESK_UDP_PORT")), 8889);
                int filePort = parsePortOrDefault(firstNonBlank(System.getProperty("pulsedesk.file.port"), System.getenv("PULSEDESK_FILE_PORT")), 8890);
                int rmiPort = parsePortOrDefault(firstNonBlank(System.getProperty("pulsedesk.rmi.port"), System.getenv("PULSEDESK_RMI_PORT")), 1099);
                applyEndpoint(nh.host(), httpPort, tcpPort, udpPort, filePort, rmiPort, "PulseDesk-Server", EndpointSource.ENV_OR_FILE, false);
                return;
            }
        }

        // 2. Optional pulsedesk-client.properties in working dir or ~/.pulsedesk/
        for (File propsFile : candidateClientPropsFiles()) {
            if (propsFile.isFile()) {
                try (FileInputStream in = new FileInputStream(propsFile)) {
                    Properties props = new Properties();
                    props.load(in);
                    String rawHost = props.getProperty("server.host", "").trim();
                    NormalizedHost nh = normalizeHost(rawHost);
                    if (!nh.host().isEmpty()) {
                        int httpPort = parsePortOrDefault(props.getProperty("server.httpPort", ""), nh.port() != null ? nh.port() : 8080);
                        int tcpPort = parsePortOrDefault(props.getProperty("server.tcpPort", ""), 8888);
                        int udpPort = parsePortOrDefault(props.getProperty("server.udpPort", ""), 8889);
                        int filePort = parsePortOrDefault(props.getProperty("server.filePort", ""), 8890);
                        int rmiPort = parsePortOrDefault(props.getProperty("server.rmiPort", ""), 1099);
                        String name = props.getProperty("server.name", "PulseDesk-Server").trim();
                        applyEndpoint(nh.host(), httpPort, tcpPort, udpPort, filePort, rmiPort,
                                name.isEmpty() ? "PulseDesk-Server" : name, EndpointSource.ENV_OR_FILE, false);
                        return;
                    }
                } catch (Exception ignored) {
                }
            }
        }

        // 3. Saved IP in LocalClientConfig (.properties)
        String savedRaw = localConfig.get("server.host", "");
        NormalizedHost saved = normalizeHost(savedRaw);
        if (!saved.host().isEmpty()) {
            int httpPort = localConfig.getInt("server.httpPort", saved.port() != null ? saved.port() : 8080);
            int tcpPort = localConfig.getInt("server.tcpPort", 8888);
            int udpPort = localConfig.getInt("server.udpPort", 8889);
            int filePort = localConfig.getInt("server.filePort", 8890);
            int rmiPort = localConfig.getInt("server.rmiPort", 1099);
            applyEndpoint(saved.host(), httpPort, tcpPort, udpPort, filePort, rmiPort, "PulseDesk-Server", EndpointSource.SAVED_SETTING, false);
            return;
        }

        // 4. Bundled default LAN Server configured at packaging time (if present)
        ServerEndpoint bundled = resolveBundledDefaultEndpoint();
        if (bundled != null) {
            applyEndpoint(bundled.host(), bundled.httpPort(), bundled.tcpPort(), bundled.udpPort(),
                    bundled.filePort(), bundled.rmiPort(), bundled.serverName(), EndpointSource.BUNDLED_DEFAULT, false);
            return;
        }

        // 5. Default local fallback
        applyEndpoint("127.0.0.1", 8080, 8888, 8889, 8890, 1099, "PulseDesk Local", EndpointSource.LOCAL_EMBEDDED, false);
    }

    public static ServerEndpoint defaultEndpoint() {
        ServerEndpoint bundled = resolveBundledDefaultEndpoint();
        return bundled != null ? bundled : ServerEndpoint.defaultLocal();
    }

    private static ServerEndpoint resolveBundledDefaultEndpoint() {
        String rawHost = firstNonBlank(
                System.getProperty("pulsedesk.default.server.host"),
                System.getenv("PULSEDESK_DEFAULT_SERVER_HOST")
        );
        if (!rawHost.isEmpty()) {
            NormalizedHost nh = normalizeHost(rawHost);
            if (!nh.host().isEmpty()) {
                int httpPort = parsePortOrDefault(firstNonBlank(System.getProperty("pulsedesk.default.http.port"), System.getenv("PULSEDESK_DEFAULT_HTTP_PORT")),
                        nh.port() != null ? nh.port() : 8080);
                int tcpPort = parsePortOrDefault(firstNonBlank(System.getProperty("pulsedesk.default.tcp.port"), System.getenv("PULSEDESK_DEFAULT_TCP_PORT")), 8888);
                int udpPort = parsePortOrDefault(firstNonBlank(System.getProperty("pulsedesk.default.udp.port"), System.getenv("PULSEDESK_DEFAULT_UDP_PORT")), 8889);
                int filePort = parsePortOrDefault(firstNonBlank(System.getProperty("pulsedesk.default.file.port"), System.getenv("PULSEDESK_DEFAULT_FILE_PORT")), 8890);
                int rmiPort = parsePortOrDefault(firstNonBlank(System.getProperty("pulsedesk.default.rmi.port"), System.getenv("PULSEDESK_DEFAULT_RMI_PORT")), 1099);
                return new ServerEndpoint(nh.host(), httpPort, tcpPort, udpPort, filePort, rmiPort, "PulseDesk LAN Server", EndpointSource.BUNDLED_DEFAULT);
            }
        }

        try (var stream = ServerEndpointConfig.class.getResourceAsStream("/pulsedesk-client-default.properties")) {
            if (stream != null) {
                Properties props = new Properties();
                props.load(new java.io.InputStreamReader(stream, StandardCharsets.UTF_8));
                NormalizedHost nh = normalizeHost(props.getProperty("server.host", ""));
                if (!nh.host().isEmpty()) {
                    int httpPort = parsePortOrDefault(props.getProperty("server.httpPort", ""), nh.port() != null ? nh.port() : 8080);
                    int tcpPort = parsePortOrDefault(props.getProperty("server.tcpPort", ""), 8888);
                    int udpPort = parsePortOrDefault(props.getProperty("server.udpPort", ""), 8889);
                    int filePort = parsePortOrDefault(props.getProperty("server.filePort", ""), 8890);
                    int rmiPort = parsePortOrDefault(props.getProperty("server.rmiPort", ""), 1099);
                    String name = props.getProperty("server.name", "PulseDesk LAN Server").trim();
                    return new ServerEndpoint(nh.host(), httpPort, tcpPort, udpPort, filePort, rmiPort,
                            name.isEmpty() ? "PulseDesk LAN Server" : name, EndpointSource.BUNDLED_DEFAULT);
                }
            }
        } catch (Exception ignored) {
        }
        return null;
    }

    private static File[] candidateClientPropsFiles() {
        File homeDir = new File(System.getProperty("user.home", "."), ".pulsedesk");
        return new File[]{
                new File(CLIENT_PROPS_FILE),
                new File(homeDir, CLIENT_PROPS_FILE)
        };
    }

    public static ServerEndpoint applyEndpoint(
            String host,
            int httpPort,
            int tcpPort,
            int udpPort,
            int filePort,
            String serverName,
            EndpointSource source,
            boolean persist
    ) {
        return applyEndpoint(host, httpPort, tcpPort, udpPort, filePort, 1099, serverName, source, persist);
    }

    public static ServerEndpoint applyEndpoint(
            String host,
            int httpPort,
            int tcpPort,
            int udpPort,
            int filePort,
            int rmiPort,
            String serverName,
            EndpointSource source,
            boolean persist
    ) {
        NormalizedHost nh = normalizeHost(host);
        String finalHost = nh.host().isEmpty() ? "127.0.0.1" : nh.host();
        int finalHttp = validPortOrDefault(nh.port() != null ? nh.port() : httpPort, 8080);
        int finalTcp = validPortOrDefault(tcpPort, 8888);
        int finalUdp = validPortOrDefault(udpPort, 8889);
        int finalFile = validPortOrDefault(filePort, 8890);
        int finalRmi = validPortOrDefault(rmiPort, 1099);
        String finalName = (serverName == null || serverName.isBlank()) ? "PulseDesk" : serverName.trim();

        ServerEndpoint updated = new ServerEndpoint(finalHost, finalHttp, finalTcp, finalUdp, finalFile, finalRmi, finalName, source);
        current = updated;
        if (persist) {
            localConfig.saveEndpoint(finalHost, finalHttp, finalTcp, finalUdp, finalFile, finalRmi);
        }
        return updated;
    }

    public static ServerEndpoint parseDiscoveryResponse(String payload, String senderHost) {
        if (payload == null || senderHost == null) return null;
        String trimmed = payload.trim();
        if (!trimmed.startsWith(DISCOVER_RESPONSE_PREFIX)) return null;
        String cleanHost = senderHost.trim();
        if (cleanHost.isEmpty()) return null;

        String[] parts = trimmed.substring(DISCOVER_RESPONSE_PREFIX.length()).split("\\|");
        if (parts.length < 4) return null;
        Integer httpPort = parseValidPort(parts[0]);
        Integer tcpPort = parseValidPort(parts[1]);
        Integer udpPort = parseValidPort(parts[2]);
        Integer filePort = parseValidPort(parts[3]);
        if (httpPort == null || tcpPort == null || udpPort == null || filePort == null) return null;

        String name = (parts.length >= 5 && !parts[4].trim().isEmpty()) ? parts[4].trim() : "PulseDesk-Server";
        return new ServerEndpoint(cleanHost, httpPort, tcpPort, udpPort, filePort, 1099, name, EndpointSource.LAN_DISCOVERY);
    }

    public static ServerEndpoint discoverLanServer(int discoveryPort, long timeoutMs) {
        return discoverLanServer(discoveryPort, timeoutMs, true);
    }

    public static ServerEndpoint discoverLanServer(int discoveryPort, long timeoutMs, boolean includeBroadcast) {
        DatagramSocket socket = null;
        try {
            socket = new DatagramSocket();
            socket.setBroadcast(true);
            socket.setSoTimeout(300);

            byte[] reqBytes = DISCOVER_REQUEST.getBytes(StandardCharsets.UTF_8);
            Set<String> targets = new LinkedHashSet<>();
            targets.add("127.0.0.1");
            if (includeBroadcast) {
                ServerEndpoint bundled = resolveBundledDefaultEndpoint();
                if (bundled != null && !bundled.host().isBlank()) {
                    targets.add(bundled.host());
                }
                targets.add("255.255.255.255");
                try {
                    Enumeration<NetworkInterface> ifaces = NetworkInterface.getNetworkInterfaces();
                    while (ifaces != null && ifaces.hasMoreElements()) {
                        NetworkInterface ni = ifaces.nextElement();
                        if (!ni.isUp() || ni.isLoopback()) continue;
                        for (InterfaceAddress ia : ni.getInterfaceAddresses()) {
                            InetAddress bcast = ia.getBroadcast();
                            if (bcast instanceof Inet4Address) {
                                targets.add(bcast.getHostAddress());
                            }
                        }
                    }
                } catch (Exception ignored) {
                }
            }

            long totalTimeout = Math.max(200L, timeoutMs);
            long start = System.currentTimeMillis();
            long deadline = start + totalTimeout;
            boolean resent = false;
            byte[] recvBuf = new byte[512];

            sendDiscoveryProbe(socket, reqBytes, targets, discoveryPort);
            while (System.currentTimeMillis() < deadline) {
                if (!resent && includeBroadcast && System.currentTimeMillis() - start >= Math.min(350L, totalTimeout / 2)) {
                    resent = true;
                    sendDiscoveryProbe(socket, reqBytes, targets, discoveryPort);
                }
                try {
                    DatagramPacket packet = new DatagramPacket(recvBuf, recvBuf.length);
                    socket.receive(packet);
                    String payload = new String(packet.getData(), packet.getOffset(), packet.getLength(), StandardCharsets.UTF_8);
                    ServerEndpoint parsed = parseDiscoveryResponse(payload, packet.getAddress().getHostAddress());
                    if (parsed != null) {
                        return parsed;
                    }
                } catch (SocketTimeoutException ignored) {
                }
            }
            return null;
        } catch (Exception ignored) {
            return null;
        } finally {
            if (socket != null) socket.close();
        }
    }

    private static void sendDiscoveryProbe(DatagramSocket socket, byte[] reqBytes, Set<String> targets, int discoveryPort) {
        for (String target : targets) {
            try {
                InetAddress addr = InetAddress.getByName(target);
                socket.send(new DatagramPacket(reqBytes, reqBytes.length, new InetSocketAddress(addr, discoveryPort)));
            } catch (Exception ignored) {
            }
        }
    }

    private static String firstNonBlank(String a, String b) {
        if (a != null && !a.isBlank()) return a.trim();
        if (b != null && !b.isBlank()) return b.trim();
        return "";
    }

    private static Integer parseValidPort(String raw) {
        if (raw == null || raw.isBlank()) return null;
        try {
            int p = Integer.parseInt(raw.trim());
            return (p >= 1 && p <= 65535) ? p : null;
        } catch (NumberFormatException ignored) {
            return null;
        }
    }

    private static int parsePortOrDefault(String raw, int fallback) {
        Integer p = parseValidPort(raw);
        return p != null ? p : fallback;
    }

    private static int validPortOrDefault(int port, int fallback) {
        return (port >= 1 && port <= 65535) ? port : fallback;
    }
}
