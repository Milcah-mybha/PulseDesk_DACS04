package com.pulsedesk.network

import com.pulsedesk.model.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.URI
import java.net.URLEncoder
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.charset.StandardCharsets
import java.time.Duration

data class AiQueryResult(
    val success: Boolean,
    val answer: String,
    val citations: List<RagCitation> = emptyList(),
    val isSecurityBlocked: Boolean = false,
    val sha256Digest: String? = null,
    val source: String = "BACKEND_RAG",
    val confidenceScore: Double = 0.0,
    val routingDecision: String = "AUTO_ANSWERED",
    val shouldHandoffToHuman: Boolean = false,
    val handoffSummary: String = "",
    val queryLogId: String = "",
    val inheritedSourceCount: Int = 0
)

/**
 * Client tương tác hai chiều với Hệ thống AI Hybrid RAG Kế thừa Tri thức Toàn Tổ chức & Google Gemini.
 */
object PulseAiApiClient {

    private val API_ROOT: String
        get() = ServerEndpointConfig.apiRoot
    private val BACKEND_URL: String
        get() = "${ServerEndpointConfig.apiRoot}/ai/query"

    private val httpClient = HttpClient.newBuilder()
        .connectTimeout(Duration.ofSeconds(6))
        .build()

    private fun HttpRequest.Builder.withAuthHeader(): HttpRequest.Builder {
        val token = PulseAuthApiClient.currentAuthToken?.trim()
        if (!token.isNullOrEmpty()) {
            header("Authorization", "Bearer $token")
        }
        return this
    }

    /**
     * Gửi câu hỏi (kèm lịch sử hội thoại nhiều lượt) tới Backend Hybrid RAG + Kế thừa Tri thức Tổ chức.
     */
    suspend fun askGemini(
        question: String,
        userRole: String = "ADMIN",
        userId: String = "user_desktop",
        chatHistory: List<Pair<Boolean, String>> = emptyList()
    ): AiQueryResult = withContext(Dispatchers.IO) {
        try {
            EmbeddedServerManager.awaitHttpReady(timeoutMs = 4_000L)
            val backendResult = queryBackendRag(question, userRole, userId, chatHistory)
            if (backendResult != null) {
                return@withContext backendResult
            }
        } catch (e: Exception) {
            return@withContext AiQueryResult(
                success = false,
                answer = "Xin lỗi, hiện không thể kết nối đến Trợ lý AI Backend: ${e.message}. Vui lòng kiểm tra Backend Server và thử lại sau.",
                source = "ERROR",
                shouldHandoffToHuman = true,
                handoffSummary = "Khách cần hỗ trợ: $question"
            )
        }

        AiQueryResult(
            success = false,
            answer = "Trợ lý AI Backend hiện chưa sẵn sàng phản hồi. Vui lòng thử lại sau giây lát.",
            source = "ERROR",
            shouldHandoffToHuman = true,
            handoffSummary = "Khách cần hỗ trợ: $question"
        )
    }

