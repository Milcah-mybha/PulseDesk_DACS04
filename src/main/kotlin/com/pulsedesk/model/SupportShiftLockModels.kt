package com.pulsedesk.model

import org.json.JSONObject

const val CUSTOMER_FACING_SUPPORT_NAME = "Nhân viên tư vấn khách hàng"

enum class ShiftStatus(val label: String, val badgeIcon: String) {
    ON_DUTY("Đang trực ca", "🟢"),
    BREAK("Tạm nghỉ", "🟡"),
    OFF_DUTY("Ngoài ca", "⚪");

    companion object {
        fun fromString(raw: String?): ShiftStatus {
            return entries.firstOrNull { it.name.equals(raw?.trim(), ignoreCase = true) } ?: OFF_DUTY
        }
    }
}

enum class ShiftCode(val code: String, val label: String) {
    CA_SANG("CA_SANG", "Ca sáng (08:00 - 12:00)"),
    CA_CHIEU("CA_CHIEU", "Ca chiều (13:30 - 17:30)"),
    CA_TOI("CA_TOI", "Ca tối (18:00 - 22:00)");

    companion object {
        fun fromCode(raw: String?): ShiftCode {
            return entries.firstOrNull { it.code.equals(raw?.trim(), ignoreCase = true) } ?: CA_SANG
        }
    }
}

enum class TicketLockState(val label: String) {
    WAITING("Chờ tiếp nhận"),
    ASSIGNED("Đang xử lý"),
    RESOLVED("Đã xử lý");

    companion object {
        fun fromString(raw: String?): TicketLockState {
            return entries.firstOrNull { it.name.equals(raw?.trim(), ignoreCase = true) } ?: WAITING
        }
    }
}

data class AgentShiftStateDto(
    val userId: String,
    val internalName: String,
    val role: String,
    val shiftCode: String,
    val shiftStatus: ShiftStatus,
    val online: Boolean,
    val lastHeartbeatMs: Long = 0L
) {
    companion object {
        fun fromJson(json: JSONObject): AgentShiftStateDto {
            return AgentShiftStateDto(
                userId = json.optString("userId", ""),
                internalName = json.optString("internalName", ""),
                role = json.optString("role", "STAFF"),
                shiftCode = json.optString("shiftCode", "CA_SANG"),
                shiftStatus = ShiftStatus.fromString(json.optString("shiftStatus", "OFF_DUTY")),
                online = json.optBoolean("online", false),
                lastHeartbeatMs = json.optLong("lastHeartbeatMs", 0L)
            )
        }
    }
}

data class ConversationLockStateDto(
    val conversationId: String,
    val state: TicketLockState,
    val assignedUserId: String = "",
    val assignedInternalName: String = "",
    val assignedRole: String = "",
    val assignedShiftCode: String = "",
    val updatedAtMs: Long = 0L,
    val lockVersion: Long = 0L
) {
    companion object {
        fun waiting(conversationId: String): ConversationLockStateDto =
            ConversationLockStateDto(conversationId = conversationId, state = TicketLockState.WAITING)

        fun fromJson(json: JSONObject): ConversationLockStateDto {
            return ConversationLockStateDto(
                conversationId = json.optString("conversationId", ""),
                state = TicketLockState.fromString(json.optString("state", "WAITING")),
                assignedUserId = json.optString("assignedUserId", ""),
                assignedInternalName = json.optString("assignedInternalName", ""),
                assignedRole = json.optString("assignedRole", ""),
                assignedShiftCode = json.optString("assignedShiftCode", ""),
                updatedAtMs = json.optLong("updatedAtMs", 0L),
                lockVersion = json.optLong("lockVersion", 0L)
            )
        }
    }
}

data class SupportLockViolationEvent(
    val conversationId: String,
    val code: String,
    val message: String,
    val lock: ConversationLockStateDto? = null
)

data class SupportSystemSnapshot(
    val agents: List<AgentShiftStateDto> = emptyList(),
    val locks: List<ConversationLockStateDto> = emptyList()
)

data class SupportActionResponse(
    val success: Boolean,
    val code: String = "",
    val message: String = "",
    val lock: ConversationLockStateDto? = null
)

fun buildCustomerSupportConversationId(customerCanonicalKey: String): String {
    val clean = customerCanonicalKey.trim().lowercase()
    return "support_$clean"
}

fun isSupportConversation(conversationId: String?): Boolean {
    return conversationId != null && conversationId.startsWith("support_")
}
