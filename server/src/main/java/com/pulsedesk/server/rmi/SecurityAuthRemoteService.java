package com.pulsedesk.server.rmi;

import java.rmi.Remote;
import java.rmi.RemoteException;

/**
 * Java RMI Remote Interface cho Dịch vụ Bảo mật & Xác thực từ xa (Security & Authentication Service):
 * - Hỗ trợ cấp phát Nonce chống Replay.
 * - Xác thực định danh và cấp Token phiên bảo mật.
 * - Kiểm tra quyền hạn theo vai trò (Role-Based Access Control).
 */
public interface SecurityAuthRemoteService extends Remote {

    /**
     * Yêu cầu cấp Nonce ngẫu nhiên cho một định danh (email/staffId) trước khi đăng nhập.
     */
    String requestLoginNonce(String identifier) throws RemoteException;

    /**
     * Xác thực thông tin đăng nhập kèm Nonce đã được cấp.
     */
    UserAuthToken authenticateWithNonce(String identifier, String nonce, String password) throws RemoteException;

    /**
     * Kiểm tra tính hợp lệ của Session Token và phân quyền vai trò.
     */
    boolean verifySession(String sessionToken, String requiredRole) throws RemoteException;
}
