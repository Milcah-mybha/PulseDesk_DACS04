package com.pulsedesk.network

import com.pulsedesk.model.FileAttachment
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import java.io.*
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.UUID
import kotlin.coroutines.coroutineContext

/**
 * Hướng truyền tệp: Tải lên (UPLOAD) hoặc Tải xuống (DOWNLOAD).
 */
enum class TransferDirection {
    UPLOAD,
    DOWNLOAD
}

/**
 * Các pha trạng thái trong vòng đời truyền/tải tệp.
 */
enum class TransferPhase {
    IDLE,
    VALIDATING_SIZE,
    HASHING_SHA256,
    CONNECTING,
    TRANSFERRING,
    VERIFYING_SHA256,
    COMPLETED,
    FAILED
}

/**
 * State bất biến biểu diễn tiến độ truyền/tải tệp theo từng chunk byte và kết quả đối soát SHA-256.
 * Dùng để cập nhật trực tiếp lên giao diện Compose Multiplatform qua StateFlow.
 */
data class FileTransferProgressState(
    val transferId: String,
    val fileId: String? = null,
    val messageId: String? = null,
    val fileName: String,
    val direction: TransferDirection,
    val phase: TransferPhase = TransferPhase.IDLE,
    val transferredBytes: Long = 0L,
    val totalBytes: Long = 0L,
    val progressPercent: Int = 0,
    val expectedSha256: String = "",
    val actualSha256: String = "",
    val isSha256Verified: Boolean = false,
    val savedFilePath: String? = null,
    val errorMessage: String? = null
)

/**
 * Quản lý truyền và tải tệp qua kết nối TCP độc lập (Port 8890) phía Kotlin Client.
 *
 * Đặc điểm kỹ thuật:
 * 1. Mở kết nối Socket riêng trên Dispatchers.IO cho mỗi phiên truyền/tải tệp, hoàn toàn tách biệt
 *    với luồng Chat TCP (Port 8888/8887) để không bao giờ làm đứng UI hay trễ tin nhắn.
 * 2. Kiểm tra giới hạn dung lượng (Max File Size) trước và trong khi truyền.
 * 3. Tính mã băm SHA-256 theo luồng chunk (Streaming SHA-256) trước khi gửi và tính lại sau khi tải
 *    để xác minh tính toàn vẹn 100%.
 * 4. Phát tiến độ (0% -> 100%) theo từng chunk qua StateFlow và tự động xóa tệp tạm (.part) nếu đứt kết nối.
 */
object FileTransferManager {

    const val MAGIC_FILE_HEADER: Short = 0x5046 // "PF"
    const val CMD_UPLOAD: Byte = 1
    const val CMD_DOWNLOAD: Byte = 2

    const val STATUS_READY = 100
    const val STATUS_OK = 200
    const val STATUS_ERR_SIZE_LIMIT = 413
    const val STATUS_ERR_CHECKSUM = 422

    const val DEFAULT_FILE_PORT = 8890
    const val DEFAULT_CHUNK_SIZE = 8192
    const val DEFAULT_MAX_FILE_SIZE_BYTES = 25L * 1024L * 1024L // 25 MB

    @Volatile
    var serverHost: String = "127.0.0.1"

    @Volatile
    var serverPort: Int = DEFAULT_FILE_PORT

    @Volatile
    var maxFileSizeBytes: Long = DEFAULT_MAX_FILE_SIZE_BYTES

    private val _activeTransfers = MutableStateFlow<Map<String, FileTransferProgressState>>(emptyMap())
    val activeTransfers: StateFlow<Map<String, FileTransferProgressState>> = _activeTransfers.asStateFlow()

    private val _latestTransfer = MutableStateFlow<FileTransferProgressState?>(null)
    val latestTransfer: StateFlow<FileTransferProgressState?> = _latestTransfer.asStateFlow()

