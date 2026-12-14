package com.dsh.terminal

import android.content.Context
import com.dsh.R
import com.dsh.ai.DeepSeekQuick
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext

/**
 * «Объяснить» (`.explain`): приложение само спрашивает DeepSeek о провалившейся команде
 * (команда, код выхода и хвост вывода) и печатает ответ по мере прихода.
 * Последняя строка `FIX: <команда>` становится кнопкой, которая подставляет команду в ввод.
 */
object TermExplainer {
    suspend fun explain(
        context: Context,
        block: TermBlock,
        into: Explain,
        preferredProviderId: String? = null,
        preferredModelId: String? = null,
    ) {
        withContext(Dispatchers.Main.immediate) {
            into.text = ""
            into.fix = null
            into.error = null
            into.done = false
        }
        try {
            val (prompt, user) = withContext(Dispatchers.IO) {
                val tail = block.out.plain().lines().takeLast(40).joinToString("\n").takeLast(4000)
                context.getString(R.string.tm_explain_prompt) to "$ ${block.cmd}\n(exit ${block.code})\n$tail"
            }
            val mainHandler = runCatching {
                android.os.Looper.getMainLooper()?.let { android.os.Handler(it) }
            }.getOrNull()
            val res = withContext(Dispatchers.IO) {
                DeepSeekQuick.ask(
                    system = prompt,
                    user = user,
                    maxTokens = 300,
                    preferredProviderId = preferredProviderId,
                    preferredModelId = preferredModelId,
                ) { partial ->
                    val text = split(partial).first
                    if (mainHandler != null) {
                        mainHandler.post { if (!into.done) into.text = text }
                    } else {
                        into.text = text
                    }
                }
            }
            val errorMsg = when (res) {
                is DeepSeekQuick.Outcome.Ok -> null
                DeepSeekQuick.Outcome.NoKey -> context.getString(R.string.tm_explain_nokey)
                DeepSeekQuick.Outcome.BadKey -> context.getString(R.string.tm_explain_badkey)
                DeepSeekQuick.Outcome.NoBalance -> context.getString(R.string.tm_explain_balance)
                DeepSeekQuick.Outcome.Offline -> context.getString(R.string.tm_explain_offline)
            }
            val parsed = (res as? DeepSeekQuick.Outcome.Ok)?.let { split(it.text) }
            withContext(Dispatchers.Main.immediate) {
                into.error = errorMsg
                if (parsed != null) {
                    into.text = parsed.first
                    into.fix = parsed.second
                }
                into.done = true
            }
        } catch (ce: CancellationException) {
            withContext(NonCancellable + Dispatchers.Main.immediate) {
                if (!into.done) {
                    if (into.text.isBlank() && block.explain === into) {
                        block.explain = null
                    }
                    into.done = true
                }
            }
            throw ce
        } catch (_: Throwable) {
            withContext(NonCancellable + Dispatchers.Main.immediate) {
                if (!into.done) {
                    into.error = context.getString(R.string.tm_explain_offline)
                    into.done = true
                }
            }
        }
    }

    /** Текст без строки `FIX:` и сама команда-исправление. */
    internal fun split(raw: String): Pair<String, String?> {
        val lines = raw.trimEnd().lines()
        val i = lines.indexOfLast { it.trimStart().startsWith("FIX:") || "FIX:".startsWith(it.trim()) && it.isNotBlank() }
        if (i < 0) return raw.trim() to null
        val fix = lines[i].substringAfter("FIX:", "").trim().trim('`').trim().takeIf { it.isNotEmpty() }
        return lines.filterIndexed { j, _ -> j != i }.joinToString("\n").trim() to fix
    }
}
