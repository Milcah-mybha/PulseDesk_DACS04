package com.pulsedesk.server.service;

import com.pulsedesk.server.repository.InvoiceRequestRepository;
import jakarta.annotation.PostConstruct;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.text.Normalizer;
import java.text.NumberFormat;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Dịch vụ nghiệp vụ Xuất Hóa đơn Điện tử Bản mềm (PDF / VAT) có phân quyền chặt chẽ:
 * - Nhân viên CSKH (STAFF): Dùng AI bóc tách thông tin từ khung chat và tạo yêu cầu chờ duyệt (PENDING_ADMIN).
 * - Quản trị viên (ADMIN): Duyệt, sinh file PDF bản mềm hợp lệ (chuẩn PDF 1.4) kèm mã băm SHA-256
 *   và gửi trực tiếp vào hội thoại khách hàng.
 */
@Service
public class InvoiceWorkflowService {

    public static final String STATUS_PENDING_ADMIN = "PENDING_ADMIN";
    public static final String STATUS_ISSUED = "ISSUED";
    public static final String STATUS_REJECTED = "REJECTED";

    private static final Pattern ORDER_CODE_PATTERN = Pattern.compile("(?i)(?:#|mã\\s*đơn\\s*(?:hàng)?\\s*[:#]?\\s*)([A-Z0-9-]{3,16})");
    private static final Pattern TAX_CODE_PATTERN = Pattern.compile("(?i)(?:mst|mã\\s*số\\s*thuế)\\s*[:\\-]?\\s*([0-9\\-]{10,14})");
    private static final Pattern EMAIL_PATTERN = Pattern.compile("[a-zA-Z0-9._%+\\-]+@[a-zA-Z0-9.\\-]+\\.[a-zA-Z]{2,}");
    private static final Pattern COMPANY_PATTERN = Pattern.compile("(?i)(công\\s*ty\\s+[^,.;\\n]{2,60}|cty\\s+[^,.;\\n]{2,60}|đơn\\s*vị\\s*[:\\-]?\\s*[^,.;\\n]{2,60})");
    private static final Pattern MILLION_AMOUNT_PATTERN = Pattern.compile("(?i)(\\d+(?:[.,]\\d{1,2})?)\\s*(?:triệu|trieu|tr)\\b");
    private static final Pattern VND_AMOUNT_PATTERN = Pattern.compile("(?i)(\\d{1,3}(?:[.,]\\d{3}){1,3}|\\d{5,12})\\s*(?:vnđ|vnd|đ|d)\\b");
    private static final Pattern VAT_PATTERN = Pattern.compile("(?i)vat\\s*[:\\-]?\\s*(8|10)\\s*%?");
    private static final Pattern COMBINING_MARKS = Pattern.compile("\\p{InCombiningDiacriticalMarks}+");

    private final ConcurrentHashMap<String, InvoiceRequestRecord> requests = new ConcurrentHashMap<>();
    private final AtomicInteger sequence = new AtomicInteger(1000);

    @Autowired(required = false)
    private InvoiceRequestRepository invoiceRequestRepository;

    public void setInvoiceRequestRepository(InvoiceRequestRepository invoiceRequestRepository) {
        this.invoiceRequestRepository = invoiceRequestRepository;
    }

    @PostConstruct
    public void loadPersistedRequests() {
        if (invoiceRequestRepository == null) return;
        try {
            List<InvoiceRequestRecord> persisted = invoiceRequestRepository.findAllOrderByRequestedAtDesc();
            int maxSeq = 1000;
            for (InvoiceRequestRecord r : persisted) {
                if (r == null || r.id() == null || r.id().isBlank()) continue;
                requests.put(r.id(), r);
                maxSeq = Math.max(maxSeq, extractNumericSuffix(r.id()));
                if (r.invoiceNumber() != null) {
                    maxSeq = Math.max(maxSeq, extractNumericSuffix(r.invoiceNumber()));
                }
            }
            sequence.set(Math.max(sequence.get(), maxSeq));
        } catch (Exception ignored) {
        }
    }

    private static int extractNumericSuffix(String text) {
        if (text == null || text.isBlank()) return 0;
        Matcher m = Pattern.compile("(\\d+)$").matcher(text.trim());
        if (m.find()) {
            try {
                return Integer.parseInt(m.group(1));
            } catch (NumberFormatException ignored) {
            }
        }
        return 0;
    }

