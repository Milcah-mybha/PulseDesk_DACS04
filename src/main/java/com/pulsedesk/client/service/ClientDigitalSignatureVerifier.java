package com.pulsedesk.client.service;

import com.pulsedesk.client.model.InvoiceRequestDto;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.security.KeyFactory;
import java.security.MessageDigest;
import java.security.PublicKey;
import java.security.Signature;
import java.security.spec.X509EncodedKeySpec;
import java.util.Base64;
import java.util.Locale;

/**
 * Tiện ích xác thực chữ ký số RSA-2048 (SHA256withRSA) phía Client cho Hóa đơn điện tử PDF
 * và đối chiếu lại mã băm SHA-256 trên tệp PDF thực tế (nếu đã tải về máy).
 */
public final class ClientDigitalSignatureVerifier {

    public record VerificationResult(
            boolean valid,
            boolean fileHashChecked,
            boolean fileHashMatched,
            String keyFingerprint,
            String summary
    ) {
    }

    private ClientDigitalSignatureVerifier() {
    }

    public static String buildInvoiceSignaturePayload(InvoiceRequestDto item) {
        if (item == null) return "";
        return "PULSEDESK-INVOICE-V1|"
                + safeToken(item.invoiceNumber()) + "|"
                + safeToken(item.orderCode()) + "|"
                + safeToken(item.buyerName()) + "|"
                + safeToken(item.taxCode()) + "|"
                + item.totalVnd() + "|"
                + safeToken(item.pdfSha256()).toLowerCase(Locale.ROOT);
    }

    public static PublicKey decodeRsaPublicKey(String base64X509) throws Exception {
        byte[] encoded = Base64.getDecoder().decode(base64X509.trim());
        X509EncodedKeySpec spec = new X509EncodedKeySpec(encoded);
        return KeyFactory.getInstance("RSA").generatePublic(spec);
    }

    public static String computeKeyFingerprint(String base64X509) {
        if (base64X509 == null || base64X509.isBlank()) return "";
        try {
            byte[] encoded = Base64.getDecoder().decode(base64X509.trim());
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(encoded);
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < 8 && i < digest.length; i++) {
                sb.append(String.format("%02x", digest[i]));
            }
            return sb.toString();
        } catch (Exception e) {
            return "";
        }
    }

    public static boolean verifyRsaSha256(String payload, String base64Signature, String base64PublicKey) {
        if (payload == null || base64Signature == null || base64Signature.isBlank()
                || base64PublicKey == null || base64PublicKey.isBlank()) {
            return false;
        }
        try {
            PublicKey publicKey = decodeRsaPublicKey(base64PublicKey);
            Signature signature = Signature.getInstance("SHA256withRSA");
            signature.initVerify(publicKey);
            signature.update(payload.getBytes(StandardCharsets.UTF_8));
            byte[] sigBytes = Base64.getDecoder().decode(base64Signature.trim());
            return signature.verify(sigBytes);
        } catch (Exception e) {
            return false;
        }
    }

    public static VerificationResult verifyInvoice(
            InvoiceRequestDto item,
            String base64PublicKey,
            File optionalLocalPdfFile
    ) {
        if (item == null) {
            return new VerificationResult(false, false, false, "", "Không có dữ liệu hóa đơn.");
        }
        if (item.digitalSignature() == null || item.digitalSignature().isBlank()) {
            return new VerificationResult(false, false, false, "", "Hóa đơn này chưa có chữ ký số RSA.");
        }
        if (base64PublicKey == null || base64PublicKey.isBlank()) {
            return new VerificationResult(false, false, false, "", "Không lấy được khóa công khai RSA của máy chủ.");
        }

        String computedFp = computeKeyFingerprint(base64PublicKey);
        String expectedFp = safeToken(item.signerKeyFingerprint());
        if (!expectedFp.isEmpty() && !expectedFp.equalsIgnoreCase(computedFp)) {
            return new VerificationResult(false, false, false, computedFp,
                    "Vân tay khóa công khai (" + computedFp + ") không khớp với khóa ký (" + expectedFp + ").");
        }

        String payload = buildInvoiceSignaturePayload(item);
        boolean rsaValid = verifyRsaSha256(payload, item.digitalSignature(), base64PublicKey);
        if (!rsaValid) {
            return new VerificationResult(false, false, false, computedFp,
                    "Chữ ký số SHA256withRSA không hợp lệ hoặc dữ liệu hóa đơn đã bị thay đổi.");
        }

        boolean fileChecked = false;
        boolean fileMatched = true;
        if (optionalLocalPdfFile != null && optionalLocalPdfFile.isFile()) {
            fileChecked = true;
            try {
                String localSha = FileTransferClient.computeSha256Hex(optionalLocalPdfFile);
                fileMatched = !safeToken(item.pdfSha256()).isEmpty()
                        && localSha.equalsIgnoreCase(safeToken(item.pdfSha256()));
            } catch (Exception e) {
                fileMatched = false;
            }
            if (!fileMatched) {
                return new VerificationResult(false, true, false, computedFp,
                        "Chữ ký metadata hợp lệ nhưng tệp PDF cục bộ bị sai lệch SHA-256!");
            }
        }

        String summary = fileChecked
                ? "Hợp lệ (RSA-2048 • Khóa " + computedFp + " • Khớp 100% SHA-256 tệp PDF cục bộ)"
                : "Hợp lệ (RSA-2048 • Khóa " + computedFp + " • SHA256withRSA)";
        return new VerificationResult(true, fileChecked, fileMatched, computedFp, summary);
    }

    private static String safeToken(String val) {
        return val == null ? "" : val.trim();
    }
}
