package com.pulsedesk.client.model;

public record UserSession(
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

    public String canonicalKey() {
        if (email != null && !email.isBlank()) {
            String base = email.trim().toLowerCase();
            int at = base.indexOf('@');
            if (at > 0) base = base.substring(0, at);
            return base.replaceAll("[^a-z0-9._-]", "_");
        }
        if (staffId != null && !staffId.isBlank()) {
            return staffId.trim().toLowerCase().replaceAll("[^a-z0-9._-]", "_");
        }
        return (id == null ? "user" : id.trim().toLowerCase().replaceAll("[^a-z0-9._-]", "_"));
    }

    public String bestDisplayName() {
        if (fullName != null && !fullName.isBlank()) return fullName.trim();
        if (staffId != null && !staffId.isBlank()) return staffId.trim();
        return email == null ? "Người dùng" : email;
    }

    public String roleLabelVi() {
        if (isAdmin()) return "Quản trị viên";
        if (isStaff()) return "Nhân viên CSKH";
        return "Khách hàng";
    }

    public UserSession withShift(String newShiftStatus, String newShiftCode) {
        return new UserSession(id, email, staffId, fullName, role, roleTitle, token, newShiftStatus, newShiftCode);
    }
}