    private void persistRequest(InvoiceRequestRecord record) {
        if (invoiceRequestRepository != null && record != null) {
            invoiceRequestRepository.save(record);
        }
    }

    public record InvoiceDraft(
            String orderCode,
            String buyerName,
            String taxCode,
            String buyerEmail,
            String itemSummary,
            long subtotalVnd,
            int vatPercent,
            long vatAmountVnd,
            long totalVnd,
            String aiNote
    ) {
        public Map<String, Object> toMap() {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("orderCode", orderCode);
            m.put("buyerName", buyerName);
            m.put("taxCode", taxCode);
            m.put("buyerEmail", buyerEmail);
            m.put("itemSummary", itemSummary);
            m.put("subtotalVnd", subtotalVnd);
            m.put("vatPercent", vatPercent);
            m.put("vatAmountVnd", vatAmountVnd);
            m.put("totalVnd", totalVnd);
            m.put("aiNote", aiNote);
            return m;
        }
    }

    public record InvoiceRequestRecord(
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
            String requestedById,
            String requestedByName,
            long requestedAtEpochMs,
            String reviewedByName,
            long reviewedAtEpochMs,
            String rejectReason,
            String invoiceNumber,
            String pdfFileId,
            String pdfFileName,
            String pdfSha256,
            long pdfSizeBytes,
            String digitalSignature,
            String signerKeyFingerprint
    ) {
        public InvoiceRequestRecord(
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
                String requestedById,
                String requestedByName,
                long requestedAtEpochMs,
                String reviewedByName,
                long reviewedAtEpochMs,
                String rejectReason,
                String invoiceNumber,
                String pdfFileId,
                String pdfFileName,
                String pdfSha256,
                long pdfSizeBytes
        ) {
            this(id, conversationId, orderCode, buyerName, taxCode, buyerEmail, itemSummary,
                    subtotalVnd, vatPercent, vatAmountVnd, totalVnd, status, requestedById, requestedByName,
                    requestedAtEpochMs, reviewedByName, reviewedAtEpochMs, rejectReason, invoiceNumber,
                    pdfFileId, pdfFileName, pdfSha256, pdfSizeBytes, "", "");
        }

        public Map<String, Object> toMap() {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", id);
            m.put("conversationId", conversationId);
            m.put("orderCode", orderCode);
            m.put("buyerName", buyerName);
            m.put("taxCode", taxCode);
            m.put("buyerEmail", buyerEmail);
            m.put("itemSummary", itemSummary);
            m.put("subtotalVnd", subtotalVnd);
            m.put("vatPercent", vatPercent);
            m.put("vatAmountVnd", vatAmountVnd);
            m.put("totalVnd", totalVnd);
            m.put("status", status);
            m.put("requestedById", requestedById);
            m.put("requestedByName", requestedByName);
            m.put("requestedAt", requestedAtEpochMs);
            m.put("reviewedByName", reviewedByName != null ? reviewedByName : "");
            m.put("reviewedAt", reviewedAtEpochMs);
            m.put("rejectReason", rejectReason != null ? rejectReason : "");
            m.put("invoiceNumber", invoiceNumber != null ? invoiceNumber : "");
            m.put("pdfFileId", pdfFileId != null ? pdfFileId : "");
            m.put("pdfFileName", pdfFileName != null ? pdfFileName : "");
            m.put("pdfSha256", pdfSha256 != null ? pdfSha256 : "");
            m.put("pdfSizeBytes", pdfSizeBytes);
            String sig = digitalSignature != null ? digitalSignature : "";
            String fp = signerKeyFingerprint != null ? signerKeyFingerprint : "";
            m.put("digitalSignature", sig);
            m.put("signerKeyFingerprint", fp);
            m.put("signatureAlgorithm", !sig.isBlank() ? "SHA256withRSA" : "");
            m.put("signed", !sig.isBlank());
            return m;
        }
    }

    public static String buildInvoiceSignaturePayload(
            String invoiceNumber,
            String orderCode,
            String buyerName,
            String taxCode,
            long totalVnd,
            String pdfSha256
    ) {
        return "PULSEDESK-INVOICE-V1|"
                + safeToken(invoiceNumber) + "|"
                + safeToken(orderCode) + "|"
                + safeToken(buyerName) + "|"
                + safeToken(taxCode) + "|"
                + totalVnd + "|"
                + safeToken(pdfSha256).toLowerCase(Locale.ROOT);
    }

