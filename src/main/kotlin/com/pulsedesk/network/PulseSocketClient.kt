package com.pulsedesk.network

import com.pulsedesk.model.*
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.PrintWriter
import java.net.InetSocketAddress
import java.net.Socket
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * TCP Socket Client thời gian thực kết nối tới PulseTcpSocketServer (Port 8888).
 * Hỗ trợ tương tác đa người dùng thực tế: Chat 1-1, Chat Nhóm, Chia sẻ tệp SHA-256 và Đồng bộ Nhóm.
 */
class PulseSocketClient(
    private val onMessageReceived: (ChatMessage) -> Unit,
    private val onConnectionStatusChanged: (Boolean) -> Unit,
    private val onGroupSynced: (Conversation) -> Unit = {},
    private val onConversationLockChanged: (ConversationLockStateDto) -> Unit = {},
    private val onShiftStateChanged: (AgentShiftStateDto) -> Unit = {},
    private val onLockViolation: (SupportLockViolationEvent) -> Unit = {},
    private val onModerationBlocked: (String, String) -> Unit = { _, _ -> },
    private val onSpamBlocked: (String, String) -> Unit = { _, _ -> },
    private val onSpamStatusUpdated: (String, Boolean, String) -> Unit = { _, _, _ -> }
) {
    private var socket: Socket? = null
    private var writer: PrintWriter? = null
    private var reader: BufferedReader? = null
    private var clientJob: Job? = null
    private val clientScope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private val writeMutex = Mutex()
    @Volatile
    private var shouldReconnect: Boolean = false

    private val ignoredControlTypes = setOf(
        "SYSTEM",
        "PUBLIC_KEY_RESPONSE",
        "SESSION_KEY_ACK",
        "KEY_EXCHANGE_ERROR",
        "NONCE_CHALLENGE",
        "AUTH_RESPONSE",
        "AUTH_TOKEN_OK",
        "AUTH_ERROR",
        "AI_SUGGESTION",
        "AI_RESPONSE",
        "FILE_SUCCESS",
        "FILE_ERROR",
        "RATE_LIMIT_EXCEEDED",
        "SECURITY_ERROR"
    )

    var isConnected: Boolean = false
        private set

    fun connect(host: String = "127.0.0.1", port: Int = 8888) {
        disconnect()
        shouldReconnect = true
        clientJob = clientScope.launch {
            while (isActive && shouldReconnect) {
                try {
                    val s = Socket()
                    s.tcpNoDelay = true
                    s.keepAlive = true
                    s.connect(InetSocketAddress(host, port), 3000)
                    socket = s
                    writer = PrintWriter(s.getOutputStream(), true)
                    reader = BufferedReader(InputStreamReader(s.getInputStream()))
                    val token = PulseAuthApiClient.currentAuthToken?.trim()
                    if (!token.isNullOrEmpty()) {
                        writer?.println(
                            JSONObject()
                                .put("action", "AUTH_TOKEN")
                                .put("token", token)
                                .toString()
                        )
                    }
                    isConnected = true
                    withContext(Dispatchers.Main) { onConnectionStatusChanged(true) }

                    var line: String?
                    while (isActive && isConnected && shouldReconnect) {
                        line = reader?.readLine() ?: break
                        if (line.isBlank()) continue
                        handleServerLine(line)
                    }
                } catch (_: Exception) {
                    // Mất kết nối hoặc server chưa bật -> tự động thử kết nối lại
                } finally {
                    disconnectInternal()
                }
                if (isActive && shouldReconnect) {
                    delay(2500L)
                }
            }
        }
    }

    private suspend fun handleServerLine(line: String) {
        try {
            val json = JSONObject(line)
            val packetType = json.optString("type", "").uppercase()

            // Lọc bỏ các gói tin bắt tay / điều khiển hệ thống để không hiển thị nhầm vào lịch sử chat
            if (packetType in ignoredControlTypes || packetType == "FILE_ATTACHMENT") {
                return
            }

            when (packetType) {
                "CONVERSATION_STATE_CHANGED" -> {
                    val lockObj = json.optJSONObject("lock") ?: json
                    val lockDto = ConversationLockStateDto.fromJson(lockObj)
                    if (lockDto.conversationId.isNotBlank()) {
                        withContext(Dispatchers.Main) { onConversationLockChanged(lockDto) }
                    }
                    return
                }
                "SHIFT_STATE_CHANGED" -> {
                    val agentObj = json.optJSONObject("agent") ?: json
                    val agentDto = AgentShiftStateDto.fromJson(agentObj)
                    if (agentDto.userId.isNotBlank()) {
                        withContext(Dispatchers.Main) { onShiftStateChanged(agentDto) }
                    }
                    return
                }
                "CONVERSATION_LOCKED_BY_OTHER" -> {
                    val lockObj = json.optJSONObject("lock")
                    val lockDto = lockObj?.let { ConversationLockStateDto.fromJson(it) }
                    val violation = SupportLockViolationEvent(
                        conversationId = json.optString("conversationId", ""),
                        code = json.optString("code", "CONVERSATION_LOCKED_BY_OTHER"),
                        message = json.optString("message", json.optString("error", "Hội thoại đang được tư vấn viên khác xử lý.")),
                        lock = lockDto
                    )
                    withContext(Dispatchers.Main) {
                        if (lockDto != null && lockDto.conversationId.isNotBlank()) {
                            onConversationLockChanged(lockDto)
                        }
                        onLockViolation(violation)
                    }
                    return
                }
                "MESSAGE_MODERATION_BLOCKED" -> {
                    val convId = json.optString("conversationId", "")
                    val message = json.optString(
                        "message",
                        json.optString("error", "Tin nhắn bị chặn do phát hiện ngôn từ thiếu chuẩn mực CSKH.")
                    )
                    withContext(Dispatchers.Main) {
                        onModerationBlocked(convId, message)
                    }
                    return
                }
                "SPAM_BLOCKED" -> {
                    val convId = json.optString("conversationId", "")
                    val message = json.optString(
                        "message",
                        json.optString("error", "Tin nhắn bị chặn do hệ thống phát hiện hành vi Spam.")
                    )
                    withContext(Dispatchers.Main) {
                        onSpamBlocked(convId, message)
                    }
                    return
                }
                "SPAM_STATUS_UPDATE" -> {
                    val convId = json.optString("conversationId", "")
                    val isSpam = json.optBoolean("spam", false)
                    val reason = json.optString("reason", "")
                    if (convId.isNotBlank()) {
                        withContext(Dispatchers.Main) {
                            onSpamStatusUpdated(convId, isSpam, reason)
                        }
                    }
                    return
                }
            }

            if (packetType == "GROUP_SYNC") {
                val membersList = mutableListOf<String>()
                val arr = json.optJSONArray("members")
                if (arr != null) {
                    for (i in 0 until arr.length()) {
                        membersList.add(arr.optString(i))
                    }
                }
                val syncedGroup = Conversation(
                    id = json.optString("id", "grp_${System.currentTimeMillis()}"),
                    customerName = json.optString("customerName", "Nhóm mới"),
                    avatarInitials = "👥",
                    avatarColorIndex = 2,
                    topic = json.optString("topic", "Thảo luận nội bộ"),
                    lastMessage = "Nhóm được đồng bộ từ ${json.optString("senderName", "Thành viên")}",
                    timestamp = SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date()),
                    isOnline = true,
                    isGroup = true,
                    groupCode = json.optString("groupCode", ""),
                    memberCount = json.optInt("memberCount", membersList.size.coerceAtLeast(2)),
                    members = membersList
                )
                withContext(Dispatchers.Main) {
                    onGroupSynced(syncedGroup)
                }
                return
            }

            val convId = json.optString("conversationId", "conv_2")
            val senderName = json.optString("senderName", "").trim()
            val senderAvatar = json.optString("senderAvatar", "").trim()
            val rawText = json.optString("message", "")
            val attJson = json.optJSONObject("attachment")

            val parsedAttachment = if (attJson != null) {
                FileAttachment(
                    fileId = attJson.optString("fileId", "sample_return_receipt"),
                    fileName = attJson.optString("fileName", "document.pdf"),
                    fileSize = attJson.optString("fileSize", "1.0 MB"),
                    fileSizeBytes = attJson.optLong("fileSizeBytes", 0L),
                    isVerified = attJson.optBoolean("isVerified", true),
                    verificationHash = attJson.optString("verificationHash", ""),
                    localPath = attJson.optString("localPath", "").takeIf { it.isNotBlank() }
                )
            } else null

            val time = SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date())
            val msg = ChatMessage(
                id = json.optString("id", "sock_${System.currentTimeMillis()}"),
                conversationId = convId,
                senderType = when (json.optString("sender").trim().uppercase()) {
                    "SYSTEM" -> MessageSenderType.SYSTEM
                    "AGENT", "STAFF", "ADMIN" -> MessageSenderType.AGENT
                    else -> MessageSenderType.CUSTOMER
                },
                message = rawText,
                timestamp = time,
                fileAttachment = parsedAttachment,
                senderName = senderName,
                senderAvatar = senderAvatar
            )
            withContext(Dispatchers.Main) {
                onMessageReceived(msg)
            }
        } catch (_: Exception) {
            // Bỏ qua frame JSON không hợp lệ
        }
    }

    fun sendMessage(
        conversationId: String,
        sender: MessageSenderType,
        text: String,
        senderId: String = "staff_local",
        senderName: String = "Nhân viên CSKH",
        senderAvatar: String = "",
        attachment: FileAttachment? = null,
        messageId: String = "msg_${System.currentTimeMillis()}",
        shiftCode: String = "CA_SANG",
        role: String = ""
    ): Boolean {
        return sendRawJsonPacket(
            JSONObject().apply {
                put("action", if (isSupportConversation(conversationId)) "CHAT_SEND" else "MESSAGE")
                put("id", messageId)
                put("conversationId", conversationId)
                put("sender", sender.name)
                put("senderId", senderId)
                put("senderName", senderName)
                put("senderAvatar", senderAvatar)
                put("shiftCode", shiftCode)
                if (role.isNotBlank()) put("role", role)
                put("message", text)
                put("timestamp", System.currentTimeMillis())
                if (attachment != null) {
                    put(
                        "attachment",
                        JSONObject().apply {
                            put("fileId", attachment.fileId)
                            put("fileName", attachment.fileName)
                            put("fileSize", attachment.fileSize)
                            put("fileSizeBytes", attachment.fileSizeBytes)
                            put("verificationHash", attachment.verificationHash)
                            put("isVerified", attachment.isVerified)
                            put("localPath", attachment.localPath ?: "")
                        }
                    )
                }
            }
        )
    }

    fun sendShiftStatus(
        userId: String,
        internalName: String,
        role: String,
        shiftCode: String,
        shiftStatus: ShiftStatus
    ): Boolean {
        return sendRawJsonPacket(
            JSONObject().apply {
                put("action", "SET_SHIFT_STATUS")
                put("userId", userId)
                put("internalName", internalName)
                put("role", role)
                put("shiftCode", shiftCode)
                put("shiftStatus", shiftStatus.name)
            }
        )
    }

    private fun sendRawJsonPacket(json: JSONObject): Boolean {
        val currentWriter = writer
        if (!isConnected || currentWriter == null) return false
        clientScope.launch {
            writeMutex.withLock {
                try {
                    val activeWriter = writer ?: return@withLock
                    activeWriter.println(json.toString())
                } catch (_: Exception) {
                    // Xử lý an toàn khi mất kết nối lúc gửi
                }
            }
        }
        return true
    }

    fun sendGroupSync(group: Conversation, senderId: String, senderName: String) {
        clientScope.launch {
            if (!isConnected || writer == null) return@launch
            writeMutex.withLock {
                try {
                    val json = JSONObject().apply {
                        put("action", "GROUP_SYNC")
                        put("id", group.id)
                        put("customerName", group.customerName)
                        put("topic", group.topic)
                        put("groupCode", group.groupCode)
                        put("memberCount", group.memberCount)
                        put("members", JSONArray(group.members))
                        put("senderId", senderId)
                        put("senderName", senderName)
                    }
                    writer?.println(json.toString())
                } catch (_: Exception) {}
            }
        }
    }

    fun disconnect() {
        shouldReconnect = false
        isConnected = false
        clientJob?.cancel()
        clientJob = null
        disconnectInternal()
    }

    private fun disconnectInternal() {
        isConnected = false
        try {
            socket?.close()
        } catch (_: Exception) {}

        CoroutineScope(Dispatchers.IO).launch {
            try {
                writer?.close()
                reader?.close()
            } catch (_: Exception) {}
        }

        CoroutineScope(Dispatchers.Main).launch {
            onConnectionStatusChanged(false)
        }
    }
}
