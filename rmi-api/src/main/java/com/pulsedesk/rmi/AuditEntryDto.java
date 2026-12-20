package com.pulsedesk.rmi;

import java.io.Serializable;
import java.time.Instant;

/**
 * DTO bản ghi nhật ký kiểm toán an ninh truyền qua Java RMI.
 */
public record AuditEntryDto(
        Instant timestamp,
        String eventType,
        String actor,
        String targetUserId,
        String ipAddress,
        boolean success,
        String detail
) implements Serializable {
    private static final long serialVersionUID = 1L;
}
