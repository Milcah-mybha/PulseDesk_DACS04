package com.pulsedesk.server.net.file;

import com.pulsedesk.server.net.handler.ServerDispatcher;
import com.pulsedesk.server.net.model.FileAttachmentRecord;
import com.pulsedesk.server.net.storage.PulseChatRepository;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/**
 * Máy chủ TCP chuyên trách Truyền & Tải Tệp Đa Luồng (Dedicated File Transfer TCP Server).
 *
 * Hoạt động trên cổng độc lập (mặc định Port 8890), tách rời hoàn toàn khỏi cổng Chat thời gian thực (8888/8887).
 * Sử dụng Thread Pool riêng biệt để phục vụ nhiều tiến trình Upload/Download tệp đồng thời mà không gây
 * đứng giao diện hay trễ gói tin Chat.
 */
@Component
public class PulseFileTransferServer {

    private static final Logger log = LoggerFactory.getLogger(PulseFileTransferServer.class);

    @Value("${pulsedesk.file-server.port:8890}")
    private int port;

    @Value("${pulsedesk.file-server.max-size-bytes:26214400}") // Mặc định 25 MB
    private long maxFileSizeBytes;

    @Value("${pulsedesk.file-server.storage-dir:build/pulsedesk-storage}")
    private String storageDirPath;

    private final PulseChatRepository repository;
    private final ServerDispatcher dispatcher;

    private Path storageDir;
    private ServerSocket serverSocket;
    private volatile boolean isRunning = false;
    private Thread acceptorThread;

    // Thread Pool riêng cho kênh truyền tải tệp nặng
    private final ExecutorService fileTransferPool = Executors.newFixedThreadPool(64, r -> {
        Thread t = new Thread(r, "pulsedesk-file-worker");
        t.setDaemon(true);
        return t;
    });

    @Autowired
    public PulseFileTransferServer(@Qualifier("memoryChatRepository") PulseChatRepository repository,
                                   ServerDispatcher dispatcher) {
        this.repository = repository;
        this.dispatcher = dispatcher;
    }

    public PulseFileTransferServer(int port,
                                   long maxFileSizeBytes,
                                   Path storageDir,
                                   PulseChatRepository repository,
                                   ServerDispatcher dispatcher) {
        this.port = port;
        this.maxFileSizeBytes = maxFileSizeBytes;
        this.storageDir = storageDir;
        this.storageDirPath = storageDir.toString();
        this.repository = repository;
        this.dispatcher = dispatcher;
    }

    @PostConstruct
    public void startServer() {
        try {
            if (storageDir == null) {
                storageDir = Path.of(storageDirPath);
            }
            Files.createDirectories(storageDir);
            seedSampleVerifiedFiles();
        } catch (IOException e) {
            log.error("Không thể khởi tạo thư mục lưu trữ tệp: {}", storageDirPath, e);
            return;
        }

        isRunning = true;
        acceptorThread = new Thread(this::acceptLoop, "pulsedesk-file-acceptor");
        acceptorThread.setDaemon(true);
        acceptorThread.start();
    }

    private void acceptLoop() {
        try {
            serverSocket = new ServerSocket(port);
            if (port == 0) {
                this.port = serverSocket.getLocalPort();
            }
            log.info("=================================================================");
            log.info("📁 PulseDesk Dedicated File Transfer Server started on PORT: {}", this.port);
            log.info("   - Storage Directory: {}", storageDir.toAbsolutePath());
            log.info("   - Max File Size Limit: {} bytes ({} MB)", maxFileSizeBytes, maxFileSizeBytes / (1024 * 1024));
            log.info("   - Integrity Verification: Streaming SHA-256 + Partial Cleanup");
            log.info("=================================================================");

            while (isRunning && !serverSocket.isClosed()) {
                try {
                    Socket clientSocket = serverSocket.accept();
                    clientSocket.setSoTimeout(30_000); // Timeout đọc 30s để phát hiện kết nối treo
                    clientSocket.setKeepAlive(true);

                    FileTransferHandler handler = new FileTransferHandler(
                            clientSocket,
                            storageDir,
                            maxFileSizeBytes,
                            repository,
                            dispatcher
                    );
                    fileTransferPool.submit(handler);
                } catch (SocketException se) {
                    if (isRunning) {
                        log.warn("Lỗi Socket khi nhận kết nối truyền tệp: {}", se.getMessage());
                    }
                }
            }
        } catch (IOException e) {
            if (isRunning) {
                log.error("❌ Không thể khởi chạy PulseFileTransferServer trên cổng {}: {}", port, e.getMessage());
            }
        }
    }