    /**
     * Sinh gợi ý AI Copilot kế thừa kinh nghiệm đồng nghiệp trong toàn tổ chức.
     */
    suspend fun generateCopilotAssist(
        conversationId: String,
        customerMessage: String,
        ticketTopic: String = "CSKH",
        userRole: String = "STAFF",
        userId: String = "staff_desktop"
    ): CopilotSuggestionResult = withContext(Dispatchers.IO) {
        try {
            if (EmbeddedServerManager.awaitHttpReady(timeoutMs = 2_500L)) {
                val jsonBody = JSONObject().apply {
                    put("conversationId", conversationId)
                    put("customerMessage", customerMessage)
                    put("ticketTopic", ticketTopic)
                    put("role", userRole)
                    put("userId", userId)
                }
                val request = HttpRequest.newBuilder()
                    .uri(URI.create("$API_ROOT/ai/copilot-suggest"))
                    .header("Content-Type", "application/json")
                    .withAuthHeader()
                    .timeout(Duration.ofSeconds(8))
                    .POST(HttpRequest.BodyPublishers.ofString(jsonBody.toString()))
                    .build()

                val response = httpClient.send(request, HttpResponse.BodyHandlers.ofString())
                if (response.statusCode() == 200) {
                    val json = JSONObject(response.body())
                    val suggestion = json.optString("suggestion", "").trim()
                    val citations = parseCitations(json.optJSONArray("citations"))
                    val confidence = json.optDouble("confidenceScore", 0.0)
                    val routing = json.optString("routingDecision", "")
                    val inheritedCount = json.optInt("inheritedSourceCount", 0)
                    val topCitation = citations.firstOrNull()
                    val sourceLabel = when {
                        topCitation != null && topCitation.sourceType == "INHERITED_MEMORY" ->
                            "🧠 Kế thừa: ${topCitation.contributorName.ifBlank { topCitation.section }} (${(topCitation.score * 100).toInt()}%)"
                        topCitation != null && confidence >= 0.38 ->
                            "📘 Chính sách: ${topCitation.title} (${(topCitation.score * 100).toInt()}%)"
                        else -> ""
                    }
                    if (suggestion.isNotBlank()) {
                        return@withContext CopilotSuggestionResult(
                            suggestion = suggestion,
                            confidenceScore = confidence,
                            routingDecision = routing,
                            citations = citations,
                            inheritedSourceCount = inheritedCount,
                            sourceLabel = sourceLabel
                        )
                    }
                }
            }
        } catch (_: Exception) {}

        CopilotSuggestionResult(suggestion = "Dạ em đã nhận được thông tin, em sẽ kiểm tra ngay cho quý khách ạ!")
    }

    suspend fun submitAiFeedback(queryLogId: String, helpful: Boolean): Boolean = withContext(Dispatchers.IO) {
        if (queryLogId.isBlank()) return@withContext false
        try {
            val body = JSONObject().put("queryLogId", queryLogId).put("helpful", helpful)
            val req = HttpRequest.newBuilder()
                .uri(URI.create("$API_ROOT/ai/feedback"))
                .header("Content-Type", "application/json")
                .withAuthHeader()
                .timeout(Duration.ofSeconds(5))
                .POST(HttpRequest.BodyPublishers.ofString(body.toString()))
                .build()
            val res = httpClient.send(req, HttpResponse.BodyHandlers.ofString())
            res.statusCode() == 200
        } catch (_: Exception) {
            false
        }
    }

    suspend fun rewritePoliteMessage(rawText: String): String? = withContext(Dispatchers.IO) {
        val cleaned = rawText.trim()
        if (cleaned.isBlank()) return@withContext null
        try {
            val payload = JSONObject().put("text", cleaned)
            val req = HttpRequest.newBuilder()
                .uri(URI.create("$API_ROOT/ai/rewrite-polite"))
                .header("Content-Type", "application/json")
                .withAuthHeader()
                .timeout(Duration.ofSeconds(8))
                .POST(HttpRequest.BodyPublishers.ofString(payload.toString()))
                .build()
            val res = httpClient.send(req, HttpResponse.BodyHandlers.ofString())
            if (res.statusCode() == 200) {
                JSONObject(res.body()).optString("rewritten", "").trim().ifBlank { null }
            } else {
                null
            }
        } catch (_: Exception) {
            null
        }
    }

