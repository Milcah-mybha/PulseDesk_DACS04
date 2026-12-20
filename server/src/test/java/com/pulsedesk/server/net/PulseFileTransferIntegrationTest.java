package com.pulsedesk.server.net;

import com.pulsedesk.server.config.SqliteDatabaseManager;
import com.pulsedesk.server.net.file.FileTransferProtocol;
import com.pulsedesk.server.net.file.PulseFileTransferServer;
import com.pulsedesk.server.net.model.FileAttachmentRecord;
import com.pulsedesk.server.repository.AttachmentRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.*;
import java.net.Socket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.Optional;
import java.util.Random;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Kiểm thử tích hợp cho Kênh Truyền & Tải Tệp Độc Lập (PulseFileTransferServer):
 * 1. Upload & Download đa chunk kèm đối soát SHA-256.
 * 2. Từ chối tệp vượt giới hạn dung lượng (STATUS_ERR_SIZE_LIMIT = 413).
 * 3. Từ chối tệp sai lệch mã băm SHA-256 (STATUS_ERR_CHECKSUM = 422) và xóa tệp .part.
 * 4. Xử lý ngắt kết nối đột ngột giữa chừng (Mid-stream Disconnect) và dọn sạch tệp .part dở dang.
 */
class PulseFileTransferIntegrationTest {

    @TempDir
    Path tempStorageDir;

    private AttachmentRepository repository;
    private PulseFileTransferServer fileServer;
    private int serverPort;

    // Giới hạn 200 KB cho mục đích kiểm thử
    private static final long TEST_MAX_FILE_SIZE = 200 * 1024L;

    @BeforeEach
    void setUp() throws InterruptedException {
        SqliteDatabaseManager db = new SqliteDatabaseManager(tempStorageDir.resolve("ft_test.db").toString());
        repository = new AttachmentRepository(db);
        fileServer = new PulseFileTransferServer(0, TEST_MAX_FILE_SIZE, tempStorageDir, repository);
        fileServer.startServer();

        // Đợi ServerSocket bind cổng tự động
        int retries = 50;
        while (fileServer.getPort() == 0 && retries-- > 0) {
            Thread.sleep(20);
        }
        serverPort = fileServer.getPort();
        assertTrue(serverPort > 0, "File Transfer Server phải khởi động thành công trên cổng hợp lệ");
    }

    @AfterEach
    void tearDown() {
        if (fileServer != null) {
            fileServer.stopServer();
        }
    }

    @Test
    void testUploadAndDownloadMultiChunkWithSha256Verification() throws Exception {
        // Tạo dữ liệu tệp 64 KB (nhiều chunk 8KB)
        byte[] fileBytes = new byte[64 * 1024];
        new Random(42).nextBytes(fileBytes);
        String expectedSha256 = FileTransferProtocol.bytesToHex(
                MessageDigest.getInstance("SHA-256").digest(fileBytes)
        );

        String uploadedFileId;
        // 1. Upload qua kết nối TCP riêng
        try (Socket socket = new Socket("127.0.0.1", serverPort);
             DataInputStream in = new DataInputStream(new BufferedInputStream(socket.getInputStream()));
             DataOutputStream out = new DataOutputStream(new BufferedOutputStream(socket.getOutputStream()))) {

            out.writeShort(FileTransferProtocol.MAGIC_FILE_HEADER);
            out.writeByte(FileTransferProtocol.CMD_UPLOAD);
            out.writeUTF("conv_group_general");
            out.writeUTF("user_staff_01");
            out.writeUTF("Nguyễn Văn Vũ");
            out.writeUTF("");
            out.writeBoolean(true);
            out.writeUTF("bao_cao_doi_soat.pdf");
            out.writeUTF("application/pdf");
            out.writeLong(fileBytes.length);
            out.writeUTF(expectedSha256);
            out.flush();

            assertEquals(FileTransferProtocol.STATUS_READY, in.readInt());
            in.readUTF(); // READY_FOR_CHUNKS

            // Ghi theo từng chunk 8KB
            int offset = 0;
            while (offset < fileBytes.length) {
                int chunk = Math.min(8192, fileBytes.length - offset);
                out.write(fileBytes, offset, chunk);
                offset += chunk;
            }
            out.flush();

            assertEquals(FileTransferProtocol.STATUS_OK, in.readInt());
            in.readUTF(); // message
            uploadedFileId = in.readUTF();
            String msgId = in.readUTF();
            String serverSha256 = in.readUTF();
            long serverReceived = in.readLong();

            assertNotNull(uploadedFileId);
            assertNotNull(msgId);
            assertEquals(expectedSha256, serverSha256);
            assertEquals(fileBytes.length, serverReceived);
        }

        // Kiểm tra metadata đã được lưu vào SQLite Repository
        Optional<FileAttachmentRecord> savedRecord = repository.findById(uploadedFileId);
        assertTrue(savedRecord.isPresent());
        assertEquals(expectedSha256, savedRecord.get().getSha256Hash());

        // 2. Download tệp vừa upload qua kết nối TCP riêng thứ hai và kiểm tra lại SHA-256
        try (Socket socket = new Socket("127.0.0.1", serverPort);
             DataInputStream in = new DataInputStream(new BufferedInputStream(socket.getInputStream()));
             DataOutputStream out = new DataOutputStream(new BufferedOutputStream(socket.getOutputStream()))) {

            out.writeShort(FileTransferProtocol.MAGIC_FILE_HEADER);
            out.writeByte(FileTransferProtocol.CMD_DOWNLOAD);
            out.writeUTF(uploadedFileId);
            out.flush();

            assertEquals(FileTransferProtocol.STATUS_OK, in.readInt());
            in.readUTF(); // READY_TO_DOWNLOAD
            assertEquals(uploadedFileId, in.readUTF());
            assertEquals("bao_cao_doi_soat.pdf", in.readUTF());
            assertEquals("application/pdf", in.readUTF());
            long downloadSize = in.readLong();
            String headerSha256 = in.readUTF();

            assertEquals(fileBytes.length, downloadSize);
            assertEquals(expectedSha256, headerSha256);

            byte[] downloadedBytes = new byte[(int) downloadSize];
            in.readFully(downloadedBytes);

            String downloadedSha256 = FileTransferProtocol.bytesToHex(
                    MessageDigest.getInstance("SHA-256").digest(downloadedBytes)
            );
            assertEquals(expectedSha256, downloadedSha256);
            assertArrayEquals(fileBytes, downloadedBytes);
        }
    }

