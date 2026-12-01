package com.pulsedesk.server.net.server;

import com.pulsedesk.server.net.handler.ClientHandler;
import com.pulsedesk.server.net.handler.ServerDispatcher;
import com.pulsedesk.server.net.service.NetAuthService;
import com.pulsedesk.server.net.service.NetChatGroupService;
import com.pulsedesk.server.service.SupportShiftAndLockService;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/**
 * Máy chủ TCP Socket Server đa luồng (Multi-threaded TCP Server):
 * Xây dựng bám sát Đề cương Đồ án cơ sở 4 và giáo trình Advanced Network Programming (Ciubotaru & Muntean).
 * 
 * Kiến trúc hoạt động:
 * 1. ServerSocket.accept() lắng nghe kết nối từ các Client trên cổng 8888.
 * 2. Sử dụng Thread Pool (ExecutorService) để tiếp nhận và phân bổ luồng làm việc riêng cho từng Client đồng thời.
 * 3. Bắt các ngoại lệ mạng (SocketException, IOException) để dọn dẹp tài nguyên mà không làm sập Server.
 * 4. Hỗ trợ Graceful Shutdown khi dừng dịch vụ.
 */
@Component
public class PulseNetTcpServer {

    private static final Logger log = LoggerFactory.getLogger(PulseNetTcpServer.class);

    @Value("${pulsedesk.tcp-server.protocol-port:8887}")
    private int port;

    private final ServerDispatcher dispatcher;
    private final NetAuthService authService;
    private final NetChatGroupService chatGroupService;
    private final SupportShiftAndLockService shiftAndLockService;

    private ServerSocket serverSocket;
    private volatile boolean isRunning = false;
    private Thread listenerThread;

    // Thread Pool động quản lý đồng thời các kết nối Client (Tối đa 200 workers)
    private final ExecutorService clientWorkerPool = Executors.newFixedThreadPool(200, r -> {
        Thread t = new Thread(r, "pulsedesk-tcp-worker");
        t.setDaemon(true);
        return t;
    });

    public PulseNetTcpServer(ServerDispatcher dispatcher,
                             NetAuthService authService,
                             NetChatGroupService chatGroupService) {
        this(dispatcher, authService, chatGroupService, new SupportShiftAndLockService());
    }

    @Autowired
    public PulseNetTcpServer(ServerDispatcher dispatcher,
                             NetAuthService authService,
                             NetChatGroupService chatGroupService,
                             SupportShiftAndLockService shiftAndLockService) {
        this.dispatcher = dispatcher;
        this.authService = authService;
        this.chatGroupService = chatGroupService;
        this.shiftAndLockService = shiftAndLockService;
    }

    @PostConstruct
    public void startServer() {
        isRunning = true;
        listenerThread = new Thread(this::listenConnections, "pulsedesk-tcp-acceptor");
        listenerThread.setDaemon(true);
        listenerThread.start();
    }

    private void listenConnections() {
        try {
            serverSocket = new ServerSocket(port);
            log.info("=================================================================");
            log.info("🚀 PulseDesk Multi-threaded TCP Socket Server started on PORT: {}", port);
            log.info("   - Framing Protocol: Binary TLV (Type-Length-Value) Stream Guard");
            log.info("   - Concurrency Model: ServerSocket.accept() + ExecutorService Pool");
            log.info("   - Features: Multi-user Chat, Group Rooms, History & Nonce Auth");
            log.info("   - Subject: Đồ án cơ sở 4 - GVHD: PGS.TS. Huỳnh Công Pháp");
            log.info("=================================================================");

            while (isRunning && !serverSocket.isClosed()) {
                try {
                    // Chấp nhận kết nối từ Client mới (Blocking call)
                    Socket clientSocket = serverSocket.accept();
                    
                    // Cấu hình Socket Option tối ưu truyền thông
                    clientSocket.setTcpNoDelay(true); // Tắt thuật toán Nagle để gửi gói tin tức thì
                    clientSocket.setKeepAlive(true);

                    log.info("📥 Chấp nhận kết nối mới từ Client: {}", clientSocket.getRemoteSocketAddress());

                    // Đưa vào Worker Thread Pool xử lý độc lập
                    ClientHandler handler = new ClientHandler(
                            clientSocket, dispatcher, authService, chatGroupService, shiftAndLockService
                    );
                    clientWorkerPool.submit(handler);

                } catch (SocketException se) {
                    if (!isRunning) {
                        log.info("ServerSocket đã đóng an toàn theo yêu cầu tắt server.");
                    } else {
                        log.warn("Ngoại lệ Socket trong vòng lặp accept: {}", se.getMessage());
                    }
                } catch (IOException ioe) {
                    if (isRunning) {
                        log.error("Lỗi I/O khi chấp nhận kết nối client: {}", ioe.getMessage(), ioe);
                    }
                }
            }
        } catch (IOException e) {
            log.error("❌ Không thể khởi động TCP Server trên cổng {}: {}", port, e.getMessage(), e);
        }
    }

    @PreDestroy
    public void stopServer() {
        isRunning = false;
        log.info("Đang dừng PulseDesk Multi-threaded TCP Server...");

        try {
            if (serverSocket != null && !serverSocket.isClosed()) {
                serverSocket.close();
            }
        } catch (IOException ignored) {}

        clientWorkerPool.shutdown();
        try {
            if (!clientWorkerPool.awaitTermination(3, TimeUnit.SECONDS)) {
                clientWorkerPool.shutdownNow();
            }
        } catch (InterruptedException e) {
            clientWorkerPool.shutdownNow();
            Thread.currentThread().interrupt();
        }

        log.info("✅ PulseDesk TCP Server đã dừng an toàn hoàn toàn.");
    }
}
