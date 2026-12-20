package com.pulsedesk.server.model;

import java.util.Locale;
import java.util.Optional;

/**
 * Vai trò người dùng trong hệ thống PulseDesk.
 * Hệ thống đã hủy phân quyền cấp hệ thống: mọi tài khoản đều là USER ("Người dùng").
 * Các hằng số cũ (CUSTOMER, STAFF, ADMIN) chỉ giữ tạm để tương thích mã kiểm thử cũ.
 */
public enum UserRole {
    USER("Người dùng"),
    CUSTOMER("Người dùng"),
    STAFF("Người dùng"),
    ADMIN("Người dùng");

    private final String description;

    UserRole(String description) {
        this.description = description;
    }

    public String getDescription() {
        return description;
    }

    public String getStaffIdPrefix() {
        return "user_";
    }

    public static Optional<UserRole> parseRole(String raw) {
        if (raw == null || raw.isBlank()) {
            return Optional.empty();
        }
        String upper = raw.trim().toUpperCase(Locale.ROOT);
        if ("USER".equals(upper) || upper.contains("NGƯỜI DÙNG")
                || upper.contains("ADMIN") || upper.contains("QUẢN TRỊ")
                || upper.contains("STAFF") || upper.contains("NHÂN VIÊN")
                || upper.contains("CUSTOMER") || upper.contains("KHÁCH")) {
            return Optional.of(USER);
        }
        return Optional.empty();
    }

    /**
     * Đã hủy phân quyền hệ thống: không chặn đăng nhập theo expectedRole.
     */
    public static String validateExpectedRole(UserRole actualRole, String userEmail, String expectedRoleRaw) {
        return null;
    }
}
