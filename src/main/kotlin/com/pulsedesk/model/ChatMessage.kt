package com.pulsedesk.model

enum class MessageSenderType {
    CUSTOMER,
    AGENT,
    SYSTEM
}

data class FileAttachment(
    val fileId: String = "sample_return_receipt",
    val fileName: String,
    val fileSize: String = "2.4 MB",
    val fileSizeBytes: Long = 0L,
    val isVerified: Boolean = true,
    val verificationHash: String = "#ash256207283843639299a",
    val localPath: String? = null
)

data class ChatMessage(
    val id: String,
    val conversationId: String,
    val senderType: MessageSenderType,
    val message: String,
    val timestamp: String,
    val isDelivered: Boolean = true,
    val fileAttachment: FileAttachment? = null,
    val senderName: String = "",
    val senderAvatar: String = ""
)
