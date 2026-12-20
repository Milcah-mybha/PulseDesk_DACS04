package com.pulsedesk.network

import com.pulsedesk.data.local.DatabaseManager
import com.pulsedesk.model.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.URI
import java.net.URLEncoder
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.charset.StandardCharsets
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * Kết quả trả về sau khi xác thực hoặc đăng ký qua Backend API.
 */
data class AuthResult(
    val success: Boolean,
    val email: String? = null,
    val role: String? = null,
    val fullName: String? = null,
    val errorMessage: String? = null
)

/**
 * Client kết nối REST API của Spring Boot Server (kết nối trực tiếp tới MongoDB Atlas).
 */
object PulseAuthApiClient {
    private val BASE_URL: String
        get() = ServerEndpointConfig.authBaseUrl
    private val API_ROOT_URL: String
        get() = ServerEndpointConfig.apiRoot
    private val TIME_FORMATTER: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm", Locale.getDefault())

    @Volatile
    private var cachedUsers: List<RegisteredAccountInfo> = emptyList()

    @Volatile
    var currentAuthToken: String? = null
        private set

    private val client = HttpClient.newBuilder()
        .connectTimeout(Duration.ofSeconds(3))
        .build()

    private fun HttpRequest.Builder.withAuthHeader(tokenOverride: String? = null): HttpRequest.Builder {
        val token = (tokenOverride ?: currentAuthToken)?.trim()
        if (!token.isNullOrEmpty()) {
            header("Authorization", "Bearer $token")
        }
        return this
    }

    fun clearLocalSession() {
        currentAuthToken = null
        cachedUsers = emptyList()
    }

    suspend fun revokeRemoteSession(tokenOverride: String? = null) = withContext(Dispatchers.IO) {
        val token = (tokenOverride ?: currentAuthToken)?.trim()
        if (token.isNullOrEmpty()) return@withContext
        runCatching {
            val request = HttpRequest.newBuilder()
                .uri(URI.create("$BASE_URL/logout"))
                .withAuthHeader(token)
                .timeout(Duration.ofSeconds(3))
                .POST(HttpRequest.BodyPublishers.noBody())
                .build()
            client.send(request, HttpResponse.BodyHandlers.discarding())
        }
    }

    private fun parseMongoUnavailableIfAny(statusCode: Int, resJson: JSONObject?): AuthResult? {
        if (statusCode == 503 || resJson?.optString("code") == "MONGODB_UNAVAILABLE") {
            val errMsg = resJson?.optString("error", "")?.ifBlank { null }
                ?: "Backend Server đã tự động khởi động (Port 8080/8888), nhưng không thể kết nối MongoDB Atlas (kiểm tra mạng hoặc thêm IP hiện tại vào MongoDB Atlas Network Access)."
            EmbeddedServerManager.markDbOffline(errMsg)
            return AuthResult(success = false, errorMessage = errMsg)
        }
        return null
    }

    private fun buildNetworkFailureResult(ex: Exception?): AuthResult {
        val snap = EmbeddedServerManager.state.value
        val message = when (snap.status) {
            BackendStatus.STARTING ->
                "Backend Server đang tự động khởi động (Port 8080/8888), vui lòng đợi vài giây rồi thử lại!"
            BackendStatus.FAILED ->
                "Không thể tự động khởi động Backend Server: ${snap.detailMessage ?: ex?.message ?: "Lỗi không xác định"}"
            else ->
                "Không thể kết nối Backend Server (${ServerEndpointConfig.httpOrigin})${ex?.message?.let { ": $it" } ?: ""}"
        }
        return AuthResult(success = false, errorMessage = message)
    }

