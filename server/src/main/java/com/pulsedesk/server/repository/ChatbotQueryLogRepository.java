package com.pulsedesk.server.repository;

import com.pulsedesk.server.model.ChatbotQueryLogDocument;
import org.springframework.data.mongodb.repository.MongoRepository;
import org.springframework.stereotype.Repository;

import java.util.List;

@Repository
public interface ChatbotQueryLogRepository extends MongoRepository<ChatbotQueryLogDocument, String> {
    List<ChatbotQueryLogDocument> findAllByOrderByCreatedAtDesc();
    List<ChatbotQueryLogDocument> findTop100ByOrderByCreatedAtDesc();
}
