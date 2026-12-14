package com.dsh.feature.chat

import androidx.compose.runtime.Immutable
import com.dsh.core.model.ArenaComparisonState
import com.dsh.core.model.BranchResolvedMessage
import com.dsh.core.model.ChatMessage
import com.dsh.core.model.ChatMode
import com.dsh.core.model.CitationSource
import com.dsh.core.model.DataTablePayload
import com.dsh.core.model.DeepResearchProgress
import com.dsh.core.model.GeneratedImageArtifact
import com.dsh.core.model.QuickPromptChip
import com.dsh.core.model.QuotedReply

/**
 * Агрегированное состояние Wave 6 для [ModernChatScreen] (Direct/Incognito/Agent, Search/Deep Research,
 * Arena, цитаты, ветвление, поиск по чату, закладки, таблицы Data Interpreter и генерация картинок).
 */
@Immutable
data class ChatWave6State(
    val chatMode: ChatMode = ChatMode.AGENT,
    val isCodingMode: Boolean = true,
    val canEscalateToAgent: Boolean = false,
    val activeQuote: QuotedReply? = null,
    val searchOpen: Boolean = false,
    val searchQuery: String = "",
    val bookmarkedMessageIds: Set<String> = emptySet(),
    val branchesByMessageId: Map<String, BranchResolvedMessage> = emptyMap(),
    val deepResearchProgress: DeepResearchProgress? = null,
    val webSearchEnabled: Boolean = false,
    val deepResearchEnabled: Boolean = false,
    val arenaState: ArenaComparisonState? = null,
    val pendingImageGen: Boolean = false,
    val dataTables: Map<String, DataTablePayload> = emptyMap(),
    val needsLinuxDataInterpreter: Boolean = false,
    val citationsByMessageId: Map<String, List<CitationSource>> = emptyMap(),
    val generatedImagesByMessageId: Map<String, List<GeneratedImageArtifact>> = emptyMap(),
    val outlineOpenTick: Int = 0,
    val scrollToMessageId: String? = null,
    val incognitoHasData: Boolean = false,
    val voiceDuplexActive: Boolean = false,
    val voiceDuplexSpeaking: Boolean = false,
    val voiceDuplexAvailable: Boolean = true,
    val voiceLevel: Float = 0f,
    val voiceTranscribing: Boolean = false,
    val quickPromptsEnabled: Boolean = true,
    val quickPromptChips: List<QuickPromptChip> = emptyList(),
    val lspErrorCount: Int = 0,
    val escalatingToAgent: Boolean = false,
    val analyzingAttachment: Boolean = false,
) {
    val isIncognito: Boolean get() = chatMode == ChatMode.INCOGNITO
}

/**
 * Обработчики действий Wave 6 для [ModernChatScreen] (все имеют пустые значения по умолчанию для обратной совместимости).
 */
@Immutable
data class ChatWave6Actions(
    val onSelectChatMode: (ChatMode) -> Unit = {},
    val onMarkupAttachment: (ChatAttachment) -> Unit = {},
    val onMarkupExported: (bytes: ByteArray, sourceAttachment: ChatAttachment?, sourceArtifact: GeneratedImageArtifact?) -> Unit = { _, _, _ -> },
    val onEscalateToAgent: () -> Unit = {},
    val onClearIncognito: () -> Unit = {},
    val onOpenSourceUrl: (String) -> Unit = {},
    val onOpenOutline: () -> Unit = {},
    val onToggleSearch: () -> Unit = {},
    val onSearchQueryChange: (String) -> Unit = {},
    val onToggleIncognito: () -> Unit = {},
    val onToggleWebSearch: () -> Unit = {},
    val onToggleDeepResearch: () -> Unit = {},
    val onCancelDeepResearch: () -> Unit = {},
    val onStartArena: (providerId: String, modelId: String, modelLabel: String, promptOverride: String?) -> Unit = { _, _, _, _ -> },
    val onSelectArenaWinner: (slotId: String) -> Unit = {},
    val onGenerateImage: (prompt: String) -> Unit = {},
    val onSubmitImageEdit: (artifact: GeneratedImageArtifact, prompt: String) -> Unit = { _, _ -> },
    val onAnalyzeAttachment: (ChatAttachment) -> Unit = {},
    val onInstallLinux: () -> Unit = {},
    val onSaveGeneratedImageToGallery: (GeneratedImageArtifact) -> Unit = {},
    val onEditGeneratedImage: (GeneratedImageArtifact) -> Unit = {},
    val onRegenerateImage: (GeneratedImageArtifact) -> Unit = {},
    val onMarkupGeneratedImage: (GeneratedImageArtifact) -> Unit = {},
    val onSelectBranch: (messageId: String, branchIndex: Int) -> Unit = { _, _ -> },
    val onRegenerateAssistant: (ChatMessage) -> Unit = {},
    val onEditUserMessageBranch: (ChatMessage, String) -> Unit = { _, _ -> },
    val onToggleBookmark: (ChatMessage) -> Unit = {},
    val onQuoteSelection: (QuotedReply?) -> Unit = {},
    val onConsumedScrollToMessage: () -> Unit = {},
    val onToggleVoiceDuplex: () -> Unit = {},
    val onUpdateQuickPrompts: (enabled: Boolean, chips: List<QuickPromptChip>) -> Unit = { _, _ -> },
    val onCaptureClipboardMention: (String) -> Unit = {},
    val onOpenDiffReview: (() -> Unit)? = null,
    val onSendLspErrors: () -> Unit = {},
)
