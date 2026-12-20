package com.pulsedesk.rmi;

import java.rmi.Remote;
import java.rmi.RemoteException;
import java.util.List;

/**
 * Java RMI Remote Interface cho Dịch vụ Ghi & Tra cứu Nhật ký Kiểm toán An ninh.
 */
public interface SecurityAuditRemoteService extends Remote {

    void logSecurityAudit(String sessionToken, String eventType, String targetUserId, String ipAddress, String detail, boolean success) throws RemoteException;

    List<AuditEntryDto> getRecentAudits(String sessionToken, int limit) throws RemoteException;
}