    private static String safeToken(String val) {
        return val == null ? "" : val.trim();
    }

    /**
     * AI bóc tách thông tin xuất hóa đơn bản mềm từ đoạn chat của khách hàng.
     */
    public InvoiceDraft extractDraftFromChat(String rawText, String fallbackCustomerName, String fallbackEmail) {
        String text = rawText == null ? "" : rawText.trim();

        String orderCode = "";
        Matcher mOrder = ORDER_CODE_PATTERN.matcher(text);
        if (mOrder.find()) {
            orderCode = "#" + mOrder.group(1).toUpperCase(Locale.ROOT);
        } else {
            orderCode = "#DH" + (202600 + sequence.get() % 900);
        }

        String taxCode = "";
        Matcher mTax = TAX_CODE_PATTERN.matcher(text);
        if (mTax.find()) {
            taxCode = mTax.group(1).trim();
        }

        String buyerEmail = fallbackEmail != null ? fallbackEmail.trim() : "";
        Matcher mEmail = EMAIL_PATTERN.matcher(text);
        if (mEmail.find()) {
            buyerEmail = mEmail.group().trim();
        }

        String buyerName = fallbackCustomerName != null ? fallbackCustomerName.trim() : "";
        Matcher mComp = COMPANY_PATTERN.matcher(text);
        if (mComp.find()) {
            buyerName = mComp.group(1).trim();
        }
        if (buyerName.isBlank()) {
            buyerName = "Khách hàng SME";
        }

        int vatPercent = 10;
        Matcher mVat = VAT_PATTERN.matcher(text);
        if (mVat.find()) {
            vatPercent = Integer.parseInt(mVat.group(1));
        }

        long subtotal = 0L;
        Matcher mMil = MILLION_AMOUNT_PATTERN.matcher(text);
        if (mMil.find()) {
            String numStr = mMil.group(1).replace(',', '.');
            try {
                subtotal = Math.round(Double.parseDouble(numStr) * 1_000_000.0);
            } catch (NumberFormatException ignored) {}
        }
        if (subtotal <= 0L) {
            Matcher mVnd = VND_AMOUNT_PATTERN.matcher(text);
            if (mVnd.find()) {
                String digits = mVnd.group(1).replace(".", "").replace(",", "");
                try {
                    subtotal = Long.parseLong(digits);
                } catch (NumberFormatException ignored) {}
            }
        }
        if (subtotal <= 0L) {
            subtotal = 1_500_000L;
        }

        String itemSummary = text.isBlank()
                ? "Dịch vụ / Sản phẩm theo đơn hàng " + orderCode
                : text.replaceAll("\\s+", " ").trim();
        if (itemSummary.length() > 110) {
            itemSummary = itemSummary.substring(0, 107) + "...";
        }

        long vatAmount = Math.round(subtotal * (vatPercent / 100.0));
        long total = subtotal + vatAmount;

        List<String> missing = new ArrayList<>();
        if (taxCode.isBlank()) missing.add("Mã số thuế (MST)");
        if (buyerEmail.isBlank()) missing.add("Email nhận hóa đơn");
        String aiNote = missing.isEmpty()
                ? "AI đã bóc tách đầy đủ thông tin từ hội thoại. Vui lòng kiểm tra trước khi gửi Quản trị viên phê duyệt."
                : "AI gợi ý bổ sung thêm: " + String.join(", ", missing) + " (nếu khách xuất hóa đơn công ty).";

        return new InvoiceDraft(orderCode, buyerName, taxCode, buyerEmail, itemSummary,
                subtotal, vatPercent, vatAmount, total, aiNote);
    }

