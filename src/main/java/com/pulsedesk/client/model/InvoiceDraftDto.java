package com.pulsedesk.client.model;

public record InvoiceDraftDto(
        String orderCode,
        String buyerName,
        String taxCode,
        String buyerEmail,
        String itemSummary,
        long subtotalVnd,
        int vatPercent,
        long totalVnd,
        String aiNote
) {}
