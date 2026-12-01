package com.pulsedesk.network.extension

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.text.Normalizer
import java.util.Locale

/**
 * Mức độ cảnh báo của Module Kiểm duyệt & Bảo vệ Chuẩn mực Giao tiếp CSKH.
 */
enum class AdvisorySeverity {
    NONE,
    CAUTION,
    WARNING
}

/**
 * Kết quả phân tích nội dung trước khi gửi.
 * - Với Nhân viên / Quản trị: từ ngữ thiếu chuẩn mực sẽ bật `shouldBlockSend = true` để chặn gửi ngay lập tức.
 * - Với Khách hàng: không chặn gửi tin khiếu nại; chỉ cảnh báo an toàn OTP/số thẻ nhạy cảm (`CAUTION`).
 */
data class SafetyAdvisoryResult(
    val severity: AdvisorySeverity,
    val headline: String,
    val suggestion: String,
    val matchedKeywords: List<String> = emptyList(),
    val shouldBlockSend: Boolean = false,
    val isPredictionOnly: Boolean = true,
    val disclaimer: String = "Dự đoán / Gợi ý tự động",
    val usedFallback: Boolean = false
) {
    companion object {
        fun none(): SafetyAdvisoryResult = SafetyAdvisoryResult(
            severity = AdvisorySeverity.NONE,
            headline = "",
            suggestion = ""
        )

        fun fallbackSafe(): SafetyAdvisoryResult = SafetyAdvisoryResult(
            severity = AdvisorySeverity.NONE,
            headline = "",
            suggestion = "",
            isPredictionOnly = true,
            disclaimer = "Dịch vụ kiểm duyệt mở rộng tạm thời quá tải - tin nhắn chính vẫn hoạt động bình thường",
            usedFallback = true
        )
    }
}

/**
 * Module kiểm duyệt ngôn từ thiếu chuẩn mực & an toàn dữ liệu CSKH (hỗ trợ lọc NFC có dấu,
 * từ viết tắt không dấu, chống lặp ký tự như "nguuuu" và chống chèn dấu tách như "n.g.u", "d_m").
 */
object ChatSafetyExtensionModule {

    @Volatile
    var isExtensionEnabled: Boolean = true

    private val combiningMarks = Regex("""\p{InCombiningDiacriticalMarks}+""")
    private val tripleRepeat = Regex("""(\p{L})\1{2,}""")
    private val spacedObfuscation = Regex("""(?<![\p{L}\p{N}])(?:\p{L}[.\s_\-*]+){1,7}\p{L}(?![\p{L}\p{N}])""")

    private val severeNfcTerms = listOf(
        "địt mẹ", "đụ má", "đụ mẹ", "vãi lồn", "cái lồn", "con cặc", "óc chó", "chó chết", "đồ chó",
        "địt", "đụ", "lồn", "cặc", "buồi", "đéo", "đĩ"
    )

    private val insultNfcTerms = listOf(
        "ngu dốt", "ngu si", "dốt nát", "bố láo", "mất dạy", "vô học", "rác rưởi", "đồ tồi",
        "khốn nạn", "thằng ranh", "con điên", "điên khùng", "câm mồm", "im mồm", "biến đi",
        "đồ ngu", "vô trách nhiệm", "lừa đảo", "chậm như rùa", "óc trâu", "não cá",
        "ngu", "đần", "cút", "dốt"
    )

    private val severeAsciiTerms = listOf(
        "dit me", "du ma", "du me", "vai lon", "cai lon", "con cac", "oc cho", "cho chet",
        "dm", "dcm", "dkm", "dmm", "vcl", "vl", "clm", "wtf", "fuck", "shit", "bitch"
    )

    private val insultAsciiPhrases = listOf(
        "vo hoc", "mat day", "bo lao", "rac ruoi", "do toi", "khon nan",
        "ngu dot", "ngu si", "dot nat", "cam mom", "im mom", "do ngu",
        "vo trach nhiem", "cham nhu rua", "lua dao",
        "stupid", "idiot", "scam", "trash", "useless"
    )

