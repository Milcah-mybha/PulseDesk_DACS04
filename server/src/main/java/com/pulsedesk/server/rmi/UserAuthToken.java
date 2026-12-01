package com.pulsedesk.server.rmi;

import java.io.Serializable;
import java.time.Instant;

/**
 * DTO Token chứng thực phiên làm việc trả về qua Java RMI.
 */
public record UserAuthToken(
        String token,
        String userId,
        String email,
        String fullName,
        String role,
        Instant expiresAt
) implements Serializable {
    private static final long serialVersionUID = 1L;
}
