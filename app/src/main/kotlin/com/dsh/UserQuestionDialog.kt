package com.dsh

import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.remember
import com.dsh.core.protocol.optBoolean
import com.dsh.core.protocol.optString
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** Разобранный вопрос с уникальным локальным ключом `q_<index>`. */
internal data class ParsedQuestion(
    val key: String,
    val id: String,
    val text: String,
    val detail: String?,
    val options: List<String>,
    val multi: Boolean,
)

/**
 * Разобрать массив `user-questions/request`, назначив каждому вопросу уникальный ключ `q_$index`,
 * чтобы одинаковые заголовки или пустые/повторяющиеся `id` не перезаписывали ответы друг друга.
 */
internal fun parseUserQuestions(questions: JsonArray): List<ParsedQuestion> =
    questions.mapIndexedNotNull { index, element ->
        val obj = element as? JsonObject ?: return@mapIndexedNotNull null
        ParsedQuestion(
            key = "q_$index",
            id = obj.optString("id").orEmpty(),
            text = obj.optString("question").orEmpty(),
            detail = obj.optString("detail"),
            options = (obj["options"] as? JsonArray)?.mapNotNull { option ->
                (option as? JsonObject)?.optString("label")
            } ?: emptyList(),
            multi = obj.optBoolean("multiSelect") == true,
        )
    }

/** Собрать JSON ответа `AskUserQuestionAnswer`, сопоставив уникальные ключи `q_$index` обратно с `id`. */
internal fun buildUserQuestionAnswersJson(
    parsed: List<ParsedQuestion>,
    selection: Map<String, Set<String>>,
    custom: Map<String, String>,
): String = buildJsonObject {
    put("answers", buildJsonArray {
        parsed.forEach { question ->
            add(buildJsonObject {
                put("id", question.id.ifBlank { question.key })
                put("selected", buildJsonArray {
                    selection[question.key].orEmpty().forEach { add(JsonPrimitive(it)) }
                })
                custom[question.key]?.takeIf { it.isNotBlank() }?.let { put("custom", it) }
            })
        }
    })
}.toString()

/**
 * Нативное окно ответа на `user-questions/request`.
 *
 * Ответ уходит в Host как `{answers:[{id,selected:[label],custom?}]}` —
 * формат `AskUserQuestionAnswer`.
 */
@Composable
fun UserQuestionDialog(
    questions: JsonArray,
    onSubmit: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    if (com.dsh.core.designsystem.LocalScreenLocked.current ||
        com.dsh.core.designsystem.ScreenLockState.locked ||
        (com.dsh.feature.settings.logic.DshUserPrefs.biometric && BiometricLock.locked && BiometricLock.isAvailable)
    ) {
        return
    }
    val parsed = remember(questions) { parseUserQuestions(questions) }
    val selection = remember(questions) { mutableStateMapOf<String, Set<String>>() }
    val custom = remember(questions) { mutableStateMapOf<String, String>() }

    com.dsh.feature.chat.AgentQuestionSheet(
        questions = parsed.map { com.dsh.feature.chat.AgentQuestion(it.key, it.text, it.detail, it.options, it.multi) },
        onSubmit = { sel, cus ->
            selection.clear(); selection.putAll(sel)
            custom.clear(); custom.putAll(cus)
            onSubmit(buildUserQuestionAnswersJson(parsed, selection, custom))
        },
        onDismiss = onDismiss,
    )
}

/**
 * Проверка плана (`exit_plan_mode`): единственный вопрос с `intent.kind = plan-review` и планом в `detail`.
 * @return null — обычный вопрос агента.
 */
fun planReviewOf(eventId: String, questions: JsonArray): com.dsh.feature.chat.PlanReviewInfo? {
    val q = questions.singleOrNull() as? JsonObject ?: return null
    val intent = q["intent"] as? JsonObject ?: return null
    if (intent.optString("kind") != "plan-review") return null
    val plan = q.optString("detail")?.takeIf { it.isNotBlank() } ?: return null
    val approve = intent.optString("approve") ?: return null
    val labels = (q["options"] as? JsonArray)?.mapNotNull { (it as? JsonObject)?.optString("label") }.orEmpty()
    val keep = labels.firstOrNull { it != approve } ?: return null
    return com.dsh.feature.chat.PlanReviewInfo(
        eventId = eventId,
        questionId = q.optString("id").orEmpty(),
        markdown = plan,
        approveLabel = approve,
        keepLabel = keep,
    )
}

/** Ответ на проверку плана: одобрить или доработать с замечаниями (свой ответ). */
fun planReviewAnswer(review: com.dsh.feature.chat.PlanReviewInfo, feedback: String?): String = buildJsonObject {
    put("answers", buildJsonArray {
        add(buildJsonObject {
            put("id", review.questionId)
            put("selected", buildJsonArray { add(JsonPrimitive(if (feedback == null) review.approveLabel else review.keepLabel)) })
            if (feedback != null) put("custom", feedback)
        })
    })
}.toString()
