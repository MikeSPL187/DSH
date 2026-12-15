package com.dsh.feature.chat

import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.mapSaver
import androidx.compose.runtime.snapshots.SnapshotStateMap
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import com.dsh.core.model.AgentPresetGroupInfo

data class ReasoningOption(val id: String, val label: String, val description: String? = null)

enum class ReasoningLevel(val labelResId: Int) {
    FAST(R.string.reasoning_fast),
    DEEP_THINK(R.string.reasoning_deep_think),
    MAX_REASONING(R.string.reasoning_max),
}

/**
 * Режим доступа (как выбор в текущей сессии ui-permission-presets).
 *
 * Четыре встроенных: только просмотр / изменения в рабочей папке / полный доступ / автопроверка (эксперимент, метка EXP).
 * Полный доступ и автопроверка включаются через окно риска с подтверждающей галочкой.
 */
enum class PermissionPreset(
    val titleResId: Int,
    val descResId: Int,
    val badgeResId: Int? = null,
    val confirmTitleResId: Int? = null,
    val confirmDescResId: Int? = null,
    val confirmAckResId: Int? = null,
    val confirmEnableResId: Int? = null,
) {
    READ_ONLY(R.string.perm_read_only, R.string.perm_desc_read_only),
    WORKSPACE_WRITE(R.string.perm_workspace_write, R.string.perm_desc_workspace_write),
    FULL_ACCESS(
        R.string.perm_danger_full_access,
        R.string.perm_desc_danger_full_access,
        confirmTitleResId = R.string.perm_confirm_title,
        confirmDescResId = R.string.perm_confirm_desc,
        confirmAckResId = R.string.perm_confirm_acknowledge,
        confirmEnableResId = R.string.perm_confirm_enable,
    ),
    AUTO_REVIEW(
        R.string.perm_auto_review,
        R.string.perm_desc_auto_review,
        badgeResId = R.string.perm_auto_badge,
        confirmTitleResId = R.string.perm_auto_confirm_title,
        confirmDescResId = R.string.perm_auto_confirm_desc,
        confirmAckResId = R.string.perm_auto_confirm_acknowledge,
        confirmEnableResId = R.string.perm_auto_confirm_enable,
    ),
}

private const val MAX_SAVED_DRAFT = 100_000

internal val DraftValueSaver = listSaver<TextFieldValue, Any>(
    save = { value ->
        if (value.text.length > MAX_SAVED_DRAFT || SecretMask.ranges(value.text).isNotEmpty()) emptyList()
        else listOf(value.text, value.selection.start, value.selection.end)
    },
    restore = { saved ->
        val text = saved.getOrNull(0) as? String ?: ""
        val start = ((saved.getOrNull(1) as? Int) ?: text.length).coerceIn(0, text.length)
        val end = ((saved.getOrNull(2) as? Int) ?: start).coerceIn(0, text.length)
        TextFieldValue(text, TextRange(start, end))
    },
)

internal val CollapsedTurnsSaver = mapSaver<SnapshotStateMap<String, Boolean>>(
    save = { it.toMap() },
    restore = { map ->
        mutableStateMapOf<String, Boolean>().apply {
            map.forEach { (k, v) -> (v as? Boolean)?.let { put(k, it) } }
        }
    },
)

/** In-memory хранилище черновиков чата по `(hostId, sessionId/pendingChatId)` (кап 50 сессий, DSH-057). */
internal object SessionDraftStore {
    private const val MAX_SESSIONS = 50
    private val lock = Any()
    private val drafts = object : LinkedHashMap<String, TextFieldValue>(MAX_SESSIONS + 1, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, TextFieldValue>?): Boolean =
            size > MAX_SESSIONS
    }

    fun keyFor(hostId: String, sessionId: String?, pendingChatId: String = ""): String {
        val hostPart = hostId.ifBlank { "default" }
        val sid = sessionId?.takeIf { it.isNotBlank() }
        return if (sid != null) "$hostPart\u0000$sid" else "$hostPart\u0000__new__\u0000$pendingChatId"
    }

    fun get(sessionKey: String): TextFieldValue = synchronized(lock) {
        drafts[sessionKey] ?: TextFieldValue("")
    }

    fun put(sessionKey: String, value: TextFieldValue) = synchronized(lock) {
        if (value.text.isEmpty() || SecretMask.ranges(value.text).isNotEmpty()) drafts.remove(sessionKey)
        else drafts[sessionKey] = value.copy(composition = null)
    }

    fun clear(sessionKey: String) = synchronized(lock) {
        drafts.remove(sessionKey)
    }

    fun clearAll() = synchronized(lock) {
        drafts.clear()
    }
}

/**
 * id пресета → название на языке интерфейса; общее для шапки сессии и поля ввода.
 * @param presetId пресет Host (standard/cordis/minimal/ptc).
 */
@Composable
fun agentPresetLabel(
    presetId: String,
    customPresets: List<AgentPresetGroupInfo> = emptyList(),
): String = when (presetId) {
    "standard" -> stringResource(R.string.preset_standard_title)
    "cordis" -> stringResource(R.string.preset_creative_title)
    "minimal" -> stringResource(R.string.preset_minimal_title)
    "ptc" -> stringResource(R.string.preset_ptc_title)
    else -> customPresets.firstOrNull { it.id == presetId }?.name?.takeIf { it.isNotBlank() }
        ?: presetId.ifBlank { stringResource(R.string.preset_standard_title) }
}
