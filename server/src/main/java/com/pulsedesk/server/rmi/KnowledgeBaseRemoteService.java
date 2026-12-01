package com.pulsedesk.server.rmi;

import java.rmi.Remote;
import java.rmi.RemoteException;
import java.util.List;

/**
 * Java RMI Remote Interface cho Dịch vụ Kho tri thức & AI RAG:
 * - Truy vấn ngữ cảnh phù hợp cho RAG pipeline.
 * - Đồng bộ và cập nhật tài liệu tri thức vào MongoDB Atlas.
 */
public interface KnowledgeBaseRemoteService extends Remote {

    /**
     * Truy vấn danh sách tài liệu ngữ cảnh phù hợp nhất cho câu hỏi RAG.
     */
    List<KnowledgeEntryDto> queryContextForRag(String sessionToken, String query, int topK) throws RemoteException;

    /**
     * Thêm mới hoặc cập nhật một mục tri thức vào cơ sở dữ liệu.
     */
    boolean syncKnowledgeItem(String sessionToken, KnowledgeEntryDto item) throws RemoteException;
}
