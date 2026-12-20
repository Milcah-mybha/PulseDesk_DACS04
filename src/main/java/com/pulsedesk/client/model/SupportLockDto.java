package com.pulsedesk.client.model;

import org.json.JSONObject;

public record SupportLockDto(
        String conversationId,
        String lockState,
        String assignedStaffId,
        String assignedStaffName,
        String assignedRole,
        String shiftCode,
        long lockVersion,
        long updatedAt
) {
    public static SupportLockDto waiting(String conversationId) {
        return new SupportLockDto(conversationId, "WAITING", "", "", "", "", 0L, 0L);
    }

    public static SupportLockDto fromJson(JSONObject obj) {
        if (obj == null) return waiting("");
        return new SupportLockDto(
                obj.optString("conversationId", ""),
                obj.optString("state", obj.optString("lockState", "WAITING")).toUpperCase(),
                obj.optString("assignedUserId", obj.optString("assignedStaffId", "")),
                obj.optString("assignedInternalName", obj.optString("assignedStaffName", "")),
                obj.optString("assignedRole", ""),
                obj.optString("assignedShiftCode", obj.optString("shiftCode", "")),
                obj.optLong("lockVersion", 0L),
                obj.optLong("updatedAtMs", obj.optLong("updatedAt", 0L))
        );
    }

    public String stateLabelVi() {
        return switch (lockState == null ? "" : lockState.toUpperCase()) {
            case "ASSIGNED" -> "Đang xử lý";
            case "RESOLVED" -> "Đã xử lý";
            default -> "Chờ tiếp nhận";
        };
    }
}
