package com.pulsedesk.rmi;

import java.rmi.Remote;
import java.rmi.RemoteException;

/**
 * Java RMI Remote Interface cho Dịch vụ Bảo mật & Xác thực từ xa:
 * - Cấp phát Nonce chống Replay Attack (AP 3.1 / AP 4.0)
 * - Xác thực định danh với BCrypt và cấp Token phiên làm việc
 * - Kiểm tra hợp lệ phiên và phân quyền vai trò RBAC
 */
public interface SecurityAuthRemoteService extends Remote {

    String requestLoginNonce(String identifier) throws RemoteException;

    UserAuthToken authenticateWithNonce(String identifier, String nonce, String password) throws RemoteException;

    boolean verifySession(String sessionToken, String requiredRole) throws RemoteException;

    String ping() throws RemoteException;
}