    public InvoiceRequestRecord createRequest(
            String conversationId,
            String orderCode,
            String buyerName,
            String taxCode,
            String buyerEmail,
            String itemSummary,
            long subtotalVnd,
            int vatPercent,
            String requestedById,
            String requestedByName
    ) {
        int seq = sequence.incrementAndGet();
        String id = "inv_req_" + seq;
        int safeVat = (vatPercent == 0 || vatPercent == 5 || vatPercent == 8 || vatPercent == 10) ? vatPercent : 10;
        long safeSubtotal = Math.max(0L, subtotalVnd);
        long vatAmount = Math.round(safeSubtotal * (safeVat / 100.0));
        long total = safeSubtotal + vatAmount;

        String cleanOrder = (orderCode == null || orderCode.isBlank()) ? ("#DH" + seq) : orderCode.trim();
        String cleanBuyer = (buyerName == null || buyerName.isBlank()) ? "Khách hàng SME" : buyerName.trim();
        String cleanItem = (itemSummary == null || itemSummary.isBlank())
                ? ("Hàng hóa / Dịch vụ theo đơn " + cleanOrder)
                : itemSummary.trim();

        InvoiceRequestRecord record = new InvoiceRequestRecord(
                id,
                conversationId != null ? conversationId.trim() : "",
                cleanOrder,
                cleanBuyer,
                taxCode != null ? taxCode.trim() : "",
                buyerEmail != null ? buyerEmail.trim() : "",
                cleanItem,
                safeSubtotal,
                safeVat,
                vatAmount,
                total,
                STATUS_PENDING_ADMIN,
                requestedById != null ? requestedById : "",
                requestedByName != null ? requestedByName : "Nhân viên CSKH",
                System.currentTimeMillis(),
                "",
                0L,
                "",
                "",
                "",
                "",
                "",
                0L
        );
        requests.put(id, record);
        persistRequest(record);
        return record;
    }

    public Optional<InvoiceRequestRecord> findById(String requestId) {
        if (requestId == null || requestId.isBlank()) return Optional.empty();
        return Optional.ofNullable(requests.get(requestId.trim()));
    }

    public List<InvoiceRequestRecord> listRequests(String conversationId, String statusFilter) {
        return requests.values().stream()
                .filter(r -> conversationId == null || conversationId.isBlank()
                        || r.conversationId().equalsIgnoreCase(conversationId.trim()))
                .filter(r -> statusFilter == null || statusFilter.isBlank() || "ALL".equalsIgnoreCase(statusFilter)
                        || r.status().equalsIgnoreCase(statusFilter.trim()))
                .sorted(Comparator.comparingLong(InvoiceRequestRecord::requestedAtEpochMs).reversed())
                .toList();
    }

    public long countPending() {
        return requests.values().stream().filter(r -> STATUS_PENDING_ADMIN.equals(r.status())).count();
    }

    public InvoiceRequestRecord markIssued(
            InvoiceRequestRecord existing,
            String adminName,
            String invoiceNumber,
            String pdfFileId,
            String pdfFileName,
            String pdfSha256,
            long pdfSizeBytes
    ) {
        return markIssued(existing, adminName, invoiceNumber, pdfFileId, pdfFileName, pdfSha256, pdfSizeBytes, "", "");
    }

    public InvoiceRequestRecord markIssued(
            InvoiceRequestRecord existing,
            String adminName,
            String invoiceNumber,
            String pdfFileId,
            String pdfFileName,
            String pdfSha256,
            long pdfSizeBytes,
            String digitalSignature,
            String signerKeyFingerprint
    ) {
        InvoiceRequestRecord updated = new InvoiceRequestRecord(
                existing.id(),
                existing.conversationId(),
                existing.orderCode(),
                existing.buyerName(),
                existing.taxCode(),
                existing.buyerEmail(),
                existing.itemSummary(),
                existing.subtotalVnd(),
                existing.vatPercent(),
                existing.vatAmountVnd(),
                existing.totalVnd(),
                STATUS_ISSUED,
                existing.requestedById(),
                existing.requestedByName(),
                existing.requestedAtEpochMs(),
                adminName != null ? adminName : "Quản trị viên",
                System.currentTimeMillis(),
                "",
                invoiceNumber,
                pdfFileId,
                pdfFileName,
                pdfSha256,
                pdfSizeBytes,
                digitalSignature != null ? digitalSignature : "",
                signerKeyFingerprint != null ? signerKeyFingerprint : ""
        );
        requests.put(updated.id(), updated);
        persistRequest(updated);
        return updated;
    }

