package com.pulsedesk.server.rmi;

import java.io.Serializable;
import java.util.List;

/**
 * DTO tri thức dùng trao đổi nghiệp vụ qua Java RMI.
 */
public record KnowledgeEntryDto(
        String id,
        String title,
        String category,
        String content,
        List<String> tags,
        String sourceUrl,
        boolean isInternalOnly
) implements Serializable {
    private static final long serialVersionUID = 1L;
}
