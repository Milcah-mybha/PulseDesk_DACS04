package com.pulsedesk.client.model;

import java.util.List;

public record CopilotSuggestionDto(
        String suggestion,
        double confidence,
        String routingDecision,
        String sourceLabel,
        List<AiAnswerDto.Citation> citations,
        List<SuggestionItem> suggestions
) {
    public record SuggestionItem(String text, String sourceLabel, double confidence) {}

    public CopilotSuggestionDto(
            String suggestion,
            double confidence,
            String routingDecision,
            String sourceLabel,
            List<AiAnswerDto.Citation> citations
    ) {
        this(
                suggestion,
                confidence,
                routingDecision,
                sourceLabel,
                citations,
                (suggestion != null && !suggestion.isBlank())
                        ? List.of(new SuggestionItem(suggestion, sourceLabel == null ? "AI Copilot" : sourceLabel, confidence))
                        : List.of()
        );
    }
}
