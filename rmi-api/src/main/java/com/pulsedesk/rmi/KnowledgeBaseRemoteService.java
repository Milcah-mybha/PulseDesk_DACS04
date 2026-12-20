package com.pulsedesk.rmi;

import java.rmi.Remote;
import java.rmi.RemoteException;
import java.util.List;

/**
 * Java RMI Remote Interface cho Dịch vụ Kho tri thức & AI RAG (SQLite Server):
 * - Truy vấn ngữ cảnh phù hợp cho RAG pipeline theo vai trò
 * - Đồng bộ và cập nhật tài liệu tri thức vào SQLite Server
 * - Đếm tổng số tài liệu khả dụng theo quyền truy cập
 */
public interface KnowledgeBaseRemoteService extends Remote {

    List<KnowledgeEntryDto> queryContextForRag(String sessionToken, String query, int topK) throws RemoteException;

    boolean syncKnowledgeItem(String sessionToken, KnowledgeEntryDto item) throws RemoteException;

    int countAvailableDocs(String sessionToken) throws RemoteException;
}
