package com.dsh

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.provider.MediaStore
import android.widget.Toast
import com.dsh.core.data.DshRepository
import com.dsh.core.model.runSuspendCatching
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID

/**
 * Потоковая выгрузка журнала текущей сессии в Download (`/api/session.export`) без буферизации
 * всего ZIP в оперативной памяти (DSH-089) и с проверкой снятия `IS_PENDING` в MediaStore (DSH-052).
 */
suspend fun performSessionExport(
    context: Context,
    repository: DshRepository,
    hostId: String,
    sessionId: String,
) {
    val exportCacheDir = File(context.cacheDir, "session-exports")
    val tempZip = File(exportCacheDir, "export-${UUID.randomUUID()}.zip")
    val saved = try {
        val downloadedBytes = withContext(Dispatchers.IO) {
            exportCacheDir.mkdirs()
            runSuspendCatching { repository.exportSessionLogToFile(hostId, sessionId, tempZip).getOrNull() }.getOrNull()
        }
        if (downloadedBytes == null || downloadedBytes <= 0L || !tempZip.isFile || tempZip.length() == 0L) {
            false
        } else {
            withContext(Dispatchers.IO) {
                runCatching { saveZipFile(context, sessionId, tempZip) }.getOrDefault(false)
            }
        }
    } finally {
        withContext(Dispatchers.IO) { runCatching { tempZip.delete() } }
    }
    withContext(Dispatchers.Main.immediate) {
        Toast.makeText(
            context,
            context.getString(
                if (saved) R.string.session_export_saved else R.string.session_export_failed,
            ),
            Toast.LENGTH_LONG,
        ).show()
    }
}

/** Потоковая запись ZIP в Download через MediaStore; при сбое или `update == 0` удаляет незавершённую запись (DSH-052, DSH-089). */
internal fun saveZipFile(context: Context, sessionId: String, sourceFile: File): Boolean {
    val name = "dsh-session-" + sessionId.replace(Regex("[^A-Za-z0-9_-]"), "_") + ".zip"
    if (android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.Q) {
        @Suppress("DEPRECATION")
        val dir = android.os.Environment.getExternalStoragePublicDirectory(android.os.Environment.DIRECTORY_DOWNLOADS)
        return runCatching {
            dir.mkdirs()
            val outFile = File(dir, name)
            sourceFile.inputStream().use { input ->
                outFile.outputStream().use { output -> input.copyTo(output, bufferSize = 32 * 1024) }
            }
            true
        }.getOrDefault(false)
    }
    val values = ContentValues().apply {
        put(MediaStore.Downloads.DISPLAY_NAME, name)
        put(MediaStore.Downloads.MIME_TYPE, "application/zip")
        put(MediaStore.Downloads.IS_PENDING, 1)
    }
    val resolver = context.contentResolver
    val uri: Uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
        ?: return false
    return try {
        val stream = resolver.openOutputStream(uri)
        if (stream == null) {
            runCatching { resolver.delete(uri, null, null) }
            return false
        }
        stream.use { output ->
            sourceFile.inputStream().use { input -> input.copyTo(output, bufferSize = 32 * 1024) }
        }
        values.clear()
        values.put(MediaStore.Downloads.IS_PENDING, 0)
        val updated = resolver.update(uri, values, null, null)
        if (updated <= 0) {
            runCatching { resolver.delete(uri, null, null) }
            return false
        }
        true
    } catch (error: Throwable) {
        runCatching { resolver.delete(uri, null, null) }
        throw error
    }
}

/**
 * Отдаёт созданный архив (резервная копия, диагностика) через системное «Поделиться».
 * Очистка старых архивов всегда исключает текущий [file] и завершается до выдачи FileProvider URI (DSH-100).
 */
fun shareArchive(context: Context, result: Result<File>, chooserTitle: String, failedMessage: String) {
    val file = result.getOrNull()
    if (file == null || !file.isFile) {
        val reason = result.exceptionOrNull()?.message
        Toast.makeText(
            context,
            if (reason.isNullOrBlank()) failedMessage else "$failedMessage: $reason",
            Toast.LENGTH_LONG,
        ).show()
        return
    }
    val parent = file.parentFile
    val ioScope = (context.applicationContext as? DshApplication)?.applicationScope
        ?: kotlinx.coroutines.CoroutineScope(Dispatchers.IO)
    ioScope.launch(Dispatchers.IO) {
        pruneOldArchives(parent, keep = 3, exclude = file)
        withContext(Dispatchers.Main) {
            try {
                val uri = androidx.core.content.FileProvider.getUriForFile(context, context.packageName + ".fileprovider", file)
                val send = android.content.Intent(android.content.Intent.ACTION_SEND).apply {
                    type = "application/zip"
                    putExtra(android.content.Intent.EXTRA_STREAM, uri)
                    clipData = android.content.ClipData.newRawUri("backup", uri)
                    addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                context.startActivity(
                    android.content.Intent.createChooser(send, chooserTitle)
                        .apply { if (context !is android.app.Activity) addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK) },
                )
            } catch (_: Exception) {
                Toast.makeText(context, failedMessage, Toast.LENGTH_LONG).show()
            }
        }
    }
}

/**
 * Старые архивы копятся во внутренней памяти; оставляем несколько последних,
 * но [exclude] (только что созданный архив) никогда не удаляется даже при переводе часов назад (DSH-100).
 */
internal fun pruneOldArchives(dir: File?, keep: Int, exclude: File? = null) {
    val excludeCanonical = exclude?.let { runCatching { it.canonicalFile }.getOrDefault(it.absoluteFile) }
    val others = dir?.listFiles { f -> f.isFile && f.name.endsWith(".zip") }
        ?.filter { f ->
            if (excludeCanonical == null) true
            else runCatching { f.canonicalFile }.getOrDefault(f.absoluteFile) != excludeCanonical
        }
        ?: return
    val keepOthers = if (excludeCanonical != null) (keep - 1).coerceAtLeast(0) else keep.coerceAtLeast(0)
    others.sortedByDescending { it.lastModified() }
        .drop(keepOthers)
        .forEach { runCatching { it.delete() } }
}
