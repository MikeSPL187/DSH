package com.dsh.core.protocol

import com.dsh.core.model.runSuspendCatching
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream

/** Изменения файлов сессии и выгрузка журнала сессии. */
internal class ChangesClient(private val conn: HostConnection) : ChangesApi {
    private val baseUrl get() = conn.baseUrl
    private val json get() = conn.json

    private fun buildExportUrl(sessionId: String) =
        baseUrl.toHttpUrlOrNull()?.newBuilder()
            ?.addPathSegment("api")
            ?.addPathSegment("session.export")
            ?.addQueryParameter("sessionId", sessionId)
            ?.addQueryParameter("includeDescendants", "true")
            ?.build()

    /** `/api/session.export`: ZIP с журналом сессии (с защитным лимитом памяти [MAX_MEMORY_EXPORT_BYTES]). */
    override suspend fun downloadSessionExport(
        hostId: String,
        sessionId: String,
    ): RemoteResult<ByteArray> = withContext(Dispatchers.IO) {
        val url = buildExportUrl(sessionId)
            ?: return@withContext RemoteResult.Failure("dsh/session-export", "Invalid baseUrl")
        val buildRequest = { Request.Builder().url(url).get().build() }
        runSuspendCatching {
            conn.executeWithAuth(buildRequest, retryOnAuth = true).use { response ->
                if (!response.isSuccessful) {
                    if (conn.isAuthFailureCode(response.code)) return@use conn.authFailure(response.code)
                    return@use RemoteResult.Failure("dsh/session-export", "HTTP ${response.code}")
                }
                val body = response.body ?: return@use RemoteResult.Success(ByteArray(0))
                if (body.contentLength() > MAX_MEMORY_EXPORT_BYTES) {
                    return@use RemoteResult.Failure(
                        "dsh/session-export-too-large",
                        "Session export exceeds ${MAX_MEMORY_EXPORT_BYTES / (1024 * 1024)} MiB in-memory limit",
                    )
                }
                val source = body.source()
                if (source.request(MAX_MEMORY_EXPORT_BYTES + 1L)) {
                    return@use RemoteResult.Failure(
                        "dsh/session-export-too-large",
                        "Session export exceeds ${MAX_MEMORY_EXPORT_BYTES / (1024 * 1024)} MiB in-memory limit",
                    )
                }
                RemoteResult.Success(source.readByteArray())
            }
        }.getOrElse { e ->
            RemoteResult.Failure("dsh/session-export-network", e.message ?: "export failed")
        }
    }

    /** `/api/session.export`: потоковая выгрузка ZIP журнала сессии напрямую в [targetFile] без загрузки в RAM. */
    override suspend fun downloadSessionExportToFile(
        hostId: String,
        sessionId: String,
        targetFile: File,
    ): RemoteResult<Long> = withContext(Dispatchers.IO) {
        val url = buildExportUrl(sessionId)
            ?: return@withContext RemoteResult.Failure("dsh/session-export", "Invalid baseUrl")
        val buildRequest = { Request.Builder().url(url).get().build() }
        runSuspendCatching {
            conn.executeWithAuth(buildRequest, retryOnAuth = true).use useResponse@{ response ->
                if (!response.isSuccessful) {
                    if (conn.isAuthFailureCode(response.code)) return@useResponse conn.authFailure(response.code)
                    return@useResponse RemoteResult.Failure("dsh/session-export", "HTTP ${response.code}")
                }
                val body = response.body
                    ?: return@useResponse RemoteResult.Failure("dsh/session-export", "Empty export response")
                if (body.contentLength() > MAX_FILE_EXPORT_BYTES) {
                    return@useResponse RemoteResult.Failure(
                        "dsh/session-export-too-large",
                        "Session export exceeds ${MAX_FILE_EXPORT_BYTES / (1024 * 1024)} MiB limit",
                    )
                }
                targetFile.parentFile?.mkdirs()
                val tmp = File(targetFile.parentFile, ".${targetFile.name}.tmp-${System.nanoTime()}")
                var total = 0L
                var completed = false
                try {
                    var exceeded = false
                    body.byteStream().use { input ->
                        FileOutputStream(tmp).use { output ->
                            val buffer = ByteArray(16 * 1024)
                            while (true) {
                                val read = input.read(buffer)
                                if (read < 0) break
                                total += read
                                if (total > MAX_FILE_EXPORT_BYTES) {
                                    exceeded = true
                                    break
                                }
                                output.write(buffer, 0, read)
                            }
                            if (!exceeded) output.fd.sync()
                        }
                    }
                    if (exceeded) {
                        return@useResponse RemoteResult.Failure(
                            "dsh/session-export-too-large",
                            "Session export exceeds ${MAX_FILE_EXPORT_BYTES / (1024 * 1024)} MiB limit",
                        )
                    }
                    if (targetFile.exists() && !targetFile.delete()) {
                        return@useResponse RemoteResult.Failure(
                            "dsh/session-export-io",
                            "Cannot replace ${targetFile.name}",
                        )
                    }
                    if (!tmp.renameTo(targetFile)) {
                        return@useResponse RemoteResult.Failure(
                            "dsh/session-export-io",
                            "Cannot finalize ${targetFile.name}",
                        )
                    }
                    completed = true
                    RemoteResult.Success(total)
                } finally {
                    if (!completed && tmp.exists()) {
                        runCatching { tmp.delete() }
                    }
                }
            }
        }.getOrElse { e ->
            RemoteResult.Failure("dsh/session-export-network", e.message ?: "export failed")
        }
    }

