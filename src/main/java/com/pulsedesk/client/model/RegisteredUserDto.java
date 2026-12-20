package com.pulsedesk.client.model;

import java.util.Locale;

public record RegisteredUserDto(
        String id,
        String email,
        String staffId,
        String username,
        String fullName,
        String role,
        String roleTitle
) {
    public RegisteredUserDto(
            String id,
            String email,
            String staffId,
            String fullName,
            String role,
            String roleTitle
    ) {
        this(id, email, staffId, "", fullName, role, roleTitle);
    }

    public String normalizedRole() {
        return role == null ? "" : role.trim().toUpperCase();
    }

    public String bestDisplayName() {
        if (fullName != null && !fullName.isBlank()) return fullName.trim();
        if (username != null && !username.isBlank()) return "@" + username.trim();
        if (staffId != null && !staffId.isBlank()) return staffId.trim();
        return email == null ? id : email;
    }

    public String displayHandle() {
        if (username == null || username.isBlank()) return "";
        String clean = username.trim().replaceFirst("^@+", "");
        return clean.isEmpty() ? "" : "@" + clean;
    }

    public boolean matchesQuery(String rawQuery) {
        if (rawQuery == null || rawQuery.isBlank()) return true;
        String needle = rawQuery.trim().replaceFirst("^@+", "").toLowerCase(Locale.ROOT);
        if (needle.isEmpty()) return true;
        return containsIgnoreCase(username, needle)
                || containsIgnoreCase(fullName, needle)
                || containsIgnoreCase(email, needle)
                || containsIgnoreCase(staffId, needle);
    }

    private static boolean containsIgnoreCase(String value, String lowerNeedle) {
        return value != null && value.toLowerCase(Locale.ROOT).contains(lowerNeedle);
    }

    public String serverUserId() {
        if (email != null && !email.isBlank()) return email.trim();
        if (staffId != null && !staffId.isBlank()) return staffId.trim();
        return id == null ? "" : id.trim();
    }

    public String canonicalKey() {
        if (email != null && !email.isBlank()) {
            return UserSession.normalizeAccountKey(email);
        }
        if (staffId != null && !staffId.isBlank()) {
            return UserSession.normalizeAccountKey(staffId);
        }
        return id == null ? "" : UserSession.normalizeAccountKey(id);
    }
}