    /**
     * Xác thực đăng nhập với MongoDB Atlas qua Backend Server, bắt buộc đối chiếu đúng vai trò cổng đăng nhập.
     */
    suspend fun login(identifier: String, password: String, expectedRole: String = ""): AuthResult = withContext(Dispatchers.IO) {
        try {
            if (!EmbeddedServerManager.awaitHttpReady(timeoutMs = 12_000L)) {
                return@withContext buildNetworkFailureResult(null)
            }

            val normalizedExpectedRole = expectedRole.trim().uppercase()
            val jsonBody = JSONObject().apply {
                put("identifier", identifier)
                put("password", password)
                if (normalizedExpectedRole.isNotEmpty()) {
                    put("expectedRole", normalizedExpectedRole)
                }
            }
            val request = HttpRequest.newBuilder()
                .uri(URI.create("$BASE_URL/login"))
                .header("Content-Type", "application/json")
                .timeout(Duration.ofSeconds(10))
                .POST(HttpRequest.BodyPublishers.ofString(jsonBody.toString()))
                .build()

            val response = client.send(request, HttpResponse.BodyHandlers.ofString())
            val resJson = runCatching { JSONObject(response.body()) }.getOrNull()

            parseMongoUnavailableIfAny(response.statusCode(), resJson)?.let {
                return@withContext it
            }

            if (response.statusCode() == 200 && resJson?.optString("status") == "SUCCESS") {
                val actualRole = resJson.optString("role", "").trim().uppercase()
                if (normalizedExpectedRole.isNotEmpty() && actualRole != normalizedExpectedRole) {
                    val actualLabel = resJson.optString("roleTitle", actualRole)
                    return@withContext AuthResult(
                        success = false,
                        errorMessage = "Sai phân quyền! Tài khoản này thuộc vai trò [$actualLabel], không được phép đăng nhập ở cổng [$normalizedExpectedRole]!"
                    )
                }
                currentAuthToken = resJson.optString("authToken", "").takeIf { it.isNotBlank() }
                AuthResult(
                    success = true,
                    email = resJson.optString("email", identifier),
                    role = resJson.optString("roleTitle", "Staff Member"),
                    fullName = resJson.optString("fullName")
                )
            } else {
                AuthResult(
                    success = false,
                    errorMessage = resJson?.optString("error", "")?.ifBlank { null }
                        ?: "Email hoặc mật khẩu không chính xác!"
                )
            }
        } catch (e: Exception) {
            buildNetworkFailureResult(e)
        }
    }

    /**
     * Đăng ký tài khoản người dùng mới và lưu trực tiếp vào MongoDB Atlas.
     */
    suspend fun register(
        fullName: String,
        email: String,
        staffId: String,
        password: String,
        role: String,
        persistSessionToken: Boolean = true
    ): AuthResult = withContext(Dispatchers.IO) {
        try {
            if (!EmbeddedServerManager.awaitHttpReady(timeoutMs = 12_000L)) {
                return@withContext buildNetworkFailureResult(null)
            }

            val jsonBody = JSONObject().apply {
                put("fullName", fullName)
                put("email", email)
                put("staffId", staffId)
                put("password", password)
                put("role", role)
            }
            val request = HttpRequest.newBuilder()
                .uri(URI.create("$BASE_URL/register"))
                .header("Content-Type", "application/json")
                .withAuthHeader()
                .timeout(Duration.ofSeconds(10))
                .POST(HttpRequest.BodyPublishers.ofString(jsonBody.toString()))
                .build()

            val response = client.send(request, HttpResponse.BodyHandlers.ofString())
            val resJson = runCatching { JSONObject(response.body()) }.getOrNull()

            parseMongoUnavailableIfAny(response.statusCode(), resJson)?.let {
                return@withContext it
            }

            if (response.statusCode() == 200 && resJson?.optString("status") == "SUCCESS") {
                if (persistSessionToken) {
                    resJson.optString("authToken", "").takeIf { it.isNotBlank() }?.let {
                        currentAuthToken = it
                    }
                }
                AuthResult(
                    success = true,
                    email = resJson.optString("email", email),
                    role = resJson.optString("roleTitle", role),
                    fullName = resJson.optString("fullName", fullName)
                )
            } else {
                AuthResult(
                    success = false,
                    errorMessage = resJson?.optString("error", "")?.ifBlank { null }
                        ?: "Đăng ký thất bại!"
                )
            }
        } catch (e: Exception) {
            buildNetworkFailureResult(e)
        }
    }

