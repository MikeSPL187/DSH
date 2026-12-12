package com.dsh

import android.content.Context
import android.content.Intent
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import com.dsh.core.data.DshRepository
import com.dsh.core.model.ChatMessage
import com.dsh.core.model.runSuspendCatching
import com.dsh.feature.chat.ShareSessionSheetBody
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Сколько страниц ранней истории догружать перед «Поделиться». */
private const val MAX_PAGES = 50

/** Длиннее — уходит файлом `.md`: не каждое приложение примет столько текста. */
private const val MAX_SHARE_TEXT = 60_000

/**
 * «Поделиться разговором» сессии [sessionId]: лист с Markdown без секретов; «Скопировать» — в буфер,
 * «Поделиться» — системный выбор приложения (текстом или файлом из личного кэша по FileProvider).
 */
@Composable
internal fun ColumnScope.ShareSessionSheet(
    context: Context,
    repository: DshRepository,
    hostId: String,
    sessionId: String,
    title: String,
    project: String,
    onClose: () -> Unit,
) {
    // null — ещё загружается. Ранняя история догружается страницами до конца с синхронной записью в Room
    // и вычитывается целиком без лимита 1500 записей (DSH-047, DSH-048).
    val messages by produceState<List<ChatMessage>?>(null, hostId, sessionId) {
        runSuspendCatching {
            repeat(MAX_PAGES) {
                val res = repository.loadOlderMessagesResult(hostId, sessionId)
                if (res.isFailure || res.getOrDefault(false) == false) return@runSuspendCatching
            }
        }
        value = runSuspendCatching { repository.getAllMessagesOnce(hostId, sessionId) }.getOrDefault(emptyList())
    }
    val date = java.time.LocalDate.now().format(DateTimeFormatter.ofPattern("d MMM yyyy", Locale.getDefault()))
    ShareSessionSheetBody(
        title = title,
        header = listOf("DSH", date, project).filter { it.isNotBlank() }.joinToString(" · "),
        messages = messages,
        onCopy = { text ->
            (context.getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager)
                .setPrimaryClip(android.content.ClipData.newPlainText(title, text))
            android.widget.Toast.makeText(context, context.getString(com.dsh.feature.chat.R.string.sh_copied), android.widget.Toast.LENGTH_SHORT).show()
            onClose()
        },
        onShare = { text, name -> onClose(); shareMarkdown(context, title, text, name) },
    )
}

internal fun shareMarkdown(context: Context, title: String, text: String, name: String) {
    if (text.length <= MAX_SHARE_TEXT) {
        val send = Intent(Intent.ACTION_SEND)
            .putExtra(Intent.EXTRA_SUBJECT, title)
            .setType("text/plain")
            .putExtra(Intent.EXTRA_TEXT, text)
        launchShareIntent(context, send, title)
        return
    }
    // Запись большого `.md` файла под уникальным именем и очистка только устаревших файлов (DSH-054).
    val scope = (context.applicationContext as? DshApplication)?.applicationScope
        ?: kotlinx.coroutines.CoroutineScope(Dispatchers.Main.immediate)
    scope.launch(Dispatchers.Main.immediate) {
        val uri = withContext(Dispatchers.IO) {
            runCatching {
                val dir = File(context.cacheDir, "shared").apply { mkdirs() }
                val file = writeUniqueSharedMarkdown(dir, name, text)
                pruneSharedMarkdownFiles(dir, keep = MAX_SHARED_FILES, maxAgeMs = SHARED_TTL_MS, exclude = file)
                androidx.core.content.FileProvider.getUriForFile(context, context.packageName + ".fileprovider", file)
            }.getOrNull()
        }
        if (uri == null) {
            android.widget.Toast.makeText(context, context.getString(R.string.share_failed), android.widget.Toast.LENGTH_LONG).show()
            return@launch
        }
        val send = Intent(Intent.ACTION_SEND)
            .putExtra(Intent.EXTRA_SUBJECT, title)
            .setType("text/markdown")
            .putExtra(Intent.EXTRA_STREAM, uri)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        launchShareIntent(context, send, title)
    }
}

private const val MAX_SHARED_FILES = 10
private const val SHARED_TTL_MS = 24L * 60 * 60 * 1000

/** Сохранить экспортированный Markdown под уникальным именем, чтобы не затирать ранее выданные URI (DSH-054). */
internal fun writeUniqueSharedMarkdown(dir: File, rawName: String, text: String): File {
    val safeName = rawName.substringAfterLast('/').substringAfterLast('\\').ifBlank { "session.md" }
    val stem = safeName.substringBeforeLast('.', safeName).ifBlank { "session" }
    val ext = safeName.substringAfterLast('.', "").ifBlank { "md" }
    val suffix = "${System.currentTimeMillis()}-${java.util.UUID.randomUUID().toString().take(8)}"
    val file = File(dir, "$stem-$suffix.$ext")
    file.writeText(text)
    return file
}

/** Удалять в `cacheDir/shared` только устаревшие (старше TTL или сверх лимита) файлы, сохраняя активные URI (DSH-054). */
internal fun pruneSharedMarkdownFiles(
    dir: File,
    keep: Int = MAX_SHARED_FILES,
    maxAgeMs: Long = SHARED_TTL_MS,
    nowMs: Long = System.currentTimeMillis(),
    exclude: File? = null,
) {
    val excludeCanonical = exclude?.let { runCatching { it.canonicalFile }.getOrDefault(it.absoluteFile) }
    val files = dir.listFiles { f -> f.isFile }?.filter { f ->
        excludeCanonical == null || runCatching { f.canonicalFile }.getOrDefault(f.absoluteFile) != excludeCanonical
    } ?: return
    val sorted = files.sortedByDescending { it.lastModified() }
    val keepOthers = if (excludeCanonical != null) (keep - 1).coerceAtLeast(0) else keep.coerceAtLeast(0)
    sorted.forEachIndexed { index, file ->
        val expired = nowMs - file.lastModified() > maxAgeMs
        if (index >= keepOthers || expired) {
            runCatching { file.delete() }
        }
    }
}

private fun launchShareIntent(context: Context, send: Intent, title: String) {
    runCatching { context.startActivity(Intent.createChooser(send, title).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
        .onFailure { android.widget.Toast.makeText(context, context.getString(R.string.share_failed), android.widget.Toast.LENGTH_LONG).show() }
}
