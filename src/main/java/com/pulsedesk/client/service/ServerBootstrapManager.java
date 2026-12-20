package com.pulsedesk.client.service;

import com.pulsedesk.client.model.EndpointSource;
import com.pulsedesk.client.model.HealthStatusDto;
import com.pulsedesk.client.model.ServerEndpoint;
import org.json.JSONObject;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

/**
 * Điều phối kết nối tới PulseDesk Server (ưu tiên IP cấu hình -> dò tìm LAN UDP 8891 -> embedded server đơn máy).
 */
public class ServerBootstrapManager {

    private static final ServerBootstrapManager INSTANCE = new ServerBootstrapManager();

    public static ServerBootstrapManager getInstance() {
        return INSTANCE;
    }

    private final HttpClient httpClient = HttpClient.newBuilder()
            .connectTimeout(Duration.ofMillis(1200))
            .build();
    private final ExecutorService executor = Executors.newCachedThreadPool(r -> {
        Thread t = new Thread(r, "pulsedesk-client-bootstrap");
        t.setDaemon(true);
        return t;
    });
    private final AtomicBoolean startedOnce = new AtomicBoolean(false);
    private volatile boolean shuttingDown = false;
    private volatile HealthStatusDto currentStatus = HealthStatusDto.starting("Đang tìm máy chủ PulseDesk...");
    private final List<Consumer<HealthStatusDto>> listeners = new CopyOnWriteArrayList<>();

    private ServerBootstrapManager() {}

    public void addListener(Consumer<HealthStatusDto> listener) {
        listeners.add(listener);
        listener.accept(currentStatus);
    }

    public void removeListener(Consumer<HealthStatusDto> listener) {
        listeners.remove(listener);
    }

    public HealthStatusDto getCurrentStatus() {
        return currentStatus;
    }

    private void publish(HealthStatusDto status) {
        this.currentStatus = status;
        for (Consumer<HealthStatusDto> l : listeners) {
            try {
                l.accept(status);
            } catch (Exception ignored) {
            }
        }
    }

    public void startIfNeeded() {
        if (!startedOnce.compareAndSet(false, true)) return;
        shuttingDown = false;
        ServerEndpointConfig.initialize();
        ServerEndpoint ep = ServerEndpointConfig.getCurrent();

        publish(HealthStatusDto.starting(
                ServerEndpointConfig.isLocalHost()
                        ? "Đang dò tìm máy chủ trong mạng LAN..."
                        : "Đang kết nối tới máy chủ " + ep.host() + ":" + ep.httpPort() + "..."
        ));

        executor.submit(this::bootstrapFlow);
    }

    private void bootstrapFlow() {
        try {
            ServerEndpoint initial = ServerEndpointConfig.getCurrent();

            // 1. Có sẵn IP máy chủ (từ cấu hình đóng gói mặc định / cấu hình đã lưu / env / file)
            if (!ServerEndpointConfig.isLocalHost() || initial.source() != EndpointSource.LOCAL_EMBEDDED) {
                if (tryProbe(2)) return;
                if (initial.source() == EndpointSource.SAVED_SETTING || initial.source() == EndpointSource.BUNDLED_DEFAULT) {
                    ServerEndpoint discovered = ServerEndpointConfig.discoverLanServer(ServerEndpointConfig.DEFAULT_DISCOVERY_PORT, 1500L);
                    if (discovered != null) {
                        boolean persistDiscovered = initial.source() == EndpointSource.SAVED_SETTING;
                        ServerEndpointConfig.applyEndpoint(discovered.host(), discovered.httpPort(), discovered.tcpPort(),
                                discovered.udpPort(), discovered.filePort(), discovered.rmiPort(), discovered.serverName(), EndpointSource.LAN_DISCOVERY, persistDiscovered);
                        if (tryProbe(2)) return;
                    }
                }
                if (!shuttingDown) {
                    ServerEndpoint ep = ServerEndpointConfig.getCurrent();
                    publish(new HealthStatusDto(false, false, "", false, "", ep.httpPort(), ep.tcpPort(), ep.udpPort(), ep.filePort(),
                            false, ep.rmiPort(), false,
                            "Không kết nối được " + ep.host() + ":" + ep.httpPort(),
                            "Kiểm tra máy chủ đang bật cùng mạng LAN, tường lửa cổng 8080/8888/8889/8890 hoặc bấm Tự tìm LAN."));
                }
                return;
            }

            // 2. Dò tìm máy chủ trong LAN (UDP 8891)
            ServerEndpoint discovered = ServerEndpointConfig.discoverLanServer(ServerEndpointConfig.DEFAULT_DISCOVERY_PORT, 1200L);
            if (discovered != null) {
                ServerEndpointConfig.applyEndpoint(discovered.host(), discovered.httpPort(), discovered.tcpPort(),
                        discovered.udpPort(), discovered.filePort(), discovered.serverName(), EndpointSource.LAN_DISCOVERY, false);
                if (tryProbe(2)) return;
                if (!shuttingDown) {
                    publish(new HealthStatusDto(false, false, "", false, "", discovered.httpPort(), discovered.tcpPort(), discovered.udpPort(), discovered.filePort(),
                            "Đã thấy " + discovered.host() + " nhưng không kết nối được HTTP",
                            "Kiểm tra tường lửa máy chủ đã mở cổng " + discovered.httpPort() + "/tcp chưa."));
                }
                return;
            }

            // 3. Thử kết nối localhost phòng trường hợp Server đang chạy cùng máy (./run-server.sh)
            ServerEndpointConfig.applyEndpoint("127.0.0.1", 8080, 8888, 8889, 8890, "PulseDesk Local", EndpointSource.LOCAL_EMBEDDED, false);
            if (tryProbe(1)) return;

            // 4. Chưa tìm thấy Server nào
            if (!shuttingDown) {
                publish(new HealthStatusDto(false, false, "", false, "", 8080, 8888, 8889, 8890,
                        "Chưa tìm thấy PulseDesk Server",
                        "Hãy bật máy chủ (./run-server.sh) trong mạng LAN hoặc bấm Đổi máy chủ để nhập IP."));
            }
        } catch (Exception ex) {
            if (!shuttingDown) {
                publish(new HealthStatusDto(false, false, "", false, "", 8080, 8888, 8889, 8890,
                        "Lỗi kết nối máy chủ", ex.getMessage()));
            }
        }
    }