    /**
     * Tính mã băm SHA-256 của tệp trên luồng nền theo từng chunk 8KB.
     */
    suspend fun computeSha256Hex(file: File, chunkSize: Int = DEFAULT_CHUNK_SIZE): String = withContext(Dispatchers.IO) {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(chunkSize)
        FileInputStream(file).use { input ->
            var read: Int
            while (input.read(buffer).also { read = it } != -1) {
                coroutineContext.ensureActive()
                digest.update(buffer, 0, read)
            }
        }
        digest.digest().joinToString("") { "%02x".format(it) }
    }

    /**
     * Định dạng dung lượng byte sang chuỗi dễ đọc (KB / MB).
     */
    fun formatFileSize(bytes: Long): String {
        return when {
            bytes >= 1024 * 1024 -> String.format("%.2f MB", bytes.toDouble() / (1024.0 * 1024.0))
            bytes >= 1024 -> String.format("%.1f KB", bytes.toDouble() / 1024.0)
            else -> "$bytes B"
        }
    }

    /**
     * Gửi (Upload) một tệp lên PulseFileTransferServer qua kết nối TCP riêng biệt.
     */
    suspend fun uploadFile(
        file: File,
        conversationId: String,
        senderId: String,
        senderName: String,
        recipientId: String = "",
        isGroup: Boolean = false,
        mimeType: String = guessMimeType(file.name),
        host: String = serverHost,
        port: Int = serverPort,
        configuredMaxBytes: Long = maxFileSizeBytes,
        onProgress: (FileTransferProgressState) -> Unit = {}
    ): Result<FileAttachment> = withContext(Dispatchers.IO) {
        val transferId = "up_${UUID.randomUUID().toString().substring(0, 8)}"
        val fileSize = if (file.exists()) file.length() else 0L

        var state = FileTransferProgressState(
            transferId = transferId,
            fileName = file.name,
            direction = TransferDirection.UPLOAD,
            phase = TransferPhase.VALIDATING_SIZE,
            totalBytes = fileSize
        )
        publishState(state, onProgress)

        // 1. Kiểm tra tồn tại và giới hạn dung lượng ở phía Client trước khi mở kết nối
        if (!file.exists() || !file.isFile) {
            return@withContext failTransfer(state, "Tệp không tồn tại hoặc không hợp lệ: ${file.name}", onProgress)
        }
        if (fileSize <= 0L) {
            return@withContext failTransfer(state, "Không thể gửi tệp rỗng (0 bytes): ${file.name}", onProgress)
        }
        if (fileSize > configuredMaxBytes) {
            return@withContext failTransfer(
                state,
                "Tệp '${file.name}' (${formatFileSize(fileSize)}) vượt quá giới hạn tối đa cho phép (${formatFileSize(configuredMaxBytes)}).",
                onProgress
            )
        }

        try {
            // 2. Tính mã băm SHA-256 của tệp trước khi gửi
            state = state.copy(phase = TransferPhase.HASHING_SHA256)
            publishState(state, onProgress)

            val expectedSha256 = computeSha256Hex(file)
            state = state.copy(
                phase = TransferPhase.CONNECTING,
                expectedSha256 = expectedSha256
            )
            publishState(state, onProgress)

            // 3. Mở kết nối Socket độc lập tới cổng File Transfer Server
            Socket().use { socket ->
                socket.soTimeout = 30_000
                socket.connect(InetSocketAddress(host, port), 5_000)

                DataInputStream(BufferedInputStream(socket.getInputStream())).use { input ->
                    DataOutputStream(BufferedOutputStream(socket.getOutputStream())).use { output ->

                        // Gửi Header & Metadata
                        output.writeShort(MAGIC_FILE_HEADER.toInt())
                        output.writeByte(CMD_UPLOAD.toInt())
                        output.writeUTF(conversationId)
                        output.writeUTF(senderId)
                        output.writeUTF(senderName)
                        output.writeUTF(recipientId)
                        output.writeBoolean(isGroup)
                        output.writeUTF(file.name)
                        output.writeUTF(mimeType)
                        output.writeLong(fileSize)
                        output.writeUTF(expectedSha256)
                        output.flush()

                        // Đọc phản hồi kiểm tra metadata từ Server
                        val readyStatus = input.readInt()
                        val readyMessage = input.readUTF()
                        if (readyStatus != STATUS_READY) {
                            return@withContext failTransfer(
                                state,
                                "Server từ chối nhận tệp [$readyStatus]: $readyMessage",
                                onProgress
                            )
                        }

                        // 4. Truyền dữ liệu theo từng chunk và báo cáo tiến độ 0% -> 100%
                        state = state.copy(phase = TransferPhase.TRANSFERRING, transferredBytes = 0L, progressPercent = 0)
                        publishState(state, onProgress)

                        val buffer = ByteArray(DEFAULT_CHUNK_SIZE)
                        var totalSent = 0L
                        var lastReportedPercent = -1

                        BufferedInputStream(FileInputStream(file)).use { fileIn ->
                            var bytesRead: Int
                            while (fileIn.read(buffer).also { bytesRead = it } != -1) {
                                coroutineContext.ensureActive()
                                output.write(buffer, 0, bytesRead)
                                totalSent += bytesRead

                                val percent = ((totalSent * 100L) / fileSize).toInt().coerceIn(0, 100)
                                if (percent != lastReportedPercent || totalSent == fileSize) {
                                    lastReportedPercent = percent
                                    state = state.copy(
                                        transferredBytes = totalSent,
                                        progressPercent = percent
                                    )
                                    publishState(state, onProgress)
                                }
                            }
                        }
                        output.flush()

                        // 5. Chờ Server đối chiếu SHA-256 và xác nhận hoàn tất
                        state = state.copy(phase = TransferPhase.VERIFYING_SHA256)
                        publishState(state, onProgress)

                        val finalStatus = input.readInt()
                        val finalMsg = input.readUTF()
                        if (finalStatus != STATUS_OK) {
                            return@withContext failTransfer(
                                state,
                                "Lỗi xác nhận tệp từ Server [$finalStatus]: $finalMsg",
                                onProgress
                            )
                        }

                        val remoteFileId = input.readUTF()
                        val remoteMessageId = input.readUTF()
                        val serverSha256 = input.readUTF()
                        val serverReceivedBytes = input.readLong()

                        val verified = serverSha256.equals(expectedSha256, ignoreCase = true) &&
                                serverReceivedBytes == fileSize

                        if (!verified) {
                            return@withContext failTransfer(
                                state,
                                "Đối soát SHA-256 không khớp sau khi gửi! Client=$expectedSha256, Server=$serverSha256",
                                onProgress
                            )
                        }

                        state = state.copy(
                            fileId = remoteFileId,
                            messageId = remoteMessageId,
                            phase = TransferPhase.COMPLETED,
                            transferredBytes = serverReceivedBytes,
                            progressPercent = 100,
                            actualSha256 = serverSha256,
                            isSha256Verified = true,
                            savedFilePath = file.absolutePath
                        )
                        publishState(state, onProgress)

                        val attachment = FileAttachment(
                            fileId = remoteFileId,
                            fileName = file.name,
                            fileSize = formatFileSize(fileSize),
                            fileSizeBytes = fileSize,
                            isVerified = true,
                            verificationHash = "#sha256_${serverSha256.take(12)}",
                            localPath = file.absolutePath
                        )
                        return@withContext Result.success(attachment)
                    }
                }
            }
        } catch (e: EOFException) {
            return@withContext failTransfer(state, "Kết nối bị ngắt đột ngột khi đang tải tệp lên Server.", onProgress, e)
        } catch (e: SocketException) {
            return@withContext failTransfer(state, "Lỗi kết nối mạng khi truyền tệp: ${e.message}", onProgress, e)
        } catch (e: IOException) {
            return@withContext failTransfer(state, "Lỗi I/O truyền tệp: ${e.message}", onProgress, e)
        } catch (e: Exception) {
            return@withContext failTransfer(state, "Lỗi không xác định khi gửi tệp: ${e.message}", onProgress, e)
        }
    }

