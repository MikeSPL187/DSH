package com.dsh

import android.content.ContentValues
import android.content.Context
import android.graphics.BitmapFactory
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import com.dsh.feature.chat.ChatAttachment
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID

/**
 * Операции с медиа и файлами Wave 6 на уровне приложения:
 * - Сохранение сгенерированных изображений в системную галерею (`MediaStore` API 26–35).
 * - Экспорт аннотированного PNG из [ImageMarkupSheet] в `attachments/` или [IncognitoStore] RAM.
 */
object Wave6MediaExport {

    /**
     * Сохранить PNG/JPEG файл или base64-изображение в публичную галерею (`Pictures/DSH`).
     * На Android 10+ использует Scoped Storage (`RELATIVE_PATH` + `IS_PENDING`), не требуя разрешений.
     */
    suspend fun saveImageToGallery(
        context: Context,
        localPath: String?,
        inMemoryPngBase64: String?,
        displayName: String = "dsh_${System.currentTimeMillis()}.png",
    ): Boolean = withContext(Dispatchers.IO) {
        val bytes = readImageBytes(localPath, inMemoryPngBase64) ?: return@withContext false
        if (bytes.isEmpty()) return@withContext false

        val safeName = safeAttachmentName(displayName).let {
            if (it.endsWith(".png", true) || it.endsWith(".jpg", true) || it.endsWith(".jpeg", true)) it
            else "$it.png"
        }
        val mime = if (safeName.endsWith(".png", true)) "image/png" else "image/jpeg"

        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val resolver = context.contentResolver
                val values = ContentValues().apply {
                    put(MediaStore.Images.Media.DISPLAY_NAME, safeName)
                    put(MediaStore.Images.Media.MIME_TYPE, mime)
                    put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_PICTURES}/DSH")
                    put(MediaStore.Images.Media.IS_PENDING, 1)
                }
                val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: return@runCatching false
                val written = runCatching {
                    resolver.openOutputStream(uri)?.use { out ->
                        out.write(bytes)
                        out.flush()
                    } ?: error("openOutputStream failed")
                }.isSuccess
                if (written) {
                    values.clear()
                    values.put(MediaStore.Images.Media.IS_PENDING, 0)
                    val updated = resolver.update(uri, values, null, null)
                    if (updated <= 0) {
                        runCatching { resolver.delete(uri, null, null) }
                        false
                    } else {
                        true
                    }
                } else {
                    runCatching { resolver.delete(uri, null, null) }
                    false
                }
            } else {
                @Suppress("DEPRECATION")
                val picturesDir = File(
                    Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES),
                    "DSH",
                ).apply { mkdirs() }
                val target = File(picturesDir, safeName)
                target.writeBytes(bytes)
                val values = ContentValues().apply {
                    put(MediaStore.Images.Media.TITLE, safeName)
                    put(MediaStore.Images.Media.DISPLAY_NAME, safeName)
                    put(MediaStore.Images.Media.MIME_TYPE, mime)
                    @Suppress("DEPRECATION")
                    put(MediaStore.Images.Media.DATA, target.absolutePath)
                }
                context.contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
                true
            }
        }.getOrDefault(false)
    }

    /**
     * Сохранить аннотированное изображение: в Инкогнито — строго в [IncognitoStore] RAM,
     * в обычном/агентском режиме — в `workspace/attachments/markup_<uuid>.png`.
     */
    suspend fun saveMarkupAttachment(
        workspaceDir: File,
        pngBytes: ByteArray,
        incognito: Boolean,
        originalName: String? = null,
    ): ChatAttachment? = withContext(Dispatchers.IO) {
        if (pngBytes.isEmpty()) return@withContext null
        val stem = originalName?.substringBeforeLast('.')?.let(::safeAttachmentName)?.take(32) ?: "markup"
        val fileName = "${stem}_${UUID.randomUUID().toString().take(8)}.png"
        if (incognito) {
            val existingIds = IncognitoStore.state.value.attachments.mapTo(HashSet()) { it.id }
            val ok = IncognitoStore.addRamAttachment(fileName, "image/png", pngBytes)
            if (!ok) return@withContext null
            val id = IncognitoStore.state.value.attachments
                .lastOrNull { it.id !in existingIds && it.displayName == fileName && it.bytes.size == pngBytes.size }
                ?.id
                ?: return@withContext null
            return@withContext ChatAttachment(
                displayName = fileName,
                workspaceRelativePath = "ram://$id",
                sizeBytes = pngBytes.size.toLong(),
                localPath = null,
            )
        }
        val attachmentsDir = File(workspaceDir, "attachments").apply { mkdirs() }
        val file = File(attachmentsDir, fileName)
        runCatching {
            file.writeBytes(pngBytes)
            ChatAttachment(
                displayName = file.name,
                workspaceRelativePath = "attachments/${file.name}",
                sizeBytes = file.length(),
                localPath = file.absolutePath,
            )
        }.getOrNull()
    }

    internal fun readImageBytes(localPath: String?, inMemoryPngBase64: String?): ByteArray? {
        if (!inMemoryPngBase64.isNullOrBlank()) {
            return runCatching { android.util.Base64.decode(inMemoryPngBase64, android.util.Base64.DEFAULT) }.getOrNull()
        }
        val file = localPath?.takeIf { it.isNotBlank() }?.let(::File)?.takeIf { it.isFile } ?: return null
        return runCatching { file.readBytes() }.getOrNull()
    }

    internal fun imageDimensions(bytes: ByteArray): Pair<Int, Int> {
        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
        return opts.outWidth.coerceAtLeast(0) to opts.outHeight.coerceAtLeast(0)
    }

    /**
     * Импортирует выбранные системным пикером / камерой файлы:
     * - в режиме Инкогнито читает в RAM [IncognitoStore] без создания файлов на диске;
     * - в обычном/агентском режиме копирует в `<workspace>/attachments` через [AttachmentImporter].
     */
    suspend fun importAttachments(
        context: Context,
        workspaceDir: File,
        uris: List<android.net.Uri>,
        incognito: Boolean,
        afterImport: () -> Unit = {},
        isStillValid: () -> Boolean = { true },
    ): Pair<List<ChatAttachment>, List<String>> = withContext(Dispatchers.IO) {
        if (!incognito) {
            val result = AttachmentImporter.import(context, workspaceDir, uris).also { afterImport() }
            return@withContext result.added to result.skipped
        }
        val imported = mutableListOf<ChatAttachment>()
        val importedIds = mutableListOf<String>()
        val skipped = mutableListOf<String>()
        for (uri in uris) {
            if (!isStillValid()) break
            val (name, size) = AttachmentImporter.meta(context, uri)
                ?: ("file-${System.currentTimeMillis()}" to 0L)
            if (size > IncognitoStore.MAX_RAM_BYTES) {
                skipped += name
                continue
            }
            val bytes = runCatching {
                context.contentResolver.openInputStream(uri)?.use { stream ->
                    val buf = ByteArray(8192)
                    val out = java.io.ByteArrayOutputStream()
                    var total = 0L
                    while (true) {
                        val n = stream.read(buf)
                        if (n < 0) break
                        total += n
                        if (total > IncognitoStore.MAX_RAM_BYTES) error("exceeded")
                        out.write(buf, 0, n)
                    }
                    out.toByteArray()
                }
            }.getOrNull()
            val safeName = safeAttachmentName(name)
            // Не пишем RAM-вложение обратно в IncognitoStore, если пользователь уже вышел из Инкогнито (DSH-060).
            if (!isStillValid()) {
                bytes?.fill(0)
                break
            }
            val existingIds = IncognitoStore.state.value.attachments.mapTo(HashSet()) { it.id }
            if (bytes != null && IncognitoStore.addRamAttachment(safeName, "application/octet-stream", bytes)) {
                val ramId = IncognitoStore.state.value.attachments
                    .lastOrNull { it.id !in existingIds && it.displayName == safeName && it.bytes.size == bytes.size }
                    ?.id
                if (ramId != null) {
                    importedIds += ramId
                    imported += ChatAttachment(
                        displayName = safeName,
                        workspaceRelativePath = "ram://$ramId",
                        sizeBytes = bytes.size.toLong(),
                        localPath = null,
                        inMemoryBytes = bytes,
                    )
                } else {
                    bytes.fill(0)
                    skipped += safeName
                }
            } else {
                bytes?.fill(0)
                skipped += safeName
            }
        }
        afterImport()
        if (!isStillValid()) {
            imported.forEach { it.inMemoryBytes?.fill(0) }
            importedIds.forEach { IncognitoStore.removeRamAttachment(it) }
            emptyList<ChatAttachment>() to emptyList()
        } else {
            imported to skipped
        }
    }
}
