package com.pulsedesk.client.model;

import java.util.List;

public record OrgMemoryDto(
        String id,
        String canonicalQuestion,
        String verifiedAnswer,
        String category,
        String department,
        List<String> tags,
        String contributorId,
        String contributorName,
        String contributorRole,
        String scope,
        String approvalStatus,
        int version,
        int reuseCount,
        int helpfulCount,
        int unhelpfulCount,
        boolean piiRedacted,
        String conflictWithMemoryId,
        String conflictOldAnswer,
        String reviewedBy,
        String updatedAt
) {}