    /**
     * Tải (Download) một tệp từ PulseFileTransferServer về thư mục máy trạm qua kết nối TCP riêng,
     * tính lại SHA-256 trên luồng nhận và tự động xóa tệp tạm (.part) nếu thất bại.
     */
    suspend fun downloadFile(
        fileId: String,
        targetDirectory: File = File(System.getProperty("user.home"), "Downloads/PulseDesk"),
        host: String = serverHost,
        port: Int = serverPort,
        configuredMaxBytes: Long = maxFileSizeBytes,
        onProgress: (FileTransferProgressState) -> Unit = {}
    ): Result<File> = withContext(Dispatchers.IO) {
        val transferId = "dl_${UUID.randomUUID().toString().substring(0, 8)}"
        var state = FileTransferProgressState(
            transferId = transferId,
            fileId = fileId,
            fileName = fileId,
            direction = TransferDirection.DOWNLOAD,
            phase = TransferPhase.CONNECTING
        )
        publishState(state, onProgress)

        if (!targetDirectory.exists()) {
            targetDirectory.mkdirs()
        }

        var tempPartFile: File? = null
        var downloadSuccess = false

        try {
            Socket().use { socket ->
                socket.soTimeout = 30_000
                socket.connect(InetSocketAddress(host, port), 5_000)

                DataInputStream(BufferedInputStream(socket.getInputStream())).use { input ->
                    DataOutputStream(BufferedOutputStream(socket.getOutputStream())).use { output ->

                        // 1. Gửi yêu cầu tải tệp theo fileId
                        output.writeShort(MAGIC_FILE_HEADER.toInt())
                        output.writeByte(CMD_DOWNLOAD.toInt())
                        output.writeUTF(fileId)
                        output.flush()

                        val status = input.readInt()
                        val serverMessage = input.readUTF()
                        if (status != STATUS_OK) {
                            return@withContext failTransfer(
                                state,
                                "Không thể tải tệp [$status]: $serverMessage",
                                onProgress
                            )
                        }

                        val resolvedFileId = input.readUTF()
                        val originalFileName = input.readUTF()
                        val mimeType = input.readUTF()
                        val totalFileSize = input.readLong()
                        val expectedSha256 = input.readUTF().trim().lowercase()

                        state = state.copy(
                            fileId = resolvedFileId,
                            fileName = originalFileName,
                            phase = TransferPhase.VALIDATING_SIZE,
                            totalBytes = totalFileSize,
                            expectedSha256 = expectedSha256
                        )
                        publishState(state, onProgress)

                        // 2. Kiểm tra giới hạn dung lượng tệp tải về ở phía Client
                        if (totalFileSize <= 0L || totalFileSize > configuredMaxBytes) {
                            return@withContext failTransfer(
                                state,
                                "Dung lượng tệp tải về ($totalFileSize bytes) vượt giới hạn an toàn ($configuredMaxBytes bytes).",
                                onProgress
                            )
                        }

                        val safeName = originalFileName.replace(Regex("[^a-zA-Z0-9._\\-() ]"), "_")
                        tempPartFile = File(targetDirectory, "${resolvedFileId}_$safeName.part")
                        val finalTargetFile = File(targetDirectory, safeName)

                        // 3. Nhận từng chunk byte vào tệp tạm (.part), cập nhật SHA-256 và báo tiến độ 0% -> 100%
                        state = state.copy(phase = TransferPhase.TRANSFERRING, transferredBytes = 0L, progressPercent = 0)
                        publishState(state, onProgress)

                        val sha256Digest = MessageDigest.getInstance("SHA-256")
                        val buffer = ByteArray(DEFAULT_CHUNK_SIZE)
                        var totalReceived = 0L
                        var lastReportedPercent = -1

                        BufferedOutputStream(FileOutputStream(tempPartFile!!)).use { fileOut ->
                            while (totalReceived < totalFileSize) {
                                coroutineContext.ensureActive()
                                val toRead = minOf(buffer.size.toLong(), totalFileSize - totalReceived).toInt()
                                val bytesRead = input.read(buffer, 0, toRead)
                                if (bytesRead == -1) {
                                    throw EOFException(
                                        "Đứt kết nối giữa chừng khi đang tải tệp '$originalFileName': Đã nhận $totalReceived/$totalFileSize bytes."
                                    )
                                }

                                fileOut.write(buffer, 0, bytesRead)
                                sha256Digest.update(buffer, 0, bytesRead)
                                totalReceived += bytesRead

                                val percent = ((totalReceived * 100L) / totalFileSize).toInt().coerceIn(0, 100)
                                if (percent != lastReportedPercent || totalReceived == totalFileSize) {
                                    lastReportedPercent = percent
                                    state = state.copy(
                                        transferredBytes = totalReceived,
                                        progressPercent = percent
                                    )
                                    publishState(state, onProgress)
                                }
                            }
                            fileOut.flush()
                        }

                        // 4. Tính mã băm SHA-256 sau khi tải xong để xác minh tính toàn vẹn
                        state = state.copy(phase = TransferPhase.VERIFYING_SHA256)
                        publishState(state, onProgress)

                        val actualSha256 = sha256Digest.digest().joinToString("") { "%02x".format(it) }
                        if (!actualSha256.equals(expectedSha256, ignoreCase = true)) {
                            return@withContext failTransfer(
                                state.copy(actualSha256 = actualSha256),
                                "Cảnh báo an ninh: Mã băm SHA-256 tệp tải về không khớp! Expected=$expectedSha256, Actual=$actualSha256",
                                onProgress
                            )
                        }

                        // 5. Chuyển tệp tạm (.part) thành tệp hoàn chỉnh khi đã khớp 100% SHA-256
                        Files.move(
                            tempPartFile!!.toPath(),
                            finalTargetFile.toPath(),
                            StandardCopyOption.REPLACE_EXISTING
                        )
                        downloadSuccess = true

                        state = state.copy(
                            phase = TransferPhase.COMPLETED,
                            transferredBytes = totalReceived,
                            progressPercent = 100,
                            actualSha256 = actualSha256,
                            isSha256Verified = true,
                            savedFilePath = finalTargetFile.absolutePath
                        )
                        publishState(state, onProgress)

                        return@withContext Result.success(finalTargetFile)
                    }
                }
            }
        } catch (e: EOFException) {
            return@withContext failTransfer(state, e.message ?: "Mất kết nối giữa chừng khi tải tệp.", onProgress, e)
        } catch (e: SocketException) {
            return@withContext failTransfer(state, "Lỗi kết nối Socket khi tải tệp: ${e.message}", onProgress, e)
        } catch (e: IOException) {
            return@withContext failTransfer(state, "Lỗi đọc/ghi tệp khi tải xuống: ${e.message}", onProgress, e)
        } catch (e: Exception) {
            return@withContext failTransfer(state, "Lỗi tải tệp: ${e.message}", onProgress, e)
        } finally {
            // 6. Dọn dẹp tệp dở dang (.part) nếu tải thất bại hoặc sai lệch SHA-256
            if (!downloadSuccess) {
                tempPartFile?.let { part ->
                    if (part.exists()) {
                        part.delete()
                    }
                }
            }
        }
    }