    suspend fun fetchOrgMemories(status: String = "ALL", role: String = "STAFF"): List<OrgMemoryItem> = withContext(Dispatchers.IO) {
        try {
            if (!EmbeddedServerManager.awaitHttpReady(timeoutMs = 3_000L)) return@withContext emptyList()
            val encodedStatus = URLEncoder.encode(status, StandardCharsets.UTF_8)
            val encodedRole = URLEncoder.encode(role, StandardCharsets.UTF_8)
            val req = HttpRequest.newBuilder()
                .uri(URI.create("$API_ROOT/org-knowledge?status=$encodedStatus&role=$encodedRole"))
                .withAuthHeader()
                .timeout(Duration.ofSeconds(5))
                .GET()
                .build()
            val res = httpClient.send(req, HttpResponse.BodyHandlers.ofString())
            if (res.statusCode() != 200) return@withContext emptyList()
            val json = JSONObject(res.body())
            val arr = json.optJSONArray("items") ?: return@withContext emptyList()
            buildList {
                for (i in 0 until arr.length()) {
                    arr.optJSONObject(i)?.let { add(parseMemoryItem(it)) }
                }
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    suspend fun captureManualMemory(
        question: String,
        answer: String,
        category: String = "",
        department: String = "",
        scope: String = "PUBLIC_CUSTOMER",
        contributorId: String,
        contributorName: String,
        contributorRole: String,
        sourceConversationId: String = "",
        sourceMessageId: String = ""
    ): Pair<OrgMemoryItem?, String?> = withContext(Dispatchers.IO) {
        try {
            if (!EmbeddedServerManager.awaitHttpReady(timeoutMs = 4_000L)) {
                return@withContext null to "Backend Server chưa sẵn sàng."
            }
            val body = JSONObject().apply {
                put("question", question)
                put("answer", answer)
                put("category", category)
                put("department", department)
                put("scope", scope)
                put("contributorId", contributorId)
                put("contributorName", contributorName)
                put("contributorRole", contributorRole)
                put("sourceConversationId", sourceConversationId)
                put("sourceMessageId", sourceMessageId)
            }
            val req = HttpRequest.newBuilder()
                .uri(URI.create("$API_ROOT/org-knowledge/capture"))
                .header("Content-Type", "application/json")
                .withAuthHeader()
                .timeout(Duration.ofSeconds(8))
                .POST(HttpRequest.BodyPublishers.ofString(body.toString()))
                .build()
            val res = httpClient.send(req, HttpResponse.BodyHandlers.ofString())
            val resJson = runCatching { JSONObject(res.body()) }.getOrNull()
            if (res.statusCode() == 200 && resJson?.optString("status") == "SUCCESS") {
                val itemObj = resJson.optJSONObject("item")
                return@withContext (itemObj?.let { parseMemoryItem(it) }) to null
            }
            null to (resJson?.optString("error")?.ifBlank { null } ?: "Không thể lưu tri thức (HTTP ${res.statusCode()}).")
        } catch (e: Exception) {
            null to "Lỗi kết nối khi lưu tri thức: ${e.message}"
        }
    }

    suspend fun reviewOrgMemory(
        id: String,
        action: String,
        reviewerRole: String,
        reviewerName: String,
        question: String? = null,
        answer: String? = null,
        category: String? = null,
        scope: String? = null
    ): Pair<Boolean, String> = withContext(Dispatchers.IO) {
        try {
            val body = JSONObject().apply {
                put("action", action)
                put("reviewerRole", reviewerRole)
                put("reviewerName", reviewerName)
                if (question != null) put("question", question)
                if (answer != null) put("answer", answer)
                if (category != null) put("category", category)
                if (scope != null) put("scope", scope)
            }
            val req = HttpRequest.newBuilder()
                .uri(URI.create("$API_ROOT/org-knowledge/${URLEncoder.encode(id, StandardCharsets.UTF_8)}/review"))
                .header("Content-Type", "application/json")
                .withAuthHeader()
                .timeout(Duration.ofSeconds(8))
                .POST(HttpRequest.BodyPublishers.ofString(body.toString()))
                .build()
            val res = httpClient.send(req, HttpResponse.BodyHandlers.ofString())
            val json = runCatching { JSONObject(res.body()) }.getOrNull()
            if (res.statusCode() == 200 && json?.optString("status") == "SUCCESS") {
                true to "Đã cập nhật trạng thái tri thức thành công!"
            } else {
                false to (json?.optString("error")?.ifBlank { null } ?: "Thao tác duyệt thất bại.")
            }
        } catch (e: Exception) {
            false to "Lỗi kết nối: ${e.message}"
        }
    }

    suspend fun importOfficialKnowledgeDoc(
        title: String,
        category: String,
        content: String,
        tags: List<String>,
        internalOnly: Boolean,
        role: String,
        authorName: String
    ): Pair<Boolean, Int> = withContext(Dispatchers.IO) {
        try {
            if (!EmbeddedServerManager.awaitHttpReady(timeoutMs = 3_000L)) return@withContext false to 0
            val body = JSONObject().apply {
                put("title", title)
                put("category", category)
                put("content", content)
                put("tags", JSONArray(tags))
                put("internalOnly", internalOnly)
                put("role", role)
                put("authorName", authorName)
            }
            val req = HttpRequest.newBuilder()
                .uri(URI.create("$API_ROOT/org-knowledge/import-doc"))
                .header("Content-Type", "application/json")
                .withAuthHeader()
                .timeout(Duration.ofSeconds(10))
                .POST(HttpRequest.BodyPublishers.ofString(body.toString()))
                .build()
            val res = httpClient.send(req, HttpResponse.BodyHandlers.ofString())
            if (res.statusCode() == 200) {
                val json = JSONObject(res.body())
                return@withContext true to json.optInt("chunkCount", 1)
            }
            false to 0
        } catch (_: Exception) {
            false to 0
        }
    }

    suspend fun fetchOrgAnalytics(): OrgKnowledgeAnalytics? = withContext(Dispatchers.IO) {
        try {
            if (!EmbeddedServerManager.awaitHttpReady(timeoutMs = 3_000L)) return@withContext null
            val req = HttpRequest.newBuilder()
                .uri(URI.create("$API_ROOT/org-knowledge/analytics"))
                .withAuthHeader()
                .timeout(Duration.ofSeconds(5))
                .GET()
                .build()
            val res = httpClient.send(req, HttpResponse.BodyHandlers.ofString())
            if (res.statusCode() != 200) return@withContext null
            val json = JSONObject(res.body())
            val contribArr = json.optJSONArray("topContributors") ?: JSONArray()
            val contributors = buildList {
                for (i in 0 until contribArr.length()) {
                    val o = contribArr.optJSONObject(i) ?: continue
                    add(
                        ContributorStatDto(
                            contributorName = o.optString("contributorName", ""),
                            role = o.optString("role", "STAFF"),
                            department = o.optString("department", ""),
                            approvedCount = o.optInt("approvedCount", 0),
                            totalReuses = o.optInt("totalReuses", 0),
                            helpfulCount = o.optInt("helpfulCount", 0)
                        )
                    )
                }
            }
            val gapsArr = json.optJSONArray("knowledgeGaps") ?: JSONArray()
            val gaps = buildList {
                for (i in 0 until gapsArr.length()) {
                    val o = gapsArr.optJSONObject(i) ?: continue
                    add(
                        KnowledgeGapDto(
                            question = o.optString("question", ""),
                            askCount = o.optInt("askCount", 0),
                            avgConfidence = o.optDouble("avgConfidence", 0.0),
                            lastAskedAt = o.optString("lastAskedAt", "")
                        )
                    )
                }
            }
            OrgKnowledgeAnalytics(
                totalMemories = json.optInt("totalMemories", 0),
                approvedMemories = json.optInt("approvedMemories", 0),
                pendingReviewCount = json.optInt("pendingReviewCount", 0),
                needsReviewCount = json.optInt("needsReviewCount", 0),
                supersededCount = json.optInt("supersededCount", 0),
                totalQueries = json.optInt("totalQueries", 0),
                autoAnsweredCount = json.optInt("autoAnsweredCount", 0),
                copilotAssistCount = json.optInt("copilotAssistCount", 0),
                escalatedCount = json.optInt("escalatedCount", 0),
                deflectionRatePercent = json.optDouble("deflectionRatePercent", 0.0),
                helpfulFeedbackCount = json.optInt("helpfulFeedbackCount", 0),
                unhelpfulFeedbackCount = json.optInt("unhelpfulFeedbackCount", 0),
                satisfactionRatePercent = json.optDouble("satisfactionRatePercent", 100.0),
                topContributors = contributors,
                knowledgeGaps = gaps
            )
        } catch (_: Exception) {
            null
        }
    }

    suspend fun polishOrgMemory(
        question: String,
        answer: String,
        category: String = "",
        excludeId: String = ""
    ): KnowledgePolishResult? = withContext(Dispatchers.IO) {
        try {
            if (!EmbeddedServerManager.awaitHttpReady(timeoutMs = 3_000L)) return@withContext null
            val body = JSONObject().apply {
                put("question", question)
                put("answer", answer)
                put("category", category)
                put("excludeId", excludeId)
            }
            val req = HttpRequest.newBuilder()
                .uri(URI.create("$API_ROOT/org-knowledge/polish"))
                .header("Content-Type", "application/json")
                .withAuthHeader()
                .timeout(Duration.ofSeconds(8))
                .POST(HttpRequest.BodyPublishers.ofString(body.toString()))
                .build()
            val res = httpClient.send(req, HttpResponse.BodyHandlers.ofString())
            if (res.statusCode() != 200) return@withContext null
            val json = JSONObject(res.body())
            val tagsArr = json.optJSONArray("tags") ?: JSONArray()
            val tags = buildList {
                for (i in 0 until tagsArr.length()) {
                    val t = tagsArr.optString(i, "").trim()
                    if (t.isNotEmpty()) add(t)
                }
            }
            KnowledgePolishResult(
                question = json.optString("question", question),
                answer = json.optString("answer", answer),
                category = json.optString("category", category),
                department = json.optString("department", "Bộ phận CSKH"),
                tags = tags,
                suggestedScope = json.optString("suggestedScope", "PUBLIC_CUSTOMER"),
                piiRedactedCount = json.optInt("piiRedactedCount", 0),
                usedGemini = json.optBoolean("usedGemini", false),
                conflictId = json.optString("conflictId", ""),
                conflictSimilarity = json.optDouble("conflictSimilarity", 0.0),
                conflictQuestion = json.optString("conflictQuestion", ""),
                conflictAnswer = json.optString("conflictAnswer", "")
            )
        } catch (_: Exception) {
            null
        }
    }

    suspend fun simulateOrgKnowledge(
        question: String,
        asCustomer: Boolean = true
    ): KnowledgeSimulationResult? = withContext(Dispatchers.IO) {
        try {
            if (!EmbeddedServerManager.awaitHttpReady(timeoutMs = 3_000L)) return@withContext null
            val body = JSONObject().apply {
                put("question", question)
                put("simulateRole", if (asCustomer) "CUSTOMER" else "STAFF")
            }
            val req = HttpRequest.newBuilder()
                .uri(URI.create("$API_ROOT/org-knowledge/simulate"))
                .header("Content-Type", "application/json")
                .withAuthHeader()
                .timeout(Duration.ofSeconds(14))
                .POST(HttpRequest.BodyPublishers.ofString(body.toString()))
                .build()
            val res = httpClient.send(req, HttpResponse.BodyHandlers.ofString())
            if (res.statusCode() != 200) return@withContext null
            val json = JSONObject(res.body())
            fun parseSources(arr: JSONArray?): List<SimulationSourceItem> {
                if (arr == null) return emptyList()
                return buildList {
                    for (i in 0 until arr.length()) {
                        val o = arr.optJSONObject(i) ?: continue
                        add(
                            SimulationSourceItem(
                                id = o.optString("id", ""),
                                title = o.optString("title", ""),
                                category = o.optString("category", ""),
                                contributorName = o.optString("contributorName", ""),
                                score = o.optDouble("score", 0.0)
                            )
                        )
                    }
                }
            }
            KnowledgeSimulationResult(
                answer = json.optString("answer", ""),
                confidenceScore = json.optDouble("confidenceScore", 0.0),
                routingDecision = json.optString("routingDecision", "ESCALATED_TO_HUMAN"),
                shouldHandoffToHuman = json.optBoolean("shouldHandoffToHuman", false),
                isSecurityBlocked = json.optBoolean("isSecurityBlocked", false),
                matchedMemories = parseSources(json.optJSONArray("matchedMemories")),
                matchedDocs = parseSources(json.optJSONArray("matchedDocs"))
            )
        } catch (_: Exception) {
            null
        }
    }

    suspend fun fetchOfficialDocs(): List<OfficialDocItem> = withContext(Dispatchers.IO) {
        try {
            if (!EmbeddedServerManager.awaitHttpReady(timeoutMs = 3_000L)) return@withContext emptyList()
            val req = HttpRequest.newBuilder()
                .uri(URI.create("$API_ROOT/org-knowledge/docs"))
                .withAuthHeader()
                .timeout(Duration.ofSeconds(5))
                .GET()
                .build()
            val res = httpClient.send(req, HttpResponse.BodyHandlers.ofString())
            if (res.statusCode() != 200) return@withContext emptyList()
            val arr = JSONObject(res.body()).optJSONArray("items") ?: return@withContext emptyList()
            buildList {
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val tagsArr = o.optJSONArray("tags") ?: JSONArray()
                    val tags = buildList {
                        for (j in 0 until tagsArr.length()) {
                            val t = tagsArr.optString(j, "").trim()
                            if (t.isNotEmpty()) add(t)
                        }
                    }
                    add(
                        OfficialDocItem(
                            id = o.optString("id", ""),
                            title = o.optString("title", ""),
                            category = o.optString("category", "Quy chuẩn SME"),
                            content = o.optString("content", ""),
                            tags = tags,
                            internalOnly = o.optBoolean("internalOnly", false),
                            source = o.optString("source", "Tài liệu SME"),
                            viewCount = o.optInt("viewCount", 0),
                            updatedAt = o.optString("updatedAt", "")
                        )
                    )
                }
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    suspend fun deleteOfficialDoc(id: String): Boolean = withContext(Dispatchers.IO) {
        if (id.isBlank()) return@withContext false
        try {
            val encodedId = URLEncoder.encode(id, StandardCharsets.UTF_8)
            val req = HttpRequest.newBuilder()
                .uri(URI.create("$API_ROOT/org-knowledge/docs/$encodedId"))
                .withAuthHeader()
                .timeout(Duration.ofSeconds(5))
                .DELETE()
                .build()
            val res = httpClient.send(req, HttpResponse.BodyHandlers.ofString())
            res.statusCode() == 200
        } catch (_: Exception) {
            false
        }
    }

    private fun queryBackendRag(
        question: String,
        userRole: String,
        userId: String,
        chatHistory: List<Pair<Boolean, String>>
    ): AiQueryResult? {
        val historyJson = JSONArray()
        chatHistory.takeLast(6).forEach { (isUser, text) ->
            if (text.isNotBlank()) {
                historyJson.put(
                    JSONObject()
                        .put("role", if (isUser) "user" else "model")
                        .put("text", text)
                )
            }
        }

        val jsonBody = JSONObject().apply {
            put("question", question)
            put("role", userRole)
            put("userId", userId)
            put("mode", "CHATBOT")
            put("history", historyJson)
        }

        val request = HttpRequest.newBuilder()
            .uri(URI.create(BACKEND_URL))
            .header("Content-Type", "application/json")
            .withAuthHeader()
            .timeout(Duration.ofSeconds(12))
            .POST(HttpRequest.BodyPublishers.ofString(jsonBody.toString()))
            .build()

        val response = httpClient.send(request, HttpResponse.BodyHandlers.ofString())
        if (response.statusCode() == 200) {
            val json = JSONObject(response.body())
            val answer = json.optString("answer", "")
            val isBlocked = json.optBoolean("isSecurityBlocked", false)
            val sha = json.optString("sha256Digest", null)
            val citationsList = parseCitations(json.optJSONArray("citations"))

            return AiQueryResult(
                success = true,
                answer = answer,
                citations = citationsList,
                isSecurityBlocked = isBlocked,
                sha256Digest = sha,
                source = "BACKEND_RAG",
                confidenceScore = json.optDouble("confidenceScore", 0.0),
                routingDecision = json.optString("routingDecision", "AUTO_ANSWERED"),
                shouldHandoffToHuman = json.optBoolean("shouldHandoffToHuman", false),
                handoffSummary = json.optString("handoffSummary", ""),
                queryLogId = json.optString("queryLogId", ""),
                inheritedSourceCount = json.optInt("inheritedSourceCount", 0)
            )
        }
        val errJson = runCatching { JSONObject(response.body()) }.getOrNull()
        val errMsg = errJson?.optString("error")?.ifBlank { null }
            ?: "Trợ lý AI Backend trả về mã HTTP ${response.statusCode()}."
        return AiQueryResult(
            success = false,
            answer = errMsg,
            source = "ERROR",
            shouldHandoffToHuman = true,
            handoffSummary = "Khách cần hỗ trợ: $question"
        )
    }

    private fun parseCitations(citationsArray: JSONArray?): List<RagCitation> {
        if (citationsArray == null) return emptyList()
        return buildList {
            for (i in 0 until citationsArray.length()) {
                val item = citationsArray.optJSONObject(i) ?: continue
                add(
                    RagCitation(
                        title = item.optString("title", "Tài liệu quy chuẩn PulseDesk"),
                        section = item.optString("category", "Chính sách SME"),
                        score = item.optDouble("score", 0.90).toFloat(),
                        sourceType = item.optString("sourceType", "OFFICIAL_KB"),
                        contributorName = item.optString("contributorName", ""),
                        memoryId = item.optString("memoryId", "")
                    )
                )
            }
        }
    }

    private fun parseMemoryItem(obj: JSONObject): OrgMemoryItem {
        val tagsArr = obj.optJSONArray("tags") ?: JSONArray()
        val tags = buildList {
            for (i in 0 until tagsArr.length()) {
                val t = tagsArr.optString(i, "").trim()
                if (t.isNotEmpty()) add(t)
            }
        }
        return OrgMemoryItem(
            id = obj.optString("id", ""),
            canonicalQuestion = obj.optString("canonicalQuestion", ""),
            verifiedAnswer = obj.optString("verifiedAnswer", ""),
            category = obj.optString("category", "Tư vấn CSKH"),
            department = obj.optString("department", "Bộ phận CSKH"),
            tags = tags,
            contributorId = obj.optString("contributorId", ""),
            contributorName = obj.optString("contributorName", "Tư vấn viên"),
            contributorRole = obj.optString("contributorRole", "STAFF"),
            sourceConversationId = obj.optString("sourceConversationId", ""),
            scope = obj.optString("scope", "PUBLIC_CUSTOMER"),
            approvalStatus = obj.optString("approvalStatus", "PENDING_REVIEW"),
            version = obj.optInt("version", 1),
            supersedesMemoryId = obj.optString("supersedesMemoryId", ""),
            conflictWithMemoryId = obj.optString("conflictWithMemoryId", ""),
            conflictSimilarity = obj.optDouble("conflictSimilarity", 0.0),
            conflictOldQuestion = obj.optString("conflictOldQuestion", ""),
            conflictOldAnswer = obj.optString("conflictOldAnswer", ""),
            reuseCount = obj.optInt("reuseCount", 0),
            helpfulCount = obj.optInt("helpfulCount", 0),
            unhelpfulCount = obj.optInt("unhelpfulCount", 0),
            piiRedacted = obj.optBoolean("piiRedacted", true),
            reviewedBy = obj.optString("reviewedBy", ""),
            updatedAt = obj.optString("updatedAt", "")
        )
    }
}