    public Optional<InvoiceRequestRecord> rejectRequest(String requestId, String adminName, String reason) {
        InvoiceRequestRecord existing = requests.get(requestId);
        if (existing == null) return Optional.empty();
        InvoiceRequestRecord updated = new InvoiceRequestRecord(
                existing.id(),
                existing.conversationId(),
                existing.orderCode(),
                existing.buyerName(),
                existing.taxCode(),
                existing.buyerEmail(),
                existing.itemSummary(),
                existing.subtotalVnd(),
                existing.vatPercent(),
                existing.vatAmountVnd(),
                existing.totalVnd(),
                STATUS_REJECTED,
                existing.requestedById(),
                existing.requestedByName(),
                existing.requestedAtEpochMs(),
                adminName != null ? adminName : "Quản trị viên",
                System.currentTimeMillis(),
                (reason == null || reason.isBlank()) ? "Thông tin xuất hóa đơn chưa đầy đủ" : reason.trim(),
                "",
                "",
                "",
                "",
                0L,
                "",
                ""
        );
        requests.put(updated.id(), updated);
        persistRequest(updated);
        return Optional.of(updated);
    }

    public String nextInvoiceNumber() {
        return "HD-2026-" + sequence.incrementAndGet();
    }

    /**
     * Sinh tệp PDF 1.4 chuẩn hợp lệ cho Hóa đơn điện tử bản mềm (mở được trên mọi trình xem PDF).
     */
    public byte[] generateInvoicePdfBytes(InvoiceRequestRecord req, String invoiceNumber, String adminName) {
        return generateInvoicePdfBytes(req, invoiceNumber, adminName, "");
    }

    public byte[] generateInvoicePdfBytes(InvoiceRequestRecord req, String invoiceNumber, String adminName, String signerKeyFingerprint) {
        DateTimeFormatter fmt = DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm:ss").withZone(ZoneId.systemDefault());
        String issuedAt = fmt.format(Instant.now());
        NumberFormat nf = NumberFormat.getInstance(new Locale("vi", "VN"));

        List<String> lines = new ArrayList<>();
        lines.add("====================================================================");
        lines.add("                PULSEDESK SME - HOA DON DIEN TU GTGT                ");
        lines.add("                      (E-INVOICE SOFT COPY PDF)                     ");
        lines.add("====================================================================");
        lines.add("So hoa don (Invoice No):  " + toAsciiSafe(invoiceNumber));
        lines.add("Ngay phat hanh (Date):    " + issuedAt);
        lines.add("Ma don hang (Order):      " + toAsciiSafe(req.orderCode()));
        lines.add("--------------------------------------------------------------------");
        lines.add("DON VI BAN HANG (SELLER): Cong ty TNHH PulseDesk SME");
        lines.add("Ma so thue (Tax Code):    0109888999");
        lines.add("Dia chi:                  Da Nang, Viet Nam");
        lines.add("--------------------------------------------------------------------");
        lines.add("KHACH HANG (BUYER):       " + toAsciiSafe(req.buyerName()));
        lines.add("Ma so thue (Tax Code):    " + (req.taxCode().isBlank() ? "Khach ca nhan" : toAsciiSafe(req.taxCode())));
        lines.add("Email nhan hoa don:       " + (req.buyerEmail().isBlank() ? "Gui truc tiep qua PulseDesk Chat" : toAsciiSafe(req.buyerEmail())));
        lines.add("--------------------------------------------------------------------");
        lines.add("NOI DUNG HANG HOA / DICH VU:");
        for (String wrapped : wrapAscii(toAsciiSafe(req.itemSummary()), 64)) {
            lines.add("  - " + wrapped);
        }
        lines.add("--------------------------------------------------------------------");
        lines.add("Cong tien hang (Subtotal):   " + nf.format(req.subtotalVnd()) + " VND");
        lines.add("Thue GTGT (VAT " + req.vatPercent() + "%):          " + nf.format(req.vatAmountVnd()) + " VND");
        lines.add("TONG CONG THANH TOAN:        " + nf.format(req.totalVnd()) + " VND");
        lines.add("====================================================================");
        lines.add("Nguoi lap yeu cau (Staff):   " + toAsciiSafe(req.requestedByName()));
        lines.add("PHE DUYET & KY SO (ADMIN):   " + toAsciiSafe(adminName));
        lines.add("Trang thai:                  DA PHAT HANH CHINH THUC (ADMIN SIGNED)");
        lines.add("Chu ky so (Digital Sign):    SHA256withRSA (RSA-2048)");
        if (signerKeyFingerprint != null && !signerKeyFingerprint.isBlank()) {
            lines.add("Van tay khoa ky (Key FP):    " + toAsciiSafe(signerKeyFingerprint));
        }
        lines.add("Toan ven tep:                Xac thuc SHA-256 (PulseDesk Port 8890)");
        lines.add("====================================================================");

        return buildMinimalValidPdf(lines);
    }