    @Test
    void testRejectFileExceedingMaxSizeLimit() throws Exception {
        long oversized = TEST_MAX_FILE_SIZE + 1024L;
        String dummySha = "a".repeat(64);

        try (Socket socket = new Socket("127.0.0.1", serverPort);
             DataInputStream in = new DataInputStream(socket.getInputStream());
             DataOutputStream out = new DataOutputStream(socket.getOutputStream())) {

            out.writeShort(FileTransferProtocol.MAGIC_FILE_HEADER);
            out.writeByte(FileTransferProtocol.CMD_UPLOAD);
            out.writeUTF("conv_2");
            out.writeUTF("user_staff_01");
            out.writeUTF("Nguyễn Văn Vũ");
            out.writeUTF("user_admin_01");
            out.writeBoolean(false);
            out.writeUTF("oversized_video.mp4");
            out.writeUTF("video/mp4");
            out.writeLong(oversized);
            out.writeUTF(dummySha);
            out.flush();

            int status = in.readInt();
            String errMsg = in.readUTF();
            assertEquals(FileTransferProtocol.STATUS_ERR_SIZE_LIMIT, status);
            assertTrue(errMsg.contains("vượt quá giới hạn"));
        }
    }

    @Test
    void testMidStreamDisconnectCleansUpPartialFile() throws Exception {
        long declaredSize = 64 * 1024L;
        String dummySha = "b".repeat(64);

        try (Socket socket = new Socket("127.0.0.1", serverPort);
             DataInputStream in = new DataInputStream(socket.getInputStream());
             DataOutputStream out = new DataOutputStream(socket.getOutputStream())) {

            out.writeShort(FileTransferProtocol.MAGIC_FILE_HEADER);
            out.writeByte(FileTransferProtocol.CMD_UPLOAD);
            out.writeUTF("conv_2");
            out.writeUTF("user_staff_01");
            out.writeUTF("Nguyễn Văn Vũ");
            out.writeUTF("user_admin_01");
            out.writeBoolean(false);
            out.writeUTF("interrupted_upload.pdf");
            out.writeUTF("application/pdf");
            out.writeLong(declaredSize);
            out.writeUTF(dummySha);
            out.flush();

            assertEquals(FileTransferProtocol.STATUS_READY, in.readInt());
            in.readUTF();

            // Chỉ gửi 10 KB rồi ngắt kết nối đột ngột (đóng socket giữa chừng)
            out.write(new byte[10 * 1024]);
            out.flush();
        }

        // Chờ ngắn để luồng Worker hoàn tất khối finally dọn tệp .part
        Thread.sleep(120);

        try (Stream<Path> files = Files.list(tempStorageDir)) {
            long partFileCount = files.filter(p -> p.getFileName().toString().endsWith(".part")).count();
            assertEquals(0L, partFileCount, "Tất cả tệp tạm (.part) dở dang phải được xóa sạch sau khi đứt kết nối");
        }
    }

    @Test
    void testRejectTamperedSha256AndCleanUpTempFile() throws Exception {
        byte[] content = "Dữ liệu gốc hợp lệ".getBytes();
        String wrongSha256 = "f".repeat(64);

        try (Socket socket = new Socket("127.0.0.1", serverPort);
             DataInputStream in = new DataInputStream(socket.getInputStream());
             DataOutputStream out = new DataOutputStream(socket.getOutputStream())) {

            out.writeShort(FileTransferProtocol.MAGIC_FILE_HEADER);
            out.writeByte(FileTransferProtocol.CMD_UPLOAD);
            out.writeUTF("conv_2");
            out.writeUTF("user_staff_01");
            out.writeUTF("Nguyễn Văn Vũ");
            out.writeUTF("user_admin_01");
            out.writeBoolean(false);
            out.writeUTF("tampered_doc.pdf");
            out.writeUTF("application/pdf");
            out.writeLong(content.length);
            out.writeUTF(wrongSha256);
            out.flush();

            assertEquals(FileTransferProtocol.STATUS_READY, in.readInt());
            in.readUTF();

            out.write(content);
            out.flush();

            int status = in.readInt();
            String errMsg = in.readUTF();
            assertEquals(FileTransferProtocol.STATUS_ERR_CHECKSUM, status);
            assertTrue(errMsg.contains("SHA-256"));
        }

        try (Stream<Path> files = Files.list(tempStorageDir)) {
            long partFileCount = files.filter(p -> p.getFileName().toString().endsWith(".part")).count();
            assertEquals(0L, partFileCount, "Tệp sai SHA-256 phải bị hủy bỏ hoàn toàn");
        }
    }
}
