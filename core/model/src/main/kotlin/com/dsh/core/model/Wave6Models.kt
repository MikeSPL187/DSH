package com.dsh.core.model

import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.decodeFromJsonElement

const val DIRECT_HOST_ID = "direct-local"
const val INCOGNITO_HOST_ID = "incognito-ram"

@Serializable
enum class ChatMode {
    DIRECT,
    INCOGNITO,
    AGENT,
}

@Serializable
data class QuotedReply(
    val sourceMessageId: String,
    val authorLabel: String,
    val excerpt: String,
)

@Serializable
data class CitationSource(
    val index: Int,
    val url: String,
    val domain: String,
    val title: String,
    val snippet: String = "",
    val fetchedOk: Boolean = true,
)

@Serializable
enum class DeepResearchPhase {
    IDLE,
    DECOMPOSING,
    SEARCHING,
    READING,
    SYNTHESIZING,
    DONE,
    FAILED,
    CANCELLED,
}

@Serializable
data class DeepResearchProgress(
    val phase: DeepResearchPhase,
    val queries: List<String> = emptyList(),
    val completedSources: Int = 0,
    val totalSources: Int = 0,
    val activeDomains: List<String> = emptyList(),
    val message: String = "",
)

@Serializable
data class ArenaSlotState(
    val slotId: String,
    val modelLabel: String,
    val providerId: String,
    val modelId: String,
    val text: String = "",
    val reasoning: String = "",
    val streaming: Boolean = false,
    val elapsedMs: Long = 0L,
    val error: String? = null,
    val finished: Boolean = false,
)

@Serializable
data class ArenaComparisonState(
    val prompt: String,
    val slotA: ArenaSlotState,
    val slotB: ArenaSlotState,
    val selectedSlot: String? = null,
)

@Serializable
data class DataTableColumnStat(
    val column: String,
    val nonNullCount: Int,
    val distinctCount: Int,
    val min: Double? = null,
    val max: Double? = null,
    val mean: Double? = null,
)

@Serializable
data class DataTableChartSeries(
    val title: String,
    val labels: List<String>,
    val values: List<Double>,
    val kind: String = "bar",
)

@Serializable
data class DataTablePayload(
    val title: String,
    val columns: List<String>,
    val rows: List<List<String>>,
    val totalRows: Int,
    val stats: List<DataTableColumnStat> = emptyList(),
    val summary: String = "",
    val chartImagePath: String? = null,
    val chartSeries: DataTableChartSeries? = null,
)

@Serializable
data class GeneratedImageArtifact(
    val id: String,
    val prompt: String,
    val model: String,
    val localPath: String? = null,
    val inMemoryPngBase64: String? = null,
    val width: Int = 0,
    val height: Int = 0,
    val createdAt: Long = 0L,
)

@Serializable
data class ChatFolderInfo(
    val id: String,
    val name: String,
    val colorHex: String = "",
    val iconName: String = "folder",
    val sortOrder: Int = 0,
    val createdAt: Long = 0L,
)

@Serializable
data class BookmarkInfo(
    val hostId: String,
    val sessionId: String,
    val messageId: String,
    val sessionTitle: String,
    val excerpt: String,
    val role: String,
    val createdAt: Long,
)

@Serializable
data class FtsSearchHit(
    val hostId: String,
    val sessionId: String,
    val messageId: String,
    val role: String,
    val snippet: String,
)

@Serializable
data class BranchResolvedMessage(
    val message: ChatMessage,
    val branchIndex: Int,
    val siblingCount: Int,
    val siblingMessageIds: List<String>,
    val parentKey: String,
)

/** Безопасная сериализация и разбор карточек Wave 6 через [parseBoundedJson]. */
object Wave6CardCodec {
    const val CARD_CITATIONS = "citations"
    const val CARD_DATA_TABLE = "data_table"
    const val CARD_GENERATED_IMAGE = "generated_image"
    const val CARD_NEEDS_LINUX = "needs_linux_python"

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    fun encodeCitations(sources: List<CitationSource>): String = json.encodeToString(sources)

    fun decodeCitations(raw: String?): List<CitationSource> {
        if (raw.isNullOrBlank()) return emptyList()
        return runCatching {
            val element = json.parseBoundedJson(raw)
            json.decodeFromJsonElement<List<CitationSource>>(element)
        }.getOrDefault(emptyList())
    }

    fun encodeDataTable(payload: DataTablePayload): String = json.encodeToString(payload)

    fun decodeDataTable(raw: String?): DataTablePayload? {
        if (raw.isNullOrBlank()) return null
        return runCatching {
            val element = json.parseBoundedJson(raw)
            json.decodeFromJsonElement<DataTablePayload>(element)
        }.getOrNull()
    }

    fun encodeGeneratedImage(artifact: GeneratedImageArtifact): String = json.encodeToString(artifact)

    fun decodeGeneratedImage(raw: String?): GeneratedImageArtifact? {
        if (raw.isNullOrBlank()) return null
        return runCatching {
            val element = json.parseBoundedJson(raw)
            json.decodeFromJsonElement<GeneratedImageArtifact>(element)
        }.getOrNull()
    }

    fun encodeQuote(quote: QuotedReply): String = json.encodeToString(quote)

    fun decodeQuote(raw: String?): QuotedReply? {
        if (raw.isNullOrBlank()) return null
        return runCatching {
            val element = json.parseBoundedJson(raw)
            json.decodeFromJsonElement<QuotedReply>(element)
        }.getOrNull()
    }

    fun encodeQuickPrompts(chips: List<QuickPromptChip>): String = json.encodeToString(chips)

    fun decodeQuickPrompts(raw: String?): List<QuickPromptChip>? {
        if (raw.isNullOrBlank()) return null
        return runCatching {
            val element = json.parseBoundedJson(raw)
            json.decodeFromJsonElement<List<QuickPromptChip>>(element)
        }.getOrNull()
    }
}

/** Настраиваемый быстрый чип-промпт над полем ввода чата. */
@Serializable
data class QuickPromptChip(
    val id: String,
    val label: String,
    val prompt: String,
    val enabled: Boolean = true,
)
