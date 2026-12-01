package com.pulsedesk.server.repository;

import com.pulsedesk.server.model.ConsultationMemoryDocument;
import org.springframework.data.mongodb.repository.MongoRepository;
import org.springframework.stereotype.Repository;

import java.util.List;

@Repository
public interface ConsultationMemoryRepository extends MongoRepository<ConsultationMemoryDocument, String> {
    List<ConsultationMemoryDocument> findByApprovalStatusOrderByUpdatedAtDesc(String approvalStatus);
    List<ConsultationMemoryDocument> findAllByOrderByUpdatedAtDesc();
    List<ConsultationMemoryDocument> findBySourceConversationId(String sourceConversationId);
}
