package com.pulsedesk.model

data class RagCitation(
    val title: String,
    val section: String,
    val score: Float,
    val sourceType: String = "OFFICIAL_KB", // "OFFICIAL_KB" | "INHERITED_MEMORY"
    val contributorName: String = "",
    val memoryId: String = ""
)

data class AiAssistantMessage(
    val id: String,
    val isUser: Boolean,
    val text: String,
    val timestamp: String,
    val citations: List<RagCitation> = emptyList(),
    val confidenceScore: Double? = null,
    val routingDecision: String = "",
    val shouldHandoffToHuman: Boolean = false,
    val handoffSummary: String = "",
    val queryLogId: String = "",
    val feedbackState: String = "NONE", // "NONE" | "HELPFUL" | "UNHELPFUL"
    val inheritedSourceCount: Int = 0
)

data class CopilotSuggestionResult(
    val suggestion: String,
    val confidenceScore: Double = 0.0,
    val routingDecision: String = "",
    val citations: List<RagCitation> = emptyList(),
    val inheritedSourceCount: Int = 0,
    val sourceLabel: String = ""
)

data class OrgMemoryItem(
    val id: String,
    val canonicalQuestion: String,
    val verifiedAnswer: String,
    val category: String,
    val department: String,
    val tags: List<String>,
    val contributorId: String,
    val contributorName: String,
    val contributorRole: String,
    val sourceConversationId: String,
    val scope: String,
    val approvalStatus: String,
    val version: Int,
    val supersedesMemoryId: String,
    val conflictWithMemoryId: String,
    val conflictSimilarity: Double,
    val conflictOldQuestion: String = "",
    val conflictOldAnswer: String = "",
    val reuseCount: Int,
    val helpfulCount: Int,
    val unhelpfulCount: Int,
    val piiRedacted: Boolean,
    val reviewedBy: String,
    val updatedAt: String
)

data class ContributorStatDto(
    val contributorName: String,
    val role: String,
    val department: String,
    val approvedCount: Int,
    val totalReuses: Int,
    val helpfulCount: Int
)

data class KnowledgeGapDto(
    val question: String,
    val askCount: Int,
    val avgConfidence: Double,
    val lastAskedAt: String
)

data class OrgKnowledgeAnalytics(
    val totalMemories: Int = 0,
    val approvedMemories: Int = 0,
    val pendingReviewCount: Int = 0,
    val needsReviewCount: Int = 0,
    val supersededCount: Int = 0,
    val totalQueries: Int = 0,
    val autoAnsweredCount: Int = 0,
    val copilotAssistCount: Int = 0,
    val escalatedCount: Int = 0,
    val deflectionRatePercent: Double = 0.0,
    val helpfulFeedbackCount: Int = 0,
    val unhelpfulFeedbackCount: Int = 0,
    val satisfactionRatePercent: Double = 100.0,
    val topContributors: List<ContributorStatDto> = emptyList(),
    val knowledgeGaps: List<KnowledgeGapDto> = emptyList()
)

data class KnowledgePolishResult(
    val question: String,
    val answer: String,
    val category: String,
    val department: String,
    val tags: List<String>,
    val suggestedScope: String,
    val piiRedactedCount: Int = 0,
    val usedGemini: Boolean = false,
    val conflictId: String = "",
    val conflictSimilarity: Double = 0.0,
    val conflictQuestion: String = "",
    val conflictAnswer: String = ""
)

data class SimulationSourceItem(
    val id: String,
    val title: String,
    val category: String,
    val contributorName: String,
    val score: Double
)

data class KnowledgeSimulationResult(
    val answer: String,
    val confidenceScore: Double = 0.0,
    val routingDecision: String = "ESCALATED_TO_HUMAN",
    val shouldHandoffToHuman: Boolean = false,
    val isSecurityBlocked: Boolean = false,
    val matchedMemories: List<SimulationSourceItem> = emptyList(),
    val matchedDocs: List<SimulationSourceItem> = emptyList()
)

data class OfficialDocItem(
    val id: String,
    val title: String,
    val category: String,
    val content: String,
    val tags: List<String>,
    val internalOnly: Boolean,
    val source: String,
    val viewCount: Int = 0,
    val updatedAt: String = ""
)
