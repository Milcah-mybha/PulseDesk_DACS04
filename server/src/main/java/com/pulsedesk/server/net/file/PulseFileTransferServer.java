package com.pulsedesk.server.net.file;

import com.pulsedesk.server.net.model.FileAttachmentRecord;
import com.pulsedesk.server.repository.AttachmentRepository;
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
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/**
 * Máy chủ TCP chuyên trách Truyền & Tải Tệp Đa Luồng (cổng 8890).
 * Lưu tệp vật lý trong storageDir trên Server và metadata SHA-256 trong SQLite (bảng attachments).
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

    private final AttachmentRepository attachmentRepository;
    private final ConcurrentHashMap<String, FileAttachmentRecord> memoryFallback = new ConcurrentHashMap<>();

    private Path storageDir;
    private ServerSocket serverSocket;
    private volatile boolean isRunning = false;
    private Thread acceptorThread;

    private final ExecutorService fileTransferPool = Executors.newFixedThreadPool(64, r -> {
        Thread t = new Thread(r, "pulsedesk-file-worker");
        t.setDaemon(true);
        return t;
    });

    @Autowired
    public PulseFileTransferServer(AttachmentRepository attachmentRepository) {
        this.attachmentRepository = attachmentRepository;
    }

    public PulseFileTransferServer(int port,
                                   long maxFileSizeBytes,
                                   Path storageDir,
                                   AttachmentRepository attachmentRepository) {
        this.port = port;
        this.maxFileSizeBytes = maxFileSizeBytes;
        this.storageDir = storageDir;
        this.storageDirPath = storageDir.toString();
        this.attachmentRepository = attachmentRepository;
    }

    void saveAttachment(FileAttachmentRecord record) {
        if (record == null) return;
        memoryFallback.put(record.getFileId(), record);
        if (attachmentRepository != null) {
            attachmentRepository.save(record);
        }
    }

    public Optional<FileAttachmentRecord> findAttachment(String fileId) {
        if (fileId == null || fileId.isBlank()) return Optional.empty();
        if (attachmentRepository != null) {
            Optional<FileAttachmentRecord> fromDb = attachmentRepository.findById(fileId);
            if (fromDb.isPresent()) return fromDb;
        }
        return Optional.ofNullable(memoryFallback.get(fileId));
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
                    clientSocket.setSoTimeout(30_000);
                    clientSocket.setKeepAlive(true);

                    FileTransferHandler handler = new FileTransferHandler(
                            clientSocket,
                            storageDir,
                            maxFileSizeBytes,
                            this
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
            saveAttachment(record);
        } catch (IOException e) {
            log.warn("Không thể tạo tệp mẫu {}: {}", fileName, e.getMessage());
        }
    }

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
        saveAttachment(record);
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
