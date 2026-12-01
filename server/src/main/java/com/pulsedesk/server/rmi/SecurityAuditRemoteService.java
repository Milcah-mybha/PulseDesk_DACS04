package com.pulsedesk.server.rmi;

import java.rmi.Remote;
import java.rmi.RemoteException;

/**
 * Java RMI Remote Interface cho Dịch vụ Ghi nhật ký An ninh & Kiểm toán bảo mật (Security Audit Service).
 */
public interface SecurityAuditRemoteService extends Remote {

    /**
     * Ghi nhật ký sự kiện bảo mật (đăng nhập thành công/thất bại, truy cập tài liệu AI, gửi file,...).
     */
    void logSecurityAudit(String sessionToken, String eventType, String targetUserId, String ipAddress, String detail, boolean success) throws RemoteException;
}