    data class RegisteredAccountInfo(
        val id: String,
        val email: String,
        val staffId: String,
        val fullName: String,
        val role: String,
        val roleTitle: String
    ) {
        val normalizedRole: String
            get() = role.trim().uppercase()

        val bestDisplayName: String
            get() = fullName.trim().ifBlank { email.substringBefore("@") }.ifBlank { staffId }

        fun canonicalKey(): String {
            val source = email.ifBlank { staffId }.ifBlank { fullName }.ifBlank { id }
            return normalizeAccountKey(source)
        }

        fun matchesIdentity(identifier: String, displayName: String = ""): Boolean {
            val idTrim = identifier.trim()
            val nameTrim = displayName.trim()
            if (idTrim.isNotBlank()) {
                if (email.equals(idTrim, ignoreCase = true) ||
                    staffId.equals(idTrim, ignoreCase = true) ||
                    fullName.equals(idTrim, ignoreCase = true)
                ) {
                    return true
                }
                val idPrefix = idTrim.substringBefore("@")
                if (idPrefix.isNotBlank() &&
                    (email.substringBefore("@").equals(idPrefix, ignoreCase = true) ||
                        fullName.equals(idPrefix, ignoreCase = true))
                ) {
                    return true
                }
            }
            return nameTrim.isNotBlank() &&
                (fullName.equals(nameTrim, ignoreCase = true) ||
                    email.substringBefore("@").equals(nameTrim, ignoreCase = true))
        }
    }

    fun normalizeAccountKey(value: String): String {
        return value.trim()
            .lowercase()
            .replace(Regex("[^a-z0-9_-]"), "_")
            .replace(Regex("_+"), "_")
            .trim('_')
            .ifBlank { "user" }
    }

    fun buildDirectConversationId(accountKeyA: String, accountKeyB: String): String {
        val normA = normalizeAccountKey(accountKeyA)
        val normB = normalizeAccountKey(accountKeyB)
        val (first, second) = if (normA <= normB) normA to normB else normB to normA
        return "dm_${first}__${second}"
    }

