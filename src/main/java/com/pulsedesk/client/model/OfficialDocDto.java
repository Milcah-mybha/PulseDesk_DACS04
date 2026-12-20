package com.pulsedesk.client.model;

import java.util.List;

public record OfficialDocDto(
        String id,
        String title,
        String category,
        String content,
        List<String> tags,
        boolean internalOnly,
        String source,
        int viewCount,
        String updatedAt
) {}
