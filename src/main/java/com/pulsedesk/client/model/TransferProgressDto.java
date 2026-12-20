package com.pulsedesk.client.model;

public record TransferProgressDto(
        String transferId,
        String fileName,
        String direction,
        String phase,
        long transferredBytes,
        long totalBytes,
        int percent,
        boolean sha256Verified,
        String errorMessage
) {}