    private val sensitivePattern = Regex("""\b(\d{12,19})\b""")
    private val secretHintKeywords = listOf("mật khẩu", "password", "mã otp", "otp là", "cvv")

    /**
     * Đánh giá đồng bộ (0ms) dùng trước khi nhấn Send / Enter để chặn ngay lập tức tin nhắn vi phạm của nhân viên.
     */
    fun evaluateSync(
        text: String,
        isCustomerRole: Boolean = false,
        isSupportChannel: Boolean = true
    ): SafetyAdvisoryResult {
        if (!isExtensionEnabled || text.isBlank()) {
            return SafetyAdvisoryResult.none()
        }

        // 1. Với Nhân viên / Quản trị: chặn gửi ngay nếu phát hiện từ ngữ thiếu chuẩn mực
        if (!isCustomerRole) {
            val matchedOffensive = detectOffensiveTerms(text)
            if (matchedOffensive.isNotEmpty()) {
                val scopeLabel = if (isSupportChannel) "giao tiếp khách hàng" else "trao đổi nội bộ"
                return SafetyAdvisoryResult(
                    severity = AdvisorySeverity.WARNING,
                    headline = "🚫 Đã chặn gửi: Phát hiện ngôn từ thiếu chuẩn mực trong $scopeLabel",
                    suggestion = suggestPoliteAlternative(text),
                    matchedKeywords = matchedOffensive,
                    shouldBlockSend = true,
                    isPredictionOnly = false,
                    disclaimer = "Bắt buộc chỉnh sửa hoặc dùng gợi ý viết lại lịch sự trước khi gửi"
                )
            }
        }

        // 2. Phát hiện lộ thông tin nhạy cảm (áp dụng cảnh báo nhẹ cho cả Nhân viên & Khách hàng)
        val normalized = text.lowercase(Locale.ROOT).trim()
        val hasSecretHint = secretHintKeywords.any { normalized.contains(it) }
        val hasLongCardDigits = sensitivePattern.containsMatchIn(normalized)
        if (hasSecretHint || hasLongCardDigits) {
            return SafetyAdvisoryResult(
                severity = AdvisorySeverity.CAUTION,
                headline = "Cảnh báo an toàn dữ liệu: Tin nhắn có dấu hiệu chứa thông tin nhạy cảm",
                suggestion = "Vì an toàn bảo mật, vui lòng chỉ cung cấp Mã đơn hàng (#9876 / #BH2026) và không gửi mật khẩu, mã OTP hay số thẻ qua khung chat.",
                matchedKeywords = if (hasLongCardDigits) listOf("Số thẻ/tài khoản dài") else listOf("OTP/Mật khẩu"),
                shouldBlockSend = false,
                isPredictionOnly = true
            )
        }

        return SafetyAdvisoryResult.none()
    }

    /**
     * Đánh giá bất đồng bộ khi đang gõ với giới hạn `timeoutMs`.
     */
    suspend fun evaluateMessageSafety(
        text: String,
        timeoutMs: Long = 500L,
        isCustomerRole: Boolean = false,
        isSupportChannel: Boolean = true,
        extraAnalyzer: (suspend (String) -> SafetyAdvisoryResult?)? = null
    ): SafetyAdvisoryResult {
        if (!isExtensionEnabled || text.isBlank()) {
            return SafetyAdvisoryResult.none()
        }

        val resultOrNull = runCatching {
            withTimeoutOrNull(timeoutMs) {
                withContext(Dispatchers.Default) {
                    val sync = evaluateSync(text, isCustomerRole, isSupportChannel)
                    if (sync.severity != AdvisorySeverity.NONE) {
                        sync
                    } else if (extraAnalyzer != null) {
                        extraAnalyzer(text)?.copy(isPredictionOnly = true) ?: SafetyAdvisoryResult.none()
                    } else {
                        SafetyAdvisoryResult.none()
                    }
                }
            }
        }.getOrNull()

        return resultOrNull ?: SafetyAdvisoryResult.fallbackSafe()
    }

