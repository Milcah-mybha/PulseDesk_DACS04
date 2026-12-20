package com.pulsedesk.client.model;

public record InvoiceRequestDto(
        String id,
        String conversationId,
        String orderCode,
        String buyerName,
        String taxCode,
        String buyerEmail,
        String itemSummary,
        long subtotalVnd,
        int vatPercent,
        long vatAmountVnd,
        long totalVnd,
        String status,
        String requestedByName,
        String reviewedByName,
        String rejectReason,
        String invoiceNumber,
        String pdfFileName
) {}