    public void connectToRemote(String rawHost, int httpPort, int tcpPort, int udpPort, int filePort, boolean persist, Consumer<HealthStatusDto> callback) {
        connectToRemote(rawHost, httpPort, tcpPort, udpPort, filePort,
                ServerEndpointConfig.getCurrent().rmiPort(), persist, callback);
    }

    public void connectToRemote(String rawHost, int httpPort, int tcpPort, int udpPort, int filePort, int rmiPort, boolean persist, Consumer<HealthStatusDto> callback) {
        ServerEndpointConfig.NormalizedHost nh = ServerEndpointConfig.normalizeHost(rawHost);
        if (nh.host().isEmpty()) return;
        shuttingDown = false;
        startedOnce.set(true);
        ServerEndpoint updated = ServerEndpointConfig.applyEndpoint(
                nh.host(),
                nh.port() != null ? nh.port() : httpPort,
                tcpPort,
                udpPort,
                filePort,
                rmiPort,
                "PulseDesk-Server",
                EndpointSource.MANUAL_UI,
                persist
        );
        publish(HealthStatusDto.starting("Đang kết nối tới " + updated.host() + ":" + updated.httpPort() + "..."));
        executor.submit(() -> {
            HealthStatusDto probed = probeWithRetries(2);
            HealthStatusDto result = (probed != null && probed.serverUp())
                    ? probed
                    : new HealthStatusDto(false, false, "", false, "", updated.httpPort(), updated.tcpPort(), updated.udpPort(), updated.filePort(),
                    false, updated.rmiPort(), false,
                    "Không kết nối được " + updated.host() + ":" + updated.httpPort(),
                    "Kiểm tra IP máy chủ và các cổng 8080/8888/8889/8890.");
            publish(result);
            if (callback != null) callback.accept(result);
        });
    }

    public void rediscoverLanAndConnect(Consumer<HealthStatusDto> callback) {
        shuttingDown = false;
        startedOnce.set(true);
        publish(HealthStatusDto.starting("Đang quét mạng LAN tìm máy chủ..."));
        executor.submit(() -> {
            ServerEndpoint discovered = ServerEndpointConfig.discoverLanServer(ServerEndpointConfig.DEFAULT_DISCOVERY_PORT, 1500L);
            if (discovered == null) {
                HealthStatusDto miss = new HealthStatusDto(false, false, "", false, "", 8080, 8888, 8889, 8890,
                        "Chưa tìm thấy máy chủ trong mạng LAN",
                        "Hãy đảm bảo máy chủ đang chạy ./run-server.sh cùng mạng LAN hoặc nhập IP thủ công.");
                publish(miss);
                if (callback != null) callback.accept(miss);
                return;
            }
            ServerEndpointConfig.applyEndpoint(discovered.host(), discovered.httpPort(), discovered.tcpPort(),
                    discovered.udpPort(), discovered.filePort(), discovered.serverName(), EndpointSource.LAN_DISCOVERY, true);
            HealthStatusDto probed = probeWithRetries(2);
            HealthStatusDto result = (probed != null && probed.serverUp())
                    ? probed
                    : new HealthStatusDto(false, false, "", false, "", discovered.httpPort(), discovered.tcpPort(), discovered.udpPort(), discovered.filePort(),
                    "Đã thấy " + discovered.host() + " nhưng không kết nối được HTTP",
                    "Kiểm tra tường lửa cổng " + discovered.httpPort() + "/tcp.");
            publish(result);
            if (callback != null) callback.accept(result);
        });
    }

