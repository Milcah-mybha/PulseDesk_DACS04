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
        String pdfFileName,
        String pdfFileId,
        String pdfSha256,
        long pdfSizeBytes,
        long requestedAt,
        String digitalSignature,
        String signerKeyFingerprint
) {
    public InvoiceRequestDto(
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
            String pdfFileName,
            String pdfFileId,
            String pdfSha256,
            long pdfSizeBytes,
            long requestedAt
    ) {
        this(id, conversationId, orderCode, buyerName, taxCode, buyerEmail, itemSummary,
                subtotalVnd, vatPercent, vatAmountVnd, totalVnd, status, requestedByName,
                reviewedByName, rejectReason, invoiceNumber, pdfFileName, pdfFileId,
                pdfSha256, pdfSizeBytes, requestedAt, "", "");
    }
}
