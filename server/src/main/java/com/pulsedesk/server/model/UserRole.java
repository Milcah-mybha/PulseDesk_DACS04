package com.pulsedesk.server.model;

import java.util.Locale;
import java.util.Optional;

/**
 * Các vai trò người dùng trong hệ thống PulseDesk.
 */
public enum UserRole {
    CUSTOMER("Khách hàng"),
    STAFF("Nhân viên tư vấn CSKH"),
    ADMIN("Quản trị viên hệ thống");

    private final String description;

    UserRole(String description) {
        this.description = description;
    }

    public String getDescription() {
        return description;
    }

    public String getStaffIdPrefix() {
        return switch (this) {
            case ADMIN -> "admin_";
            case STAFF -> "staff_";
            case CUSTOMER -> "user_";
        };
    }

    public static Optional<UserRole> parseRole(String raw) {
        if (raw == null || raw.isBlank()) {
            return Optional.empty();
        }
        String upper = raw.trim().toUpperCase(Locale.ROOT);
        for (UserRole role : values()) {
            if (role.name().equals(upper)) {
                return Optional.of(role);
            }
        }
        if (upper.contains("ADMIN") || upper.contains("QUẢN TRỊ")) {
            return Optional.of(ADMIN);
        }
        if (upper.contains("STAFF") || upper.contains("NHÂN VIÊN")) {
            return Optional.of(STAFF);
        }
        if (upper.contains("CUSTOMER") || upper.contains("KHÁCH")) {
            return Optional.of(CUSTOMER);
        }
        return Optional.empty();
    }

    /**
     * Kiểm tra tài khoản đăng nhập có khớp với vai trò cổng đăng nhập đang chọn hay không.
     * Trả về null nếu hợp lệ hoặc chưa truyền expectedRole; trả về thông báo lỗi tiếng Việt nếu sai vai trò.
     */
    public static String validateExpectedRole(UserRole actualRole, String userEmail, String expectedRoleRaw) {
        if (expectedRoleRaw == null || expectedRoleRaw.isBlank()) {
            return null;
        }
        Optional<UserRole> expected = parseRole(expectedRoleRaw);
        if (expected.isPresent() && expected.get() == actualRole) {
            return null;
        }
        String actualLabel = actualRole != null ? actualRole.getDescription() : "UNKNOWN";
        String expectedLabel = expected.isPresent() ? expected.get().getDescription() : expectedRoleRaw.trim();
        String accountLabel = userEmail != null && !userEmail.isBlank() ? userEmail : "tài khoản";
        return "Sai phân quyền! Tài khoản '" + accountLabel + "' thuộc vai trò [" + actualLabel
                + "], không được phép đăng nhập ở cổng [" + expectedLabel + "]!";
    }
}
