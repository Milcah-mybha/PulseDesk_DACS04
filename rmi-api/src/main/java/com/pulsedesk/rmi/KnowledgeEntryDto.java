package com.pulsedesk.rmi;

import java.io.Serializable;
import java.util.List;
import java.util.Objects;

/**
 * DTO tài liệu tri thức dùng trao đổi nghiệp vụ qua Java RMI.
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

    public KnowledgeEntryDto {
        tags = tags == null ? List.of() : List.copyOf(tags.stream().filter(Objects::nonNull).toList());
    }
}
