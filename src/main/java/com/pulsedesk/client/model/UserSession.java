package com.pulsedesk.client.model;

import java.util.Locale;

public record UserSession(
        String id,
        String email,
        String staffId,
        String fullName,
        String role,
        String roleTitle,
        String token,
        String shiftStatus,
        String shiftCode,
        String username
) {
    public UserSession(
            String id,
            String email,
            String staffId,
            String fullName,
            String role,
            String roleTitle,
            String token,
            String shiftStatus,
            String shiftCode
    ) {
        this(id, email, staffId, fullName, role, roleTitle, token, shiftStatus, shiftCode, "");
    }

    public String displayHandle() {
        if (username == null || username.isBlank()) return "";
        String clean = username.trim().replaceFirst("^@+", "");
        return clean.isEmpty() ? "" : "@" + clean;
    }
    public boolean isAdmin() {
        return "ADMIN".equalsIgnoreCase(role);
    }

    public boolean isStaff() {
        return "STAFF".equalsIgnoreCase(role);
    }

    public boolean isStaffOrAdmin() {
        return isAdmin() || isStaff();
    }

    public boolean isCustomer() {
        return !isStaffOrAdmin();
    }

    public static String normalizeAccountKey(String value) {
        if (value == null || value.isBlank()) {
            return "user";
        }
        String clean = value.trim()
                .toLowerCase(Locale.ROOT)
                .replaceAll("[^a-z0-9_-]", "_")
                .replaceAll("_+", "_")
                .replaceAll("^_+|_+$", "");
        return clean.isBlank() ? "user" : clean;
    }

    public String canonicalKey() {
        if (email != null && !email.isBlank()) {
            return normalizeAccountKey(email);
        }
        if (staffId != null && !staffId.isBlank()) {
            return normalizeAccountKey(staffId);
        }
        return normalizeAccountKey(id);
    }

    public String serverUserId() {
        if (email != null && !email.isBlank()) return email.trim();
        if (staffId != null && !staffId.isBlank()) return staffId.trim();
        return id == null ? "" : id.trim();
    }

    public boolean matchesUserId(String candidate) {
        if (candidate == null || candidate.isBlank()) return false;
        String clean = candidate.trim();
        String stripped = clean.replaceFirst("^@+", "");
        if (email != null && !email.isBlank() && email.trim().equalsIgnoreCase(clean)) return true;
        if (username != null && !username.isBlank() && username.trim().equalsIgnoreCase(stripped)) return true;
        if (staffId != null && !staffId.isBlank() && staffId.trim().equalsIgnoreCase(clean)) return true;
        if (id != null && !id.isBlank() && id.trim().equalsIgnoreCase(clean)) return true;
        String myKey = canonicalKey();
        if (myKey.equalsIgnoreCase(clean)) return true;
        String candNorm = normalizeAccountKey(clean);
        if (myKey.equals(candNorm)) return true;
        if (username != null && !username.isBlank() && normalizeAccountKey(username).equals(normalizeAccountKey(stripped))) return true;
        if (staffId != null && !staffId.isBlank() && normalizeAccountKey(staffId).equals(candNorm)) return true;
        if (id != null && !id.isBlank() && normalizeAccountKey(id).equals(candNorm)) return true;
        return false;
    }

    public String bestDisplayName() {
        if (fullName != null && !fullName.isBlank()) return fullName.trim();
        if (username != null && !username.isBlank()) return "@" + username.trim();
        if (staffId != null && !staffId.isBlank()) return staffId.trim();
        return email == null ? "Người dùng" : email;
    }

    public String roleLabelVi() {
        if (isAdmin()) return "Quản trị viên";
        if (isStaff()) return "Nhân viên CSKH";
        return "Khách hàng";
    }

    public UserSession withShift(String newShiftStatus, String newShiftCode) {
        return new UserSession(id, email, staffId, fullName, role, roleTitle, token, newShiftStatus, newShiftCode, username);
    }

    public UserSession withProfile(String newFullName, String newUsername) {
        return new UserSession(id, email, staffId, newFullName, role, roleTitle, token, shiftStatus, shiftCode, newUsername);
    }
}
