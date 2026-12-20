package com.pulsedesk.server.rmi;

import com.pulsedesk.rmi.KnowledgeBaseRemoteService;
import com.pulsedesk.rmi.KnowledgeEntryDto;
import com.pulsedesk.rmi.RmiSslManager;
import com.pulsedesk.rmi.UserAuthToken;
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
import java.util.concurrent.TimeUnit;

/**
 * Triển khai Java RMI Service cho Dịch vụ Kho tri thức & AI RAG lưu trên SQLite Server.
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
        super(0,
                RmiSslManager.isServerSslAvailable() ? RmiSslManager.createClientSocketFactory() : null,
                RmiSslManager.isServerSslAvailable() ? RmiSslManager.createServerSocketFactory() : null);
        this.databaseService = databaseService;
        this.knowledgeBaseRepository = knowledgeBaseRepository;
        this.authService = authService;
    }

    @Override
    public List<KnowledgeEntryDto> queryContextForRag(String sessionToken, String query, int topK) throws RemoteException {
        if (!authService.verifySession(sessionToken, null)) {
            throw new SecurityException("Phiên làm việc không hợp lệ hoặc đã hết hạn!");
        }

        UserAuthToken session = authService.resolveSession(sessionToken);
        boolean isStaffOrAdmin = isStaffOrAdminRole(session);
        int limit = Math.max(1, Math.min(topK <= 0 ? 5 : topK, 20));

        try {
            List<KnowledgeBaseDocument> docs = (query != null && !query.isBlank())
                    ? databaseService.findKnowledgeContextAsync(query.trim()).get(4, TimeUnit.SECONDS)
                    : List.of();
            if (docs == null || docs.isEmpty()) {
                docs = knowledgeBaseRepository.findAll();
            }

            List<KnowledgeEntryDto> result = new ArrayList<>();
            for (KnowledgeBaseDocument doc : docs) {
                if (doc == null) {
                    continue;
                }
                if (doc.isInternalOnly() && !isStaffOrAdmin) {
                    continue;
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
                if (result.size() >= limit) {
                    break;
                }
            }

            log.info("RMI KnowledgeBase: Trả về {} tài liệu ngữ cảnh cho truy vấn '{}'", result.size(), query);
            return result;
        } catch (SecurityException se) {
            throw se;
        } catch (Exception ex) {
            throw new RemoteException("Lỗi truy vấn kho tri thức RMI: " + ex.getMessage(), ex);
        }
    }

    @Override
    public boolean syncKnowledgeItem(String sessionToken, KnowledgeEntryDto item) throws RemoteException {
        if (!authService.verifySession(sessionToken, "STAFF")) {
            throw new SecurityException("Bạn không có quyền cập nhật cơ sở tri thức!");
        }
        if (item == null || item.title() == null || item.title().isBlank()) {
            throw new IllegalArgumentException("Thông tin tài liệu tri thức không hợp lệ.");
        }

        try {
            KnowledgeBaseDocument doc = new KnowledgeBaseDocument();
            doc.setId(item.id());
            doc.setTitle(item.title().trim());
            doc.setCategory(item.category() != null && !item.category().isBlank() ? item.category().trim() : "General");
            doc.setContent(item.content() != null ? item.content() : "");
            doc.setSource("RMI_SYNC");
            doc.setTags(item.tags() != null ? new ArrayList<>(item.tags()) : new ArrayList<>());
            doc.setSourceUrl(item.sourceUrl());
            doc.setInternalOnly(item.isInternalOnly());

            knowledgeBaseRepository.save(doc);
            log.info("RMI KnowledgeBase: Đã đồng bộ tài liệu tri thức '{}' vào SQLite Server!", doc.getTitle());
            return true;
        } catch (Exception ex) {
            throw new RemoteException("Lỗi lưu tri thức vào SQLite qua RMI: " + ex.getMessage(), ex);
        }
    }

    @Override
    public int countAvailableDocs(String sessionToken) throws RemoteException {
        if (!authService.verifySession(sessionToken, null)) {
            throw new SecurityException("Phiên làm việc không hợp lệ hoặc đã hết hạn!");
        }
        UserAuthToken session = authService.resolveSession(sessionToken);
        boolean isStaffOrAdmin = isStaffOrAdminRole(session);
        long count = knowledgeBaseRepository.findAll().stream()
                .filter(doc -> doc != null && (isStaffOrAdmin || !doc.isInternalOnly()))
                .count();
        return (int) count;
    }

    private static boolean isStaffOrAdminRole(UserAuthToken session) {
        if (session == null || session.role() == null) {
            return false;
        }
        return "ADMIN".equalsIgnoreCase(session.role())
                || "STAFF".equalsIgnoreCase(session.role())
                || "SUPERVISOR".equalsIgnoreCase(session.role());
    }
}
