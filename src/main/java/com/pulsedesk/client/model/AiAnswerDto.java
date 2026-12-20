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
            String contributorName
    ) {}
}
