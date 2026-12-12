package com.dsh

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import com.dsh.feature.chat.ChatAttachment
import java.io.File

/**
 * Скопировать Uri из системного выбора файлов в `attachments/` рабочей папки.
 *
 * Агент под proot видит только рабочую папку (/workspace/...), поэтому вложение должно
 * лежать в ней, а сообщение ссылается на `@attachments/<имя>`. Копирование потоковое,
 * файл целиком в память не читается; одинаковые имена получают номер, ничего не перезаписывается.
 */
object AttachmentImporter {

    /** Предел размера одного импортируемого файла (250 МиБ), защита от исчерпания памяти/диска. */
    const val MAX_FILE_BYTES: Long = 250L shl 20

    data class Result(
        val added: List<ChatAttachment>,
        /** Имена файлов, которые не удалось прочитать или скопировать (для тоста). */
        val skipped: List<String>,
    )

    fun import(context: Context, workspaceDir: File, uris: List<Uri>): Result {
        val targetDir = File(workspaceDir, ATTACHMENTS_DIR).apply { mkdirs() }
        val added = mutableListOf<ChatAttachment>()
        val skipped = mutableListOf<String>()

        for (uri in uris) {
            val meta = queryMeta(context, uri)
            val displayName = meta?.first ?: "file-${System.currentTimeMillis()}"
            val declaredSize = meta?.second ?: 0L
            if (declaredSize > MAX_FILE_BYTES) {
                skipped.add(displayName)
                continue
            }
            var reservedTarget: File? = null
            val imported = runCatching {
                val target = uniqueFile(targetDir, displayName)
                reservedTarget = target
                copyBounded(context, uri, target, MAX_FILE_BYTES).getOrThrow()
                target
            }
            val target = imported.getOrNull()
            if (target != null) {
                added.add(
                    ChatAttachment(
                        displayName = target.name,
                        workspaceRelativePath = "$ATTACHMENTS_DIR/${target.name}",
                        sizeBytes = target.length(),
                        localPath = target.absolutePath,
                    ),
                )
            } else {
                reservedTarget?.let { runCatching { it.delete() } }
                skipped.add(displayName)
            }
        }
        return Result(added = added, skipped = skipped)
    }

    /** Импорт: скопировать любой файл из SAF в указанную папку рабочей области (её видит Host). */
    fun importInto(
        context: Context,
        targetDir: File,
        uris: List<Uri>,
        workspaceRoot: File? = null,
    ): Result {
        targetDir.mkdirs()
        val added = mutableListOf<ChatAttachment>()
        val skipped = mutableListOf<String>()
        val baseCanonical = runCatching { (workspaceRoot ?: targetDir).canonicalFile }.getOrDefault(workspaceRoot ?: targetDir)
        for (uri in uris) {
            val meta = queryMeta(context, uri)
            val displayName = meta?.first ?: "file-${System.currentTimeMillis()}"
            val declaredSize = meta?.second ?: 0L
            if (declaredSize > MAX_FILE_BYTES) {
                skipped.add(displayName)
                continue
            }
            var reservedTarget: File? = null
            val imported = runCatching {
                val target = uniqueFile(targetDir, displayName)
                reservedTarget = target
                copyBounded(context, uri, target, MAX_FILE_BYTES).getOrThrow()
                target
            }
            val target = imported.getOrNull()
            if (target != null) {
                val relPath = runCatching {
                    val targetCanonical = target.canonicalFile
                    targetCanonical.relativeTo(baseCanonical).path.replace('\\', '/')
                }.getOrNull()?.takeIf { it.isNotBlank() && !it.startsWith("..") } ?: target.name
                added.add(
                    ChatAttachment(
                        displayName = target.name,
                        workspaceRelativePath = relPath,
                        sizeBytes = target.length(),
                        localPath = target.absolutePath,
                    ),
                )
            } else {
                reservedTarget?.let { runCatching { it.delete() } }
                skipped.add(displayName)
            }
        }
        return Result(added = added, skipped = skipped)
    }

    private fun copyBounded(context: Context, uri: Uri, target: File, maxBytes: Long): kotlin.Result<Unit> = runCatching {
        context.contentResolver.openInputStream(uri)?.use { input ->
            target.outputStream().use { output ->
                val buf = ByteArray(64 * 1024)
                var total = 0L
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    total += n
                    if (total > maxBytes) error("attachment exceeds $maxBytes bytes")
                    output.write(buf, 0, n)
                }
            }
        } ?: error("openInputStream returned null")
    }

    /** Имя и размер файла из SAF; null при ошибке (тогда запасное имя). */
    /** Имя и размер вложения; у `file://` (копии «Поделиться») — из самого файла. */
    fun meta(context: Context, uri: Uri): Pair<String, Long>? = queryMeta(context, uri)

    private fun queryMeta(context: Context, uri: Uri): Pair<String, Long>? = if (uri.scheme == "file") {
        uri.path?.let { File(it) }?.takeIf { it.isFile }?.let { it.name to it.length() }
    } else runCatching {
        context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
            if (!cursor.moveToFirst()) return@use null
            val nameIndex = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            val sizeIndex = cursor.getColumnIndex(OpenableColumns.SIZE)
            val name = if (nameIndex >= 0) cursor.getString(nameIndex) else null
            val size = if (sizeIndex >= 0 && !cursor.isNull(sizeIndex)) cursor.getLong(sizeIndex) else 0L
            if (name.isNullOrBlank()) null else name to size
        }
    }.getOrNull()

    /** Без перезаписи: атомарное резервирование имени через Files.createFile (CREATE_NEW, DSH-024). */
    internal fun uniqueFile(dir: File, name: String): File {
        dir.mkdirs()
        val safe = safeAttachmentName(name)
        val dot = safe.lastIndexOf('.')
        val stem = if (dot > 0) safe.substring(0, dot) else safe
        val ext = if (dot > 0) safe.substring(dot) else ""
        var index = 0
        while (index < 10_000) {
            val fileName = if (index == 0) safe else "$stem-$index$ext"
            val candidate = File(dir, fileName)
            try {
                java.nio.file.Files.createFile(candidate.toPath())
                return candidate
            } catch (_: java.nio.file.FileAlreadyExistsException) {
                index += 1
            }
        }
        val fallback = File(dir, "$stem-${System.nanoTime()}$ext")
        java.nio.file.Files.createFile(fallback.toPath())
        return fallback
    }

    private const val ATTACHMENTS_DIR = "attachments"
}

/**
 * Имя файла вложения. Имя приходит от стороннего провайдера: отрезаем путь, управляющие символы и «.»/«..».
 * Пробелы заменяются на `_` (G-21): агент получает ссылку `@attachments/<имя>` одним словом, и
 * `My Photo.pdf` разрывал её — агент видел неверный путь.
 */
internal fun safeAttachmentName(name: String): String =
    name.substringAfterLast('/').substringAfterLast('\\')
        .filterNot { it.isISOControl() }
        .trim()
        .replace(Regex("\\s+"), "_")
        .takeUnless { it.isBlank() || it == "." || it == ".." }
        ?: "attachment"