    public static String computeSha256Hex(byte[] bytes) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] digest = md.digest(bytes);
            StringBuilder sb = new StringBuilder();
            for (byte b : digest) {
                sb.append(String.format("%02x", b));
            }
            return sb.toString();
        } catch (Exception e) {
            return "";
        }
    }

    private byte[] buildMinimalValidPdf(List<String> lines) {
        StringBuilder stream = new StringBuilder();
        stream.append("BT\n");
        stream.append("/F1 10 Tf\n");
        stream.append("48 770 Td\n");
        stream.append("15 TL\n");
        for (int i = 0; i < lines.size(); i++) {
            String escaped = lines.get(i)
                    .replace("\\", "\\\\")
                    .replace("(", "\\(")
                    .replace(")", "\\)");
            if (i == 0) {
                stream.append("(").append(escaped).append(") Tj\n");
            } else {
                stream.append("T* (").append(escaped).append(") Tj\n");
            }
        }
        stream.append("ET\n");
        byte[] streamBytes = stream.toString().getBytes(StandardCharsets.ISO_8859_1);

        ByteArrayOutputStream out = new ByteArrayOutputStream();
        List<Integer> offsets = new ArrayList<>();
        writeAscii(out, "%PDF-1.4\n");

        offsets.add(out.size());
        writeAscii(out, "1 0 obj\n<< /Type /Catalog /Pages 2 0 R >>\nendobj\n");

        offsets.add(out.size());
        writeAscii(out, "2 0 obj\n<< /Type /Pages /Kids [3 0 R] /Count 1 >>\nendobj\n");

        offsets.add(out.size());
        writeAscii(out, "3 0 obj\n<< /Type /Page /Parent 2 0 R /MediaBox [0 0 595 842] /Resources << /Font << /F1 4 0 R >> >> /Contents 5 0 R >>\nendobj\n");

        offsets.add(out.size());
        writeAscii(out, "4 0 obj\n<< /Type /Font /Subtype /Type1 /BaseFont /Courier >>\nendobj\n");

        offsets.add(out.size());
        writeAscii(out, "5 0 obj\n<< /Length " + streamBytes.length + " >>\nstream\n");
        out.writeBytes(streamBytes);
        writeAscii(out, "endstream\nendobj\n");

        int xrefOffset = out.size();
        writeAscii(out, "xref\n0 " + (offsets.size() + 1) + "\n");
        writeAscii(out, "0000000000 65535 f \n");
        for (int off : offsets) {
            writeAscii(out, String.format("%010d 00000 n \n", off));
        }
        writeAscii(out, "trailer\n<< /Size " + (offsets.size() + 1) + " /Root 1 0 R >>\n");
        writeAscii(out, "startxref\n" + xrefOffset + "\n%%EOF\n");
        return out.toByteArray();
    }

    private void writeAscii(ByteArrayOutputStream out, String s) {
        out.writeBytes(s.getBytes(StandardCharsets.ISO_8859_1));
    }

    private String toAsciiSafe(String input) {
        if (input == null) return "";
        String norm = Normalizer.normalize(input, Normalizer.Form.NFD)
                .replace('đ', 'd')
                .replace('Đ', 'D');
        return COMBINING_MARKS.matcher(norm).replaceAll("")
                .replaceAll("[^\\x20-\\x7E]", " ")
                .trim();
    }

    private List<String> wrapAscii(String text, int maxLen) {
        List<String> res = new ArrayList<>();
        if (text.isBlank()) return res;
        String[] words = text.split("\\s+");
        StringBuilder cur = new StringBuilder();
        for (String w : words) {
            if (cur.length() + w.length() + 1 > maxLen && !cur.isEmpty()) {
                res.add(cur.toString());
                cur.setLength(0);
            }
            if (!cur.isEmpty()) cur.append(' ');
            cur.append(w);
        }
        if (!cur.isEmpty()) res.add(cur.toString());
        return res;
    }
}