    suspend fun fetchRegisteredUsers(): List<RegisteredAccountInfo> = withContext(Dispatchers.IO) {
        try {
            val request = HttpRequest.newBuilder()
                .uri(URI.create("$API_ROOT_URL/users"))
                .withAuthHeader()
                .timeout(Duration.ofSeconds(4))
                .GET()
                .build()

            val response = client.send(request, HttpResponse.BodyHandlers.ofString())
            if (response.statusCode() != 200) return@withContext emptyList()

            val resJson = JSONObject(response.body())
            val usersArray = resJson.optJSONArray("users") ?: return@withContext emptyList()
            val parsed = buildList {
                for (i in 0 until usersArray.length()) {
                    val obj = usersArray.optJSONObject(i) ?: continue
                    add(
                        RegisteredAccountInfo(
                            id = obj.optString("id", ""),
                            email = obj.optString("email", ""),
                            staffId = obj.optString("staffId", ""),
                            fullName = obj.optString("fullName", ""),
                            role = obj.optString("role", "CUSTOMER"),
                            roleTitle = obj.optString("roleTitle", "")
                        )
                    )
                }
            }
            if (parsed.isNotEmpty()) {
                cachedUsers = parsed
            }
            parsed
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun isSameAccount(nameOrIdA: String, nameOrIdB: String): Boolean {
        val trimA = nameOrIdA.trim()
        val trimB = nameOrIdB.trim()
        if (trimA.isBlank() || trimB.isBlank()) return false
        if (normalizeAccountKey(trimA) == normalizeAccountKey(trimB)) return true

        val users = cachedUsers
        if (users.isEmpty()) return false
        val acctA = users.firstOrNull { it.matchesIdentity(trimA, trimA) } ?: return false
        val acctB = users.firstOrNull { it.matchesIdentity(trimB, trimB) } ?: return false
        return acctA.canonicalKey() == acctB.canonicalKey()
    }

    private fun formatMessageTimestamp(rawTimestamp: String): String {
        val cleaned = rawTimestamp.trim()
        if (cleaned.isBlank()) return "Vừa xong"
        return try {
            val instant = Instant.parse(cleaned)
            TIME_FORMATTER.withZone(ZoneId.systemDefault()).format(instant)
        } catch (_: Exception) {
            cleaned
        }
    }

    private fun formatReadableSize(bytes: Long): String {
        if (bytes <= 0L) return "0 B"
        if (bytes < 1024L) return "$bytes B"
        val kb = bytes / 1024.0
        if (kb < 1024.0) return String.format(Locale.US, "%.1f KB", kb)
        val mb = kb / 1024.0
        return String.format(Locale.US, "%.1f MB", mb)
    }

    suspend fun fetchConversationMessages(conversationId: String): List<ChatMessage> = withContext(Dispatchers.IO) {
        if (conversationId.isBlank()) return@withContext emptyList()
        try {
            val encodedConvId = URLEncoder.encode(conversationId, StandardCharsets.UTF_8)
            val request = HttpRequest.newBuilder()
                .uri(URI.create("$API_ROOT_URL/conversations/$encodedConvId/messages"))
                .withAuthHeader()
                .timeout(Duration.ofSeconds(4))
                .GET()
                .build()

            val response = client.send(request, HttpResponse.BodyHandlers.ofString())
            if (response.statusCode() != 200) return@withContext emptyList()

            val array = JSONArray(response.body())
            buildList {
                for (i in 0 until array.length()) {
                    val obj = array.optJSONObject(i) ?: continue
                    val id = obj.optString("id", "srv_${conversationId}_$i")
                    val convId = obj.optString("conversationId", conversationId)
                    val senderId = obj.optString("senderId", "").trim()
                    val senderName = obj.optString("senderName", "").trim()
                    val senderTypeStr = obj.optString("senderType", "CUSTOMER").trim().uppercase()
                    val senderType = when (senderTypeStr) {
                        "SYSTEM" -> MessageSenderType.SYSTEM
                        "STAFF", "ADMIN", "AGENT" -> MessageSenderType.AGENT
                        else -> MessageSenderType.CUSTOMER
                    }
                    val content = obj.optString("content", "")
                    val timestamp = formatMessageTimestamp(obj.optString("timestamp", ""))
                    val attObj = obj.optJSONObject("attachment")
                    val attachment = if (attObj != null) {
                        val fileName = attObj.optString("fileName", "document")
                        val fileUrl = attObj.optString("fileUrl", "")
                        val sizeBytes = attObj.optLong("fileSizeBytes", 0L)
                        val fileId = fileUrl.substringAfterLast("/").ifBlank { fileName }
                        FileAttachment(
                            fileId = fileId,
                            fileName = fileName,
                            fileSize = formatReadableSize(sizeBytes),
                            fileSizeBytes = sizeBytes,
                            isVerified = true,
                            verificationHash = attObj.optString("sha256", "")
                        )
                    } else null

                    val localAvatar = if (senderId.isNotBlank()) {
                        DatabaseManager.getSetting("profile_avatar_$senderId", "")
                    } else {
                        ""
                    }

                    add(
                        ChatMessage(
                            id = id,
                            conversationId = convId,
                            senderType = senderType,
                            message = content,
                            timestamp = timestamp,
                            fileAttachment = attachment,
                            senderName = senderName,
                            senderAvatar = localAvatar
                        )
                    )
                }
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    suspend fun fetchSupportSnapshot(): SupportSystemSnapshot = withContext(Dispatchers.IO) {
        try {
            val request = HttpRequest.newBuilder()
                .uri(URI.create("$API_ROOT_URL/support/state"))
                .withAuthHeader()
                .timeout(Duration.ofSeconds(4))
                .GET()
                .build()
            val response = client.send(request, HttpResponse.BodyHandlers.ofString())
            if (response.statusCode() != 200) return@withContext SupportSystemSnapshot()

            val json = JSONObject(response.body())
            val agentsArr = json.optJSONArray("agents") ?: JSONArray()
            val locksArr = json.optJSONArray("locks") ?: JSONArray()
            val agents = buildList {
                for (i in 0 until agentsArr.length()) {
                    agentsArr.optJSONObject(i)?.let { add(AgentShiftStateDto.fromJson(it)) }
                }
            }
            val locks = buildList {
                for (i in 0 until locksArr.length()) {
                    locksArr.optJSONObject(i)?.let { add(ConversationLockStateDto.fromJson(it)) }
                }
            }
            SupportSystemSnapshot(agents = agents, locks = locks)
        } catch (_: Exception) {
            SupportSystemSnapshot()
        }
    }

    suspend fun updateShiftStatus(
        userId: String,
        internalName: String,
        role: String,
        shiftCode: String,
        shiftStatus: ShiftStatus
    ): SupportActionResponse = postSupportAction(
        path = "/support/shift",
        body = JSONObject()
            .put("userId", userId)
            .put("internalName", internalName)
            .put("role", role)
            .put("shiftCode", shiftCode)
            .put("shiftStatus", shiftStatus.name)
    )

    suspend fun claimConversation(
        conversationId: String,
        userId: String,
        internalName: String,
        role: String,
        shiftCode: String
    ): SupportActionResponse = postSupportAction(
        path = "/support/claim",
        body = JSONObject()
            .put("conversationId", conversationId)
            .put("userId", userId)
            .put("internalName", internalName)
            .put("role", role)
            .put("shiftCode", shiftCode)
    )

    suspend fun releaseConversation(conversationId: String, userId: String): SupportActionResponse =
        postSupportAction(
            path = "/support/release",
            body = JSONObject()
                .put("conversationId", conversationId)
                .put("userId", userId)
        )

    suspend fun transferConversation(
        conversationId: String,
        fromUserId: String,
        targetUserId: String
    ): SupportActionResponse = postSupportAction(
        path = "/support/transfer",
        body = JSONObject()
            .put("conversationId", conversationId)
            .put("fromUserId", fromUserId)
            .put("targetUserId", targetUserId)
    )

    suspend fun resolveConversation(
        conversationId: String,
        userId: String,
        role: String
    ): SupportActionResponse = postSupportAction(
        path = "/support/resolve",
        body = JSONObject()
            .put("conversationId", conversationId)
            .put("userId", userId)
            .put("role", role)
    )

    suspend fun sendMessageViaHttp(
        conversationId: String,
        messageId: String,
        senderName: String,
        senderType: String,
        content: String,
        shiftCode: String = "CA_SANG",
        attachment: FileAttachment? = null
    ): SupportActionResponse = withContext(Dispatchers.IO) {
        try {
            val encodedConvId = URLEncoder.encode(conversationId, StandardCharsets.UTF_8)
            val body = JSONObject().apply {
                put("id", messageId)
                put("senderName", senderName)
                put("senderType", senderType)
                put("content", content)
                put("shiftCode", shiftCode)
                if (attachment != null) {
                    put(
                        "attachment",
                        JSONObject().apply {
                            put("fileName", attachment.fileName)
                            put("fileType", "application/octet-stream")
                            put("fileSizeBytes", attachment.fileSizeBytes)
                            put("fileUrl", "/files/${attachment.fileId}")
                            put("sha256", attachment.verificationHash)
                        }
                    )
                }
            }
            val request = HttpRequest.newBuilder()
                .uri(URI.create("$API_ROOT_URL/conversations/$encodedConvId/messages"))
                .header("Content-Type", "application/json")
                .withAuthHeader()
                .timeout(Duration.ofSeconds(6))
                .POST(HttpRequest.BodyPublishers.ofString(body.toString()))
                .build()
            val response = client.send(request, HttpResponse.BodyHandlers.ofString())
            if (response.statusCode() == 200) {
                SupportActionResponse(success = true, code = "SENT_HTTP", message = "OK")
            } else {
                val resJson = runCatching { JSONObject(response.body()) }.getOrNull()
                SupportActionResponse(
                    success = false,
                    code = resJson?.optString("code", "HTTP_${response.statusCode()}") ?: "HTTP_${response.statusCode()}",
                    message = resJson?.optString("error", "")?.ifBlank { null } ?: "Gửi tin qua HTTP thất bại (HTTP ${response.statusCode()}).",
                    lock = resJson?.optJSONObject("lock")?.let { ConversationLockStateDto.fromJson(it) }
                )
            }
        } catch (e: Exception) {
            SupportActionResponse(
                success = false,
                code = "NETWORK_ERROR",
                message = "Không thể gửi tin nhắn tới Backend Server: ${e.message}"
            )
        }
    }

    private suspend fun postSupportAction(path: String, body: JSONObject): SupportActionResponse = withContext(Dispatchers.IO) {
        try {
            val request = HttpRequest.newBuilder()
                .uri(URI.create("$API_ROOT_URL$path"))
                .header("Content-Type", "application/json")
                .withAuthHeader()
                .timeout(Duration.ofSeconds(4))
                .POST(HttpRequest.BodyPublishers.ofString(body.toString()))
                .build()
            val response = client.send(request, HttpResponse.BodyHandlers.ofString())
            val resJson = runCatching { JSONObject(response.body()) }.getOrNull()
            val lockObj = resJson?.optJSONObject("lock")?.let { ConversationLockStateDto.fromJson(it) }
            val success = response.statusCode() == 200 && resJson?.optString("status") == "SUCCESS"
            SupportActionResponse(
                success = success,
                code = resJson?.optString("code", "") ?: "HTTP_${response.statusCode()}",
                message = resJson?.optString("message", resJson.optString("error", ""))
                    ?.ifBlank { null } ?: "Yêu cầu thất bại (HTTP ${response.statusCode()})",
                lock = lockObj
            )
        } catch (e: Exception) {
            SupportActionResponse(
                success = false,
                code = "NETWORK_ERROR",
                message = "Không thể kết nối Backend Server để cập nhật trạng thái: ${e.message}"
            )
        }
    }

    data class SpamRecordDto(
        val conversationId: String,
        val spam: Boolean,
        val reason: String,
        val spamScore: Int = 0,
        val markedBy: String = ""
    )

    suspend fun fetchSpamConversations(): List<SpamRecordDto> = withContext(Dispatchers.IO) {
        try {
            val request = HttpRequest.newBuilder()
                .uri(URI.create("$API_ROOT_URL/spam/conversations"))
                .withAuthHeader()
                .timeout(Duration.ofSeconds(4))
                .GET()
                .build()
            val response = client.send(request, HttpResponse.BodyHandlers.ofString())
            if (response.statusCode() != 200) return@withContext emptyList()
            val json = JSONObject(response.body())
            val items = json.optJSONArray("items") ?: return@withContext emptyList()
            buildList {
                for (i in 0 until items.length()) {
                    val obj = items.optJSONObject(i) ?: continue
                    val convId = obj.optString("conversationId", "").trim()
                    if (convId.isNotBlank()) {
                        add(
                            SpamRecordDto(
                                conversationId = convId,
                                spam = obj.optBoolean("spam", true),
                                reason = obj.optString("reason", ""),
                                spamScore = obj.optInt("spamScore", 0),
                                markedBy = obj.optString("markedBy", "")
                            )
                        )
                    }
                }
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    suspend fun markConversationSpam(conversationId: String, reason: String = ""): Boolean = withContext(Dispatchers.IO) {
        if (conversationId.isBlank()) return@withContext false
        try {
            val encodedId = URLEncoder.encode(conversationId, StandardCharsets.UTF_8)
            val body = JSONObject().put("reason", reason)
            val request = HttpRequest.newBuilder()
                .uri(URI.create("$API_ROOT_URL/conversations/$encodedId/spam"))
                .header("Content-Type", "application/json")
                .withAuthHeader()
                .timeout(Duration.ofSeconds(4))
                .POST(HttpRequest.BodyPublishers.ofString(body.toString()))
                .build()
            val response = client.send(request, HttpResponse.BodyHandlers.ofString())
            response.statusCode() == 200
        } catch (_: Exception) {
            false
        }
    }

    suspend fun unmarkConversationSpam(conversationId: String): Boolean = withContext(Dispatchers.IO) {
        if (conversationId.isBlank()) return@withContext false
        try {
            val encodedId = URLEncoder.encode(conversationId, StandardCharsets.UTF_8)
            val request = HttpRequest.newBuilder()
                .uri(URI.create("$API_ROOT_URL/conversations/$encodedId/unspam"))
                .header("Content-Type", "application/json")
                .withAuthHeader()
                .timeout(Duration.ofSeconds(4))
                .POST(HttpRequest.BodyPublishers.ofString("{}"))
                .build()
            val response = client.send(request, HttpResponse.BodyHandlers.ofString())
            response.statusCode() == 200
        } catch (_: Exception) {
            false
        }
    }

    data class InvoiceDraftDto(
        val orderCode: String,
        val buyerName: String,
        val taxCode: String,
        val buyerEmail: String,
        val itemSummary: String,
        val subtotalVnd: Long,
        val vatPercent: Int,
        val totalVnd: Long,
        val aiNote: String
    )

    data class InvoiceRequestDto(
        val id: String,
        val conversationId: String,
        val orderCode: String,
        val buyerName: String,
        val taxCode: String,
        val buyerEmail: String,
        val itemSummary: String,
        val subtotalVnd: Long,
        val vatPercent: Int,
        val vatAmountVnd: Long,
        val totalVnd: Long,
        val status: String,
        val requestedByName: String,
        val reviewedByName: String,
        val rejectReason: String,
        val invoiceNumber: String,
        val pdfFileName: String
    )

    suspend fun extractInvoiceDraft(
        text: String,
        customerName: String,
        customerEmail: String
    ): InvoiceDraftDto? = withContext(Dispatchers.IO) {
        try {
            val body = JSONObject()
                .put("text", text)
                .put("customerName", customerName)
                .put("customerEmail", customerEmail)
            val request = HttpRequest.newBuilder()
                .uri(URI.create("$API_ROOT_URL/invoices/extract"))
                .header("Content-Type", "application/json")
                .withAuthHeader()
                .timeout(Duration.ofSeconds(5))
                .POST(HttpRequest.BodyPublishers.ofString(body.toString()))
                .build()
            val response = client.send(request, HttpResponse.BodyHandlers.ofString())
            if (response.statusCode() != 200) return@withContext null
            val d = JSONObject(response.body()).optJSONObject("draft") ?: return@withContext null
            InvoiceDraftDto(
                orderCode = d.optString("orderCode", ""),
                buyerName = d.optString("buyerName", ""),
                taxCode = d.optString("taxCode", ""),
                buyerEmail = d.optString("buyerEmail", ""),
                itemSummary = d.optString("itemSummary", ""),
                subtotalVnd = d.optLong("subtotalVnd", 0L),
                vatPercent = d.optInt("vatPercent", 10),
                totalVnd = d.optLong("totalVnd", 0L),
                aiNote = d.optString("aiNote", "")
            )
        } catch (_: Exception) {
            null
        }
    }

    suspend fun fetchInvoiceRequests(
        conversationId: String? = null,
        status: String = "ALL"
    ): Pair<Int, List<InvoiceRequestDto>> = withContext(Dispatchers.IO) {
        try {
            val query = buildString {
                append("?status=").append(URLEncoder.encode(status, StandardCharsets.UTF_8))
                if (!conversationId.isNullOrBlank()) {
                    append("&conversationId=").append(URLEncoder.encode(conversationId, StandardCharsets.UTF_8))
                }
            }
            val request = HttpRequest.newBuilder()
                .uri(URI.create("$API_ROOT_URL/invoices$query"))
                .withAuthHeader()
                .timeout(Duration.ofSeconds(4))
                .GET()
                .build()
            val response = client.send(request, HttpResponse.BodyHandlers.ofString())
            if (response.statusCode() != 200) return@withContext 0 to emptyList()
            val json = JSONObject(response.body())
            val pendingCount = json.optInt("pendingCount", 0)
            val arr = json.optJSONArray("items") ?: return@withContext pendingCount to emptyList()
            val list = buildList {
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    add(
                        InvoiceRequestDto(
                            id = o.optString("id", ""),
                            conversationId = o.optString("conversationId", ""),
                            orderCode = o.optString("orderCode", ""),
                            buyerName = o.optString("buyerName", ""),
                            taxCode = o.optString("taxCode", ""),
                            buyerEmail = o.optString("buyerEmail", ""),
                            itemSummary = o.optString("itemSummary", ""),
                            subtotalVnd = o.optLong("subtotalVnd", 0L),
                            vatPercent = o.optInt("vatPercent", 10),
                            vatAmountVnd = o.optLong("vatAmountVnd", 0L),
                            totalVnd = o.optLong("totalVnd", 0L),
                            status = o.optString("status", ""),
                            requestedByName = o.optString("requestedByName", ""),
                            reviewedByName = o.optString("reviewedByName", ""),
                            rejectReason = o.optString("rejectReason", ""),
                            invoiceNumber = o.optString("invoiceNumber", ""),
                            pdfFileName = o.optString("pdfFileName", "")
                        )
                    )
                }
            }
            pendingCount to list
        } catch (_: Exception) {
            0 to emptyList()
        }
    }

    suspend fun createInvoiceRequest(
        conversationId: String,
        orderCode: String,
        buyerName: String,
        taxCode: String,
        buyerEmail: String,
        itemSummary: String,
        subtotalVnd: Long,
        vatPercent: Int
    ): Triple<Boolean, String, String?> = withContext(Dispatchers.IO) {
        try {
            val body = JSONObject()
                .put("conversationId", conversationId)
                .put("orderCode", orderCode)
                .put("buyerName", buyerName)
                .put("taxCode", taxCode)
                .put("buyerEmail", buyerEmail)
                .put("itemSummary", itemSummary)
                .put("subtotalVnd", subtotalVnd)
                .put("vatPercent", vatPercent)
            val request = HttpRequest.newBuilder()
                .uri(URI.create("$API_ROOT_URL/invoices/requests"))
                .header("Content-Type", "application/json")
                .withAuthHeader()
                .timeout(Duration.ofSeconds(5))
                .POST(HttpRequest.BodyPublishers.ofString(body.toString()))
                .build()
            val response = client.send(request, HttpResponse.BodyHandlers.ofString())
            val json = runCatching { JSONObject(response.body()) }.getOrNull()
            if (response.statusCode() == 200) {
                val createdId = json?.optJSONObject("record")?.optString("id", "")?.ifBlank { null }
                Triple(true, json?.optString("message", "Đã gửi yêu cầu hóa đơn.") ?: "Đã gửi yêu cầu hóa đơn.", createdId)
            } else {
                Triple(false, json?.optString("error", "Không thể tạo yêu cầu hóa đơn.") ?: "Lỗi HTTP ${response.statusCode()}", null)
            }
        } catch (e: Exception) {
            Triple(false, "Lỗi kết nối: ${e.message}", null)
        }
    }

    suspend fun approveAndIssueInvoice(requestId: String): Pair<Boolean, String> = withContext(Dispatchers.IO) {
        try {
            val encodedId = URLEncoder.encode(requestId, StandardCharsets.UTF_8)
            val request = HttpRequest.newBuilder()
                .uri(URI.create("$API_ROOT_URL/invoices/$encodedId/issue"))
                .header("Content-Type", "application/json")
                .withAuthHeader()
                .timeout(Duration.ofSeconds(8))
                .POST(HttpRequest.BodyPublishers.ofString("{}"))
                .build()
            val response = client.send(request, HttpResponse.BodyHandlers.ofString())
            val json = runCatching { JSONObject(response.body()) }.getOrNull()
            if (response.statusCode() == 200) {
                true to (json?.optString("message", "Đã xuất hóa đơn PDF thành công.") ?: "Thành công")
            } else {
                false to (json?.optString("error", "Không có quyền xuất hóa đơn (HTTP ${response.statusCode()}).") ?: "Lỗi HTTP ${response.statusCode()}")
            }
        } catch (e: Exception) {
            false to "Lỗi kết nối: ${e.message}"
        }
    }

    suspend fun rejectInvoiceRequest(requestId: String, reason: String = ""): Pair<Boolean, String> = withContext(Dispatchers.IO) {
        try {
            val encodedId = URLEncoder.encode(requestId, StandardCharsets.UTF_8)
            val body = JSONObject().put("reason", reason)
            val request = HttpRequest.newBuilder()
                .uri(URI.create("$API_ROOT_URL/invoices/$encodedId/reject"))
                .header("Content-Type", "application/json")
                .withAuthHeader()
                .timeout(Duration.ofSeconds(5))
                .POST(HttpRequest.BodyPublishers.ofString(body.toString()))
                .build()
            val response = client.send(request, HttpResponse.BodyHandlers.ofString())
            val json = runCatching { JSONObject(response.body()) }.getOrNull()
            if (response.statusCode() == 200) {
                true to "Đã từ chối yêu cầu xuất hóa đơn."
            } else {
                false to (json?.optString("error", "Không thể từ chối yêu cầu.") ?: "Lỗi HTTP ${response.statusCode()}")
            }
        } catch (e: Exception) {
            false to "Lỗi kết nối: ${e.message}"
        }
    }
}