    private fun publishState(
        state: FileTransferProgressState,
        onProgress: (FileTransferProgressState) -> Unit
    ) {
        _activeTransfers.update { current -> current + (state.transferId to state) }
        _latestTransfer.value = state
        onProgress(state)
    }

    private fun <T> failTransfer(
        currentState: FileTransferProgressState,
        errorMsg: String,
        onProgress: (FileTransferProgressState) -> Unit,
        cause: Throwable? = null
    ): Result<T> {
        val failedState = currentState.copy(
            phase = TransferPhase.FAILED,
            errorMessage = errorMsg
        )
        publishState(failedState, onProgress)
        return Result.failure(IOException(errorMsg, cause))
    }

    fun isImageFileName(fileName: String): Boolean {
        val lower = fileName.lowercase()
        return lower.endsWith(".png") ||
                lower.endsWith(".jpg") ||
                lower.endsWith(".jpeg") ||
                lower.endsWith(".webp") ||
                lower.endsWith(".gif") ||
                lower.endsWith(".bmp")
    }

    fun resolveLocalFile(attachment: FileAttachment, includeServerStorage: Boolean = true): File? {
        attachment.localPath?.takeIf { it.isNotBlank() }?.let { path ->
            val f = File(path)
            if (f.exists() && f.isFile) return f
        }

        val safeName = attachment.fileName.replace(Regex("[^a-zA-Z0-9._\\-() ]"), "_")
        val downloadsDir = File(System.getProperty("user.home"), "Downloads/PulseDesk")
        File(downloadsDir, safeName).takeIf { it.exists() && it.isFile }?.let { return it }
        File(downloadsDir, attachment.fileName).takeIf { it.exists() && it.isFile }?.let { return it }

        if (!includeServerStorage) return null

        val storageCandidates = listOf(
            File("server/build/pulsedesk-storage"),
            File("build/pulsedesk-storage")
        )
        for (dir in storageCandidates) {
            if (!dir.exists() || !dir.isDirectory) continue
            File(dir, "${attachment.fileId}_$safeName").takeIf { it.exists() && it.isFile }?.let { return it }
            dir.listFiles()?.firstOrNull {
                it.isFile && (it.name == attachment.fileName || it.name.endsWith("_$safeName"))
            }?.let { return it }
        }
        return null
    }