    /**
     * Khởi tạo sẵn 3 tệp mẫu có chữ ký SHA-256 thực tế để người dùng có thể bấm Tải về / Kiểm chứng ngay trên UI.
     */
    private void seedSampleVerifiedFiles() {
        createSampleFileIfAbsent(
                "sample_return_receipt",
                "phieu_bao_hanh_doi_tra.pdf",
                "application/pdf",
                "TECHCARE-PULSEDESK: PHIẾU BẢO HÀNH & ĐỔI MỚI 1-1 #BH2026\nSản phẩm: Bàn phím cơ không dây Pro\nKhách hàng: Lê Thị Bình\nChính sách: Đổi mới 1-1 trong 15 ngày đầu • Xác thực SHA-256."
        );
        createSampleFileIfAbsent(
                "sample_e_invoice_9876",
                "hoa_don_vat_laptop_9876.pdf",
                "application/pdf",
                "TECHCARE-PULSEDESK: HÓA ĐƠN ĐIỆN TỬ GTGT (VAT) #9876\nSản phẩm: Laptop Gaming RTX\nKhách hàng: Trần Văn Anh\nTổng thanh toán: 24.500.000 VNĐ • Xác thực chữ ký số SHA-256."
        );
        createSampleFileIfAbsent(
                "sample_socket_audit_log",
                "bien_ban_kiem_tra_phan_cung.json",
                "application/json",
                "{\"ticket\":\"#BH2026\",\"device\":\"Man hinh LG 27 inch / Ban phim co\",\"department\":\"To Ky thuat Phan cung TECH-HW-502\",\"fileServerPort\":8890,\"integrity\":\"SHA-256\",\"status\":\"DA_KIEM_DINH_LOI_1_DOI_1\"}"
        );
    }

    private void createSampleFileIfAbsent(String fileId, String fileName, String mimeType, String content) {
        try {
            Path filePath = storageDir.resolve(fileId + "_" + fileName);
            if (!Files.exists(filePath)) {
                Files.writeString(filePath, content, StandardCharsets.UTF_8);
            }
            String sha256 = FileTransferProtocol.computeFileSha256(filePath.toFile());
            long size = Files.size(filePath);
            FileAttachmentRecord record = new FileAttachmentRecord(
                    fileId,
                    "conv_2",
                    "msg_" + fileId,
                    "user_admin_01",
                    "Leo Bui",
                    fileName,
                    mimeType,
                    size,
                    sha256,
                    filePath.toAbsolutePath().toString()
            );
            repository.saveAttachment(record);
        } catch (IOException e) {
            log.warn("Không thể tạo tệp mẫu {}: {}", fileName, e.getMessage());
        }
    }

    /**
     * Đăng ký tệp PDF/tài liệu được sinh từ Backend (VD: Hóa đơn bản mềm do Admin xuất)
     * vào kho lưu trữ Port 8890 kèm SHA-256 để Client tải và kiểm chứng toàn vẹn ngay lập tức.
     */
    public FileAttachmentRecord registerGeneratedFile(
            String fileId,
            String conversationId,
            String senderId,
            String senderName,
            String fileName,
            String mimeType,
            byte[] contentBytes
    ) throws IOException {
        Files.createDirectories(storageDir);
        String safeName = (fileName == null || fileName.isBlank())
                ? "hoa_don.pdf"
                : fileName.replaceAll("[^a-zA-Z0-9._-]", "_");
        Path filePath = storageDir.resolve(fileId + "_" + safeName);
        Files.write(filePath, contentBytes);
        String sha256 = FileTransferProtocol.computeFileSha256(filePath.toFile());
        long size = Files.size(filePath);
        FileAttachmentRecord record = new FileAttachmentRecord(
                fileId,
                conversationId != null ? conversationId : "",
                "msg_" + fileId,
                senderId != null ? senderId : "admin",
                senderName != null ? senderName : "Quản trị viên",
                safeName,
                mimeType != null ? mimeType : "application/pdf",
                size,
                sha256,
                filePath.toAbsolutePath().toString()
        );
        repository.saveAttachment(record);
        log.info("🧾 Đã đăng ký tệp hóa đơn PDF xác thực SHA-256: {} ({} bytes)", safeName, size);
        return record;
    }

    public int getPort() {
        return port;
    }

    public long getMaxFileSizeBytes() {
        return maxFileSizeBytes;
    }

    public Path getStorageDir() {
        return storageDir;
    }

    @PreDestroy
    public void stopServer() {
        isRunning = false;
        try {
            if (serverSocket != null && !serverSocket.isClosed()) {
                serverSocket.close();
            }
        } catch (IOException e) {
            log.warn("Lỗi khi đóng ServerSocket kênh truyền tệp: {}", e.getMessage());
        }

        fileTransferPool.shutdown();
        try {
            if (!fileTransferPool.awaitTermination(3, TimeUnit.SECONDS)) {
                fileTransferPool.shutdownNow();
            }
        } catch (InterruptedException e) {
            fileTransferPool.shutdownNow();
            Thread.currentThread().interrupt();
        }
    }
}
