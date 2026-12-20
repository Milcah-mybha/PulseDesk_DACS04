package com.pulsedesk.server.repository;

import com.pulsedesk.server.config.SqliteDatabaseManager;
import com.pulsedesk.server.model.UserDocument;
import com.pulsedesk.server.model.UserRole;
import org.springframework.stereotype.Repository;

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;

@Repository
public class UserRepository {

    private final SqliteDatabaseManager db;

    public UserRepository(SqliteDatabaseManager db) {
        this.db = db;
    }

    public UserDocument save(UserDocument user) {
        if (user.getId() == null || user.getId().isBlank()) {
            user.setId("usr_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12));
        }
        Instant now = Instant.now();
        if (user.getCreatedAt() == null) user.setCreatedAt(now);
        if (user.getUpdatedAt() == null) user.setUpdatedAt(now);

        return db.withWriteConnection(conn -> {
            String sql = """
                INSERT INTO users (id, email, staff_id, username, full_name, password_hash, role, active, avatar_url, created_at, updated_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                ON CONFLICT(id) DO UPDATE SET
                    email = excluded.email,
                    staff_id = excluded.staff_id,
                    username = excluded.username,
                    full_name = excluded.full_name,
                    password_hash = excluded.password_hash,
                    role = excluded.role,
                    active = excluded.active,
                    avatar_url = excluded.avatar_url,
                    updated_at = excluded.updated_at
            """;
            try (PreparedStatement ps = conn.prepareStatement(sql)) {
                ps.setString(1, user.getId());
                ps.setString(2, user.getEmail());
                ps.setString(3, user.getStaffId());
                ps.setString(4, user.getUsername());
                ps.setString(5, user.getFullName());
                ps.setString(6, user.getPasswordHash());
                ps.setString(7, user.getRole() != null ? user.getRole().name() : UserRole.CUSTOMER.name());
                ps.setInt(8, user.isActive() ? 1 : 0);
                ps.setString(9, user.getAvatarUrl());
                ps.setLong(10, user.getCreatedAt().toEpochMilli());
                ps.setLong(11, user.getUpdatedAt().toEpochMilli());
                ps.executeUpdate();
            }
            return user;
        });
    }

    public Optional<UserDocument> findById(String id) {
        if (id == null || id.isBlank()) return Optional.empty();
        return db.withReadConnection(conn -> {
            try (PreparedStatement ps = conn.prepareStatement("SELECT * FROM users WHERE id = ?")) {
                ps.setString(1, id);
                try (ResultSet rs = ps.executeQuery()) {
                    return rs.next() ? Optional.of(mapRow(rs)) : Optional.empty();
                }
            }
        });
    }

    public Optional<UserDocument> findByEmail(String email) {
        if (email == null || email.isBlank()) return Optional.empty();
        return db.withReadConnection(conn -> {
            try (PreparedStatement ps = conn.prepareStatement("SELECT * FROM users WHERE lower(email) = lower(?) LIMIT 1")) {
                ps.setString(1, email.trim());
                try (ResultSet rs = ps.executeQuery()) {
                    return rs.next() ? Optional.of(mapRow(rs)) : Optional.empty();
                }
            }
        });
    }

    public Optional<UserDocument> findByStaffId(String staffId) {
        if (staffId == null || staffId.isBlank()) return Optional.empty();
        return db.withReadConnection(conn -> {
            try (PreparedStatement ps = conn.prepareStatement("SELECT * FROM users WHERE lower(staff_id) = lower(?) LIMIT 1")) {
                ps.setString(1, staffId.trim());
                try (ResultSet rs = ps.executeQuery()) {
                    return rs.next() ? Optional.of(mapRow(rs)) : Optional.empty();
                }
            }
        });
    }

    public Optional<UserDocument> findByEmailOrStaffId(String email, String staffId) {
        Optional<UserDocument> byEmail = findByEmail(email);
        if (byEmail.isPresent()) return byEmail;
        return findByStaffId(staffId);
    }

    private static String normalizeUsernameLookup(String raw) {
        if (raw == null) return "";
        return raw.trim().replaceFirst("^@+", "").toLowerCase(Locale.ROOT);
    }

    public Optional<UserDocument> findByUsername(String username) {
        String lookup = normalizeUsernameLookup(username);
        if (lookup.isBlank()) return Optional.empty();
        return db.withReadConnection(conn -> {
            try (PreparedStatement ps = conn.prepareStatement("SELECT * FROM users WHERE lower(username) = lower(?) LIMIT 1")) {
                ps.setString(1, lookup);
                try (ResultSet rs = ps.executeQuery()) {
                    return rs.next() ? Optional.of(mapRow(rs)) : Optional.empty();
                }
            }
        });
    }

    public boolean existsByEmail(String email) {
        return findByEmail(email).isPresent();
    }

    public boolean existsByStaffId(String staffId) {
        return findByStaffId(staffId).isPresent();
    }

    public boolean existsByUsername(String username) {
        return findByUsername(username).isPresent();
    }

    public List<UserDocument> findByRoleAndActiveTrue(UserRole role) {
        if (role == null) return List.of();
        return db.withReadConnection(conn -> {
            List<UserDocument> list = new ArrayList<>();
            try (PreparedStatement ps = conn.prepareStatement("SELECT * FROM users WHERE role = ? AND active = 1")) {
                ps.setString(1, role.name());
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) list.add(mapRow(rs));
                }
            }
            return list;
        });
    }

    public List<UserDocument> findAll() {
        return db.withReadConnection(conn -> {
            List<UserDocument> list = new ArrayList<>();
            try (PreparedStatement ps = conn.prepareStatement("SELECT * FROM users ORDER BY created_at ASC");
                 ResultSet rs = ps.executeQuery()) {
                while (rs.next()) list.add(mapRow(rs));
            }
            return list;
        });
    }

    public void deleteById(String id) {
        if (id == null || id.isBlank()) return;
        db.withWriteConnection(conn -> {
            try (PreparedStatement ps = conn.prepareStatement("DELETE FROM users WHERE id = ?")) {
                ps.setString(1, id);
                ps.executeUpdate();
            }
            return null;
        });
    }

    public long deleteByEmailsOrStaffIds(Collection<String> emails, Collection<String> staffIds) {
        if ((emails == null || emails.isEmpty()) && (staffIds == null || staffIds.isEmpty())) return 0L;
        return db.withWriteConnection(conn -> {
            StringBuilder sql = new StringBuilder("DELETE FROM users WHERE 1=0");
            List<String> params = new ArrayList<>();
            if (emails != null) {
                for (String e : emails) {
                    sql.append(" OR lower(email) = lower(?)");
                    params.add(e);
                }
            }
            if (staffIds != null) {
                for (String s : staffIds) {
                    sql.append(" OR lower(staff_id) = lower(?)");
                    params.add(s);
                }
            }
            try (PreparedStatement ps = conn.prepareStatement(sql.toString())) {
                for (int i = 0; i < params.size(); i++) ps.setString(i + 1, params.get(i));
                return (long) ps.executeUpdate();
            }
        });
    }

    private UserDocument mapRow(ResultSet rs) throws SQLException {
        UserDocument u = new UserDocument();
        u.setId(rs.getString("id"));
        u.setEmail(rs.getString("email"));
        u.setStaffId(rs.getString("staff_id"));
        u.setUsername(rs.getString("username"));
        u.setFullName(rs.getString("full_name"));
        u.setPasswordHash(rs.getString("password_hash"));
        String roleStr = rs.getString("role");
        try {
            u.setRole(roleStr != null ? UserRole.valueOf(roleStr) : UserRole.CUSTOMER);
        } catch (IllegalArgumentException ex) {
            u.setRole(UserRole.CUSTOMER);
        }
        u.setActive(rs.getInt("active") != 0);
        u.setAvatarUrl(rs.getString("avatar_url"));
        long created = rs.getLong("created_at");
        if (!rs.wasNull()) u.setCreatedAt(Instant.ofEpochMilli(created));
        long updated = rs.getLong("updated_at");
        if (!rs.wasNull()) u.setUpdatedAt(Instant.ofEpochMilli(updated));
        return u;
    }
}