    public void checkHealthNow(Consumer<HealthStatusDto> callback) {
        executor.submit(() -> {
            HealthStatusDto res = probeServerHealthOnce();
            if (res == null) {
                ServerEndpoint ep = ServerEndpointConfig.getCurrent();
                res = new HealthStatusDto(false, false, "", false, "", ep.httpPort(), ep.tcpPort(), ep.udpPort(), ep.filePort(),
                        "Mất kết nối tới " + ep.host() + ":" + ep.httpPort(),
                        "Không phản hồi kiểm tra sức khỏe.");
            }
            publish(res);
            if (callback != null) callback.accept(res);
        });
    }

    private boolean tryProbe(int attempts) {
        HealthStatusDto probed = probeWithRetries(attempts);
        if (probed != null && probed.serverUp()) {
            publish(probed);
            return true;
        }
        return false;
    }

    private HealthStatusDto probeWithRetries(int attempts) {
        for (int i = 0; i < attempts; i++) {
            if (shuttingDown) return null;
            HealthStatusDto res = probeServerHealthOnce();
            if (res != null && res.serverUp()) return res;
            if (i + 1 < attempts) {
                try {
                    Thread.sleep(300L);
                } catch (InterruptedException ignored) {
                    return null;
                }
            }
        }
        return null;
    }

    private HealthStatusDto probeServerHealthOnce() {
        ServerEndpoint ep = ServerEndpointConfig.getCurrent();
        try {
            HttpRequest req = HttpRequest.newBuilder()
                    .uri(URI.create(ep.apiRoot() + "/health/server"))
                    .timeout(Duration.ofMillis(1800))
                    .GET()
                    .build();
            HttpResponse<String> resp = httpClient.send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (resp.statusCode() != 200) return null;
            JSONObject json = new JSONObject(resp.body());
            int httpPort = json.optInt("httpPort", ep.httpPort());
            int tcpPort = json.optInt("tcpPort", ep.tcpPort());
            int udpPort = json.optInt("udpPort", ep.udpPort());
            int filePort = json.optInt("filePort", ep.filePort());
            boolean rmiEnabled = json.optBoolean("rmiEnabled", false);
            int rmiPort = json.optInt("rmiPort", ep.rmiPort() > 0 ? ep.rmiPort() : 1099);
            boolean rmiSslEnabled = json.optBoolean("rmiSslEnabled", false);
            if (httpPort != ep.httpPort() || tcpPort != ep.tcpPort() || udpPort != ep.udpPort()
                    || filePort != ep.filePort() || (rmiPort > 0 && rmiPort != ep.rmiPort())) {
                ep = ServerEndpointConfig.applyEndpoint(ep.host(), httpPort, tcpPort, udpPort, filePort, rmiPort, ep.serverName(), ep.source(), false);
            }
            boolean sqliteOk = json.optBoolean("sqliteConnected", json.optBoolean("mongoConnected", false));
            String sqliteDb = json.optString("sqliteDatabase", "pulsedesk_server.db");
            boolean mlOnline = json.optBoolean("mlServiceOnline", false);
            String mlUrl = json.optString("mlServiceUrl", "");
            String summary = "Đã kết nối " + ep.host() + ":" + ep.httpPort() + (sqliteOk ? " • Sẵn sàng" : " • DB đang chờ");
            String detail = "CSDL: " + (sqliteOk ? "SQLite (" + sqliteDb + ")" : "Chưa sẵn sàng")
                    + " • Phân loại ML: " + (mlOnline ? "Đang chạy" : "Chế độ dự phòng Java")
                    + " • RMI-SSL: " + (rmiEnabled ? (rmiSslEnabled ? "TLS (" + rmiPort + ")" : "Bật (" + rmiPort + ")") : "Tắt");
            return new HealthStatusDto(true, sqliteOk, sqliteDb, mlOnline, mlUrl, httpPort, tcpPort, udpPort, filePort,
                    rmiEnabled, rmiPort, rmiSslEnabled, summary, detail);
        } catch (Exception ignored) {
            return null;
        }
    }

    public void shutdownIfOwned() {
        shuttingDown = true;
        executor.shutdownNow();
    }
}
