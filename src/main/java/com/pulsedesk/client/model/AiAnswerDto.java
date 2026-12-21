package com.pulsedesk.client.model;

import java.util.List;

public record AiAnswerDto(
        boolean success,
        String answer,
        List<Citation> citations,
        double confidence,
        String queryLogId,
        String mode,
        boolean securityBlocked,
        boolean shouldHandoff,
        int inheritedSourceCount
) {
    public record Citation(
            String title,
            String section,
            double score,
            String sourceType,
            String contributorName,
            String sourceConversationId,
            String sourceMessageId,
            String messageSnippet
    ) {
        public Citation(
                String title,
                String section,
                double score,
                String sourceType,
                String contributorName
        ) {
            this(title, section, score, sourceType, contributorName, "", "", "");
        }

        public boolean hasMessageTarget() {
            return (sourceMessageId != null && !sourceMessageId.isBlank())
                    || (sourceConversationId != null && !sourceConversationId.isBlank());
        }
    }
}