    fun detectOffensiveTerms(text: String): List<String> {
        if (text.isBlank()) return emptyList()

        val nfcLower = Normalizer.normalize(text, Normalizer.Form.NFC).lowercase(Locale.ROOT).trim()
        val nfcCollapsed = tripleRepeat.replace(nfcLower, "$1")

        val ascii = toAsciiNormalized(nfcLower)
        val asciiCollapsed = tripleRepeat.replace(ascii, "$1")

        val deobfuscatedNfc = extractJoinedIsolatedRuns(nfcLower)
        val deobfuscatedAscii = extractJoinedIsolatedRuns(ascii)

        val nfcCandidates = buildList {
            add(nfcLower)
            if (nfcCollapsed != nfcLower) add(nfcCollapsed)
            addAll(deobfuscatedNfc)
        }
        val asciiCandidates = buildList {
            add(ascii)
            if (asciiCollapsed != ascii) add(asciiCollapsed)
            addAll(deobfuscatedAscii)
        }

        val matched = LinkedHashSet<String>()
        (severeNfcTerms + insultNfcTerms).forEach { term ->
            if (matchesAny(nfcCandidates, term)) matched.add(term)
        }
        (severeAsciiTerms + insultAsciiPhrases).forEach { term ->
            if (matchesAny(asciiCandidates, term)) matched.add(term)
        }
        return matched.toList()
    }

    fun suggestPoliteAlternative(originalText: String): String {
        val lower = toAsciiNormalized(originalText)
        return when {
            lower.contains("hoan tien") || lower.contains("thanh toan") || lower.contains("chuyen khoan") || lower.contains("tru tien") ->
                "Dạ em rất xin lỗi vì sự bất tiện liên quan đến giao dịch thanh toán ạ. Anh/chị vui lòng cung cấp mã đơn hàng để em kiểm tra đối soát và hỗ trợ mình ngay nhé!"
            lower.contains("giao") || lower.contains("ship") || lower.contains("van chuyen") || lower.contains("cham") || lower.contains("tre") ->
                "Dạ em xin lỗi anh/chị vì đơn hàng giao chậm hơn dự kiến ạ. Em sẽ kiểm tra hành trình vận chuyển và cập nhật lại ngay cho mình trong ít phút nhé!"
            lower.contains("bao hanh") || lower.contains("doi") || lower.contains("loi") || lower.contains("hong") ->
                "Dạ em rất tiếc về trải nghiệm chưa tốt với sản phẩm ạ. Anh/chị cho em xin thông tin đơn hàng để em hỗ trợ kiểm tra bảo hành/đổi mới cho mình ngay ạ!"
            lower.contains("don hang") || lower.contains("hoa don") || lower.contains("vat") ->
                "Dạ em đã tiếp nhận thông tin của anh/chị ạ. Để em kiểm tra chi tiết trên hệ thống và phản hồi chính xác ngay cho mình nhé!"
            else ->
                "Dạ em rất xin lỗi vì trải nghiệm chưa mong muốn của anh/chị ạ. Để em kiểm tra kỹ lại và hỗ trợ xử lý nhanh nhất cho mình nhé!"
        }
    }

    private fun matchesAny(candidates: List<String>, term: String): Boolean {
        val pattern = Regex("""(?<![\p{L}\p{N}])${Regex.escape(term)}(?![\p{L}\p{N}])""")
        return candidates.any { it.isNotBlank() && pattern.containsMatchIn(it) }
    }

    private fun extractJoinedIsolatedRuns(text: String): List<String> {
        return spacedObfuscation.findAll(text)
            .map { it.value.replace(Regex("""[^\p{L}\p{N}]+"""), "") }
            .filter { it.length >= 2 }
            .toList()
    }

    private fun toAsciiNormalized(input: String): String {
        if (input.isBlank()) return ""
        val decomposed = Normalizer.normalize(input, Normalizer.Form.NFD)
        val noMarks = combiningMarks.replace(decomposed, "")
        return noMarks.replace('\u0111', 'd').replace('\u0110', 'd')
            .lowercase(Locale.ROOT)
            .replace(Regex("[^a-z0-9]+"), " ")
            .trim()
    }
}
