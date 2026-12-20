package com.pulsedesk.client;

import com.pulsedesk.client.model.ChatMessageItem;
import com.pulsedesk.client.service.FileTransferClient;
import com.pulsedesk.server.net.file.PulseFileTransferServer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class FileTransferClientTest {

    @TempDir
    Path tempDir;

    @Test
    void uploadsAndDownloadsWithExactSha256AndEnforcesSizeLimit() throws Exception {
        Path storageDir = tempDir.resolve("server-storage");
        Path downloadDir = tempDir.resolve("client-downloads");
        Files.createDirectories(storageDir);
        Files.createDirectories(downloadDir);

        PulseFileTransferServer server = new PulseFileTransferServer(0, 1024L * 1024L, storageDir, null);
        server.startServer();

        try {
            int boundPort = waitForBoundPort(server);
            assertTrue(boundPort > 0);

            File sample = tempDir.resolve("hoa_don_test.txt").toFile();
            String content = "Hoa don VAT PulseDesk - kiem tra toan ven SHA-256\n".repeat(120);
            Files.writeString(sample.toPath(), content, StandardCharsets.UTF_8);
            String expectedSha = FileTransferClient.computeSha256Hex(sample);

            AtomicInteger lastUploadPct = new AtomicInteger(0);
            ChatMessageItem.AttachmentItem uploaded = FileTransferClient.uploadFile(
                    sample, "support_test", "staff1", "Nhan vien", "cust1", false,
                    "127.0.0.1", boundPort, 1024L * 1024L,
                    p -> lastUploadPct.set(p.percent())
            );
            assertTrue(uploaded.verified());
            assertEquals(100, lastUploadPct.get());
            assertNotNull(uploaded.fileId());
            assertFalse(uploaded.fileId().isBlank());

            File downloaded = FileTransferClient.downloadFile(
                    uploaded.fileId(), downloadDir.toFile(),
                    "127.0.0.1", boundPort, 1024L * 1024L, null
            );
            assertTrue(downloaded.isFile());
            assertEquals(expectedSha, FileTransferClient.computeSha256Hex(downloaded));

            // Limit enforcement check (oversized file rejected before connecting)
            File oversized = tempDir.resolve("too_big.bin").toFile();
            Files.write(oversized.toPath(), new byte[2048]);
            assertThrows(IOException.class, () -> FileTransferClient.uploadFile(
                    oversized, "support_test", "staff1", "Nhan vien", "cust1", false,
                    "127.0.0.1", boundPort, 1024L, null
            ));
        } finally {
            server.stopServer();
        }
    }

    private static int waitForBoundPort(PulseFileTransferServer server) throws Exception {
        long deadline = System.currentTimeMillis() + 5000L;
        while (System.currentTimeMillis() < deadline) {
            int p = server.getPort();
            if (p > 0) return p;
            Thread.sleep(50L);
        }
        return -1;
    }
}
