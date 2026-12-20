package com.pulsedesk.client.model;

public record RegisteredUserDto(
        String id,
        String email,
        String staffId,
        String fullName,
        String role,
        String roleTitle
) {
    public String normalizedRole() {
        return role == null ? "" : role.trim().toUpperCase();
    }

    public String bestDisplayName() {
        if (fullName != null && !fullName.isBlank()) return fullName.trim();
        if (staffId != null && !staffId.isBlank()) return staffId.trim();
        return email == null ? id : email;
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
        return id == null ? "" : id.trim().toLowerCase().replaceAll("[^a-z0-9._-]", "_");
    }
}
