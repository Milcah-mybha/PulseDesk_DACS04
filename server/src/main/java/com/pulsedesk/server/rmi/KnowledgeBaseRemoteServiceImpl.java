package com.pulsedesk.server.rmi;

import com.pulsedesk.server.model.KnowledgeBaseDocument;
import com.pulsedesk.server.repository.KnowledgeBaseRepository;
import com.pulsedesk.server.service.DatabaseService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.rmi.RemoteException;
import java.rmi.server.UnicastRemoteObject;
import java.util.ArrayList;
import java.util.List;

/**
 * Triển khai Java RMI Service cho Dịch vụ Kho tri thức & AI RAG.
 */
@Service
public class KnowledgeBaseRemoteServiceImpl extends UnicastRemoteObject implements KnowledgeBaseRemoteService {

    private static final Logger log = LoggerFactory.getLogger(KnowledgeBaseRemoteServiceImpl.class);

    private final DatabaseService databaseService;
    private final KnowledgeBaseRepository knowledgeBaseRepository;
    private final SecurityAuthRemoteServiceImpl authService;

    public KnowledgeBaseRemoteServiceImpl(
            DatabaseService databaseService,
            KnowledgeBaseRepository knowledgeBaseRepository,
            SecurityAuthRemoteServiceImpl authService
    ) throws RemoteException {
        super();
        this.databaseService = databaseService;
        this.knowledgeBaseRepository = knowledgeBaseRepository;
        this.authService = authService;
    }

    @Override
    public List<KnowledgeEntryDto> queryContextForRag(String sessionToken, String query, int topK) throws RemoteException {
        // Kiểm tra phiên làm việc bảo mật
        if (!authService.verifySession(sessionToken, null)) {
            throw new SecurityException("Phiên làm việc không hợp lệ hoặc đã hết hạn!");
        }

        UserAuthToken session = authService.getSession(sessionToken);
        boolean isStaffOrAdmin = session != null && ("ADMIN".equalsIgnoreCase(session.role()) || "STAFF".equalsIgnoreCase(session.role()));

        try {
            List<KnowledgeBaseDocument> docs = databaseService.findKnowledgeContextAsync(query).get();
            List<KnowledgeEntryDto> result = new ArrayList<>();

            for (KnowledgeBaseDocument doc : docs) {
                // Kiểm soát truy cập tài liệu nội bộ (Internal Confidential Documents)
                if (doc.isInternalOnly() && !isStaffOrAdmin) {
                    continue; // Khách hàng không được truy cập tri thức nội bộ bảo mật
                }

                result.add(new KnowledgeEntryDto(
                        doc.getId(),
                        doc.getTitle(),
                        doc.getCategory(),
                        doc.getContent(),
                        doc.getTags(),
                        doc.getSourceUrl(),
                        doc.isInternalOnly()
                ));
                if (result.size() >= topK) break;
            }

            log.info("RMI KnowledgeBase: Trả về {} tài liệu ngữ cảnh cho truy vấn: '{}'", result.size(), query);
            return result;
        } catch (Exception e) {
            throw new RemoteException("Lỗi truy vấn kho tri thức RMI: " + e.getMessage(), e);
        }
    }

    @Override
    public boolean syncKnowledgeItem(String sessionToken, KnowledgeEntryDto item) throws RemoteException {
        // Chỉ ADMIN hoặc STAFF mới có quyền cập nhật tri thức
        if (!authService.verifySession(sessionToken, "STAFF")) {
            throw new SecurityException("Bạn không có quyền cập nhật cơ sở tri thức!");
        }

        try {
            KnowledgeBaseDocument doc = new KnowledgeBaseDocument();
            doc.setId(item.id());
            doc.setTitle(item.title());
            doc.setCategory(item.category());
            doc.setContent(item.content());
            doc.setTags(item.tags());
            doc.setSourceUrl(item.sourceUrl());
            doc.setInternalOnly(item.isInternalOnly());

            knowledgeBaseRepository.save(doc);
            log.info("RMI KnowledgeBase: Đã đồng bộ tài liệu tri thức '{}' vào MongoDB Atlas!", item.title());
            return true;
        } catch (Exception e) {
            throw new RemoteException("Lỗi lưu tri thức vào MongoDB qua RMI: " + e.getMessage(), e);
        }
    }
}
