package com.pulsedesk.client.model;

import java.util.List;

public record CopilotSuggestionDto(
        String suggestion,
        double confidence,
        String routingDecision,
        String sourceLabel,
        List<AiAnswerDto.Citation> citations
) {}