    /** `/api/changes.summary`. */
    override suspend fun fetchChangesSummary(
        hostId: String,
        sessionId: String,
        seq: Long,
    ): RemoteResult<ChangesSummaryInfo> = withContext(Dispatchers.IO) {
        val url = baseUrl.toHttpUrlOrNull()?.newBuilder()
            ?.addPathSegment("api")
            ?.addPathSegment("changes.summary")
            ?.addQueryParameter("sessionId", sessionId)
            ?.addQueryParameter("seq", seq.toString())
            ?.build()
            ?: return@withContext RemoteResult.Failure("dsh/changes-summary", "Invalid baseUrl")
        val buildRequest = { Request.Builder().url(url).get().build() }
        runSuspendCatching {
            conn.executeWithAuth(buildRequest, retryOnAuth = true).use { response ->
                if (!response.isSuccessful) {
                    if (conn.isAuthFailureCode(response.code)) return@use conn.authFailure(response.code)
                    return@use RemoteResult.Failure("dsh/changes-summary", "HTTP ${response.code}")
                }
                val value = json.parseHostJson(response.body?.string().orEmpty()) as? JsonObject
                    ?: return@use RemoteResult.Failure("dsh/changes-summary", "malformed")
                val files = (value["files"] as? JsonArray)?.mapNotNull { item ->
                    val obj = item as? JsonObject ?: return@mapNotNull null
                    val path = obj.optString("path") ?: return@mapNotNull null
                    ChangedFileInfo(
                        path = path,
                        display = obj.optString("display") ?: path,
                        added = obj.optInt("added") ?: 0,
                        deleted = obj.optInt("deleted") ?: 0,
                        binary = obj.optBoolean("binary") ?: false,
                        oversized = obj.optBoolean("oversized") ?: false,
                    )
                } ?: emptyList()
                val total = value.optInt("total")?.takeIf { it > 0 } ?: files.size
                RemoteResult.Success(
                    ChangesSummaryInfo(
                        turn = value.optInt("turn") ?: 0,
                        seq = seq,
                        files = files,
                        total = total,
                        added = value.optInt("added") ?: 0,
                        deleted = value.optInt("deleted") ?: 0,
                    ),
                )
            }
        }.getOrElse { e ->
            RemoteResult.Failure("dsh/changes-summary-network", e.message ?: "summary failed")
        }
    }

    /** `/api/changes.diff`. */
    override suspend fun fetchChangesDiff(
        hostId: String,
        sessionId: String,
        seq: Long,
        index: Int,
    ): RemoteResult<ChangesDiffInfo> = withContext(Dispatchers.IO) {
        val url = baseUrl.toHttpUrlOrNull()?.newBuilder()
            ?.addPathSegment("api")
            ?.addPathSegment("changes.diff")
            ?.addQueryParameter("sessionId", sessionId)
            ?.addQueryParameter("seq", seq.toString())
            ?.addQueryParameter("index", index.toString())
            ?.build()
            ?: return@withContext RemoteResult.Failure("dsh/changes-diff", "Invalid baseUrl")
        val buildRequest = { Request.Builder().url(url).get().build() }
        runSuspendCatching {
            conn.executeWithAuth(buildRequest, retryOnAuth = true).use { response ->
                if (!response.isSuccessful) {
                    if (conn.isAuthFailureCode(response.code)) return@use conn.authFailure(response.code)
                    return@use RemoteResult.Failure("dsh/changes-diff", "HTTP ${response.code}")
                }
                val value = json.parseHostJson(response.body?.string().orEmpty()) as? JsonObject
                    ?: return@use RemoteResult.Failure("dsh/changes-diff", "malformed")
                val hunks = (value["hunks"] as? JsonArray)?.mapNotNull { item ->
                    val obj = item as? JsonObject ?: return@mapNotNull null
                    DiffHunkInfo(
                        oldStart = obj.optInt("oldStart") ?: 0,
                        oldLines = obj.optInt("oldLines") ?: 0,
                        newStart = obj.optInt("newStart") ?: 0,
                        newLines = obj.optInt("newLines") ?: 0,
                        lines = (obj["lines"] as? JsonArray)
                            ?.mapNotNull { line -> (line as? JsonPrimitive)?.contentOrNull }
                            ?: emptyList(),
                    )
                } ?: emptyList()
                val path = value.optString("path").orEmpty()
                RemoteResult.Success(
                    ChangesDiffInfo(
                        kind = value.optString("kind") ?: "text",
                        path = path,
                        display = value.optString("display") ?: path,
                        hunks = hunks,
                        before = value.optBoolean("before") ?: false,
                        after = value.optBoolean("after") ?: false,
                        coarse = value.optBoolean("coarse") ?: false,
                    ),
                )
            }
        }.getOrElse { e ->
            RemoteResult.Failure("dsh/changes-diff-network", e.message ?: "diff failed")
        }
    }

    companion object {
        const val MAX_MEMORY_EXPORT_BYTES: Long = 16L * 1024 * 1024
        const val MAX_FILE_EXPORT_BYTES: Long = 128L * 1024 * 1024
    }
}