    fun openFileWithSystemViewer(file: File): Boolean {
        if (!file.exists()) return false
        return runCatching {
            val osName = System.getProperty("os.name").lowercase()
            if (osName.contains("linux")) {
                ProcessBuilder("xdg-open", file.absolutePath).start()
                true
            } else if (osName.contains("mac")) {
                ProcessBuilder("open", file.absolutePath).start()
                true
            } else if (java.awt.Desktop.isDesktopSupported()) {
                java.awt.Desktop.getDesktop().open(file)
                true
            } else {
                false
            }
        }.getOrElse {
            runCatching {
                if (java.awt.Desktop.isDesktopSupported()) {
                    java.awt.Desktop.getDesktop().open(file)
                    true
                } else false
            }.getOrDefault(false)
        }
    }

    fun openContainingFolder(file: File): Boolean {
        val targetDir = if (file.isDirectory) file else file.parentFile ?: return false
        if (!targetDir.exists()) return false
        return openFileWithSystemViewer(targetDir)
    }

    fun clearLatestTransfer() {
        _latestTransfer.value = null
    }

    private fun guessMimeType(fileName: String): String {
        val lower = fileName.lowercase()
        return when {
            lower.endsWith(".pdf") -> "application/pdf"
            lower.endsWith(".json") -> "application/json"
            lower.endsWith(".png") -> "image/png"
            lower.endsWith(".jpg") || lower.endsWith(".jpeg") -> "image/jpeg"
            lower.endsWith(".webp") -> "image/webp"
            lower.endsWith(".gif") -> "image/gif"
            lower.endsWith(".bmp") -> "image/bmp"
            lower.endsWith(".txt") || lower.endsWith(".log") -> "text/plain"
            else -> "application/octet-stream"
        }
    }
}
