package com.dsh.feature.settings

import com.dsh.core.designsystem.kit.*
import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.URL

/** Свой репозиторий приложения (G-46): обновления, «Что нового» и «Лицензии» — только отсюда. */
const val DSH_GITHUB_REPO = "MikeSPL187/DSH"
const val DSH_RELEASES_PAGE = "https://github.com/$DSH_GITHUB_REPO/releases"
private const val RELEASES_PER_PAGE = 100
private const val MAX_RELEASE_PAGES = 5

private fun releasesPageUrl(page: Int): String =
    "https://api.github.com/repos/$DSH_GITHUB_REPO/releases?per_page=$RELEASES_PER_PAGE&page=$page"

/** Лицензии сторонних компонентов (proot — GPL-2.0) в нашем репозитории. */
const val DSH_LICENSES_PAGE = "https://github.com/$DSH_GITHUB_REPO/tree/HEAD/third_party"

/** Релиз из ответа GitHub — только то, что нужно для выбора. */
internal data class ReleaseEntry(val tag: String, val draft: Boolean, val prerelease: Boolean)

/** Числовая часть версии: `1.0.6` → [1, 0, 6]; `1.0-debug` → [1, 0]; не версия — null. */
internal fun versionNumbers(version: String): List<Int>? {
    val core = version.trim().removePrefix("v").substringBefore('-').substringBefore('+')
    if (core.isEmpty()) return null
    return core.split('.').map { it.toIntOrNull() ?: return null }
}

/**
 * [candidate] новее [current] (G-18): сравниваются числа (`1.0.10` > `1.0.9`), недостающие — нули.
 * Суффикс сборки текущей версии (`-debug`) не учитывается; не версия — не новее.
 */
internal fun isNewerVersion(candidate: String, current: String): Boolean {
    val a = versionNumbers(candidate) ?: return false
    val b = versionNumbers(current) ?: return false
    for (i in 0 until maxOf(a.size, b.size)) {
        val d = a.getOrElse(i) { 0 } - b.getOrElse(i) { 0 }
        if (d != 0) return d > 0
    }
    return false
}

/** Тег релиза приложения без префикса; другие теги (rootfs-*, плагины) — null. */
internal fun appReleaseVersion(tag: String): String? =
    listOf("android-v", "app-v").firstOrNull { tag.startsWith(it) }?.let { tag.removePrefix(it) }?.takeIf { versionNumbers(it) != null }

/** Самый новый выпущенный релиз приложения: без черновиков и предрелизов. */
internal fun pickLatestRelease(releases: List<ReleaseEntry>): ReleaseEntry? =
    releases.filter { !it.draft && !it.prerelease && appReleaseVersion(it.tag) != null }
        .reduceOrNull { best, next -> if (isNewerVersion(appReleaseVersion(next.tag)!!, appReleaseVersion(best.tag)!!)) next else best }

/** Ссылка релиза — только на наш репозиторий, иначе страница релизов. */
internal fun safeReleaseUrl(url: String?): String =
    url?.takeIf { it.startsWith("https://github.com/$DSH_GITHUB_REPO/") } ?: DSH_RELEASES_PAGE

data class DshUpdateInfo(
    val tag: String,
    val name: String,
    val body: String,
    val htmlUrl: String,
)

/**
 * Обновления: после запуска тихо проверяется GitHub Release; «Новая версия» видна, только если она есть.
 *
 * Здесь только обновление **самого APK**. Обновления bridge-плагина и rootfs оценивает
 * [com.dsh.runtime.host.HostRuntimeManager.assessUpdates]:
 * плагин обязателен, образ необязателен; оба показываются только в настройках и не прерывают запуск.
 */
object UpdateCenter {
    private val _update = MutableStateFlow<DshUpdateInfo?>(null)
    val update: StateFlow<DshUpdateInfo?> = _update.asStateFlow()

    private val _checking = MutableStateFlow(false)
    val checking: StateFlow<Boolean> = _checking.asStateFlow()

    private val _error = MutableStateFlow<String?>(null)
    val error: StateFlow<String?> = _error.asStateFlow()

    private val checkMutex = kotlinx.coroutines.sync.Mutex()
    private const val MAX_RELEASES_RESPONSE_BYTES = 1024 * 1024

    @Volatile
    private var checked = false

    fun currentVersion(context: Context): String = runCatching {
        context.packageManager.getPackageInfo(context.packageName, 0).versionName
    }.getOrNull().orEmpty().ifBlank { "1.0.0" }

    fun hasUpdate(context: Context): Boolean {
        val latest = _update.value ?: return false
        return isNewerVersion(latest.tag, currentVersion(context))
    }

    suspend fun check(context: Context) {
        // Сериализуем проверки через Mutex: нет гонки флагов, а при отмене первого вызова ожидающий выполнит проверку (DSH-093).
        checkMutex.withLock {
            _checking.value = true
            _error.value = null
            try {
                val (info, foundAnyOrExhausted) = withContext(Dispatchers.IO) {
                    var bestEntry: ReleaseEntry? = null
                    var bestInfo: DshUpdateInfo? = null
                    var exhausted = false
                    for (page in 1..MAX_RELEASE_PAGES) {
                        val connection = (URL(releasesPageUrl(page)).openConnection() as HttpURLConnection).apply {
                            connectTimeout = 10_000
                            readTimeout = 10_000
                            instanceFollowRedirects = false
                            setRequestProperty("Accept", "application/vnd.github+json")
                            setRequestProperty("User-Agent", "dsh-android")
                        }
                        try {
                            if (connection.responseCode !in 200..299) {
                                error(context.getString(R.string.st_update_http_error, connection.responseCode))
                            }
                            val body = readBoundedUtf8(
                                connection.inputStream,
                                MAX_RELEASES_RESPONSE_BYTES,
                                context.getString(R.string.st_update_too_large),
                            )
                            val root = org.json.JSONArray(body)
                            // Источник обновлений — только выпущенные релизы самого приложения; rootfs-*, черновики
                            // и предрелизы пропускаются, из всех страниц выбирается старшая semver-версия (DSH-093).
                            val items = (0 until root.length()).mapNotNull { root.optJSONObject(it) }
                            val pageBest = pickLatestRelease(
                                items.map { ReleaseEntry(it.optString("tag_name"), it.optBoolean("draft"), it.optBoolean("prerelease")) },
                            )
                            if (pageBest != null) {
                                val currentBest = bestEntry
                                if (currentBest == null || isNewerVersion(appReleaseVersion(pageBest.tag)!!, appReleaseVersion(currentBest.tag)!!)) {
                                    val release = items.first { it.optString("tag_name") == pageBest.tag }
                                    bestEntry = pageBest
                                    bestInfo = DshUpdateInfo(
                                        tag = appReleaseVersion(pageBest.tag)!!,
                                        name = release.optString("name").ifBlank { pageBest.tag },
                                        body = release.optString("body"),
                                        htmlUrl = safeReleaseUrl(release.optString("html_url")),
                                    )
                                }
                            }
                            if (root.length() < RELEASES_PER_PAGE) {
                                exhausted = true
                                break
                            }
                        } finally {
                            connection.disconnect()
                        }
                    }
                    bestInfo to (bestInfo != null || exhausted)
                }
                if (foundAnyOrExhausted) checked = true
                _update.value = info?.takeIf { isNewerVersion(it.tag, currentVersion(context)) }
            } catch (ce: kotlinx.coroutines.CancellationException) {
                throw ce
            } catch (t: Throwable) {
                _error.value = t.message?.takeIf { it.isNotBlank() } ?: context.getString(R.string.st_update_check_failed)
            } finally {
                _checking.value = false
            }
        }
    }

    private fun readBoundedUtf8(input: java.io.InputStream, maxBytes: Int, tooLargeMessage: String): String {
        val out = java.io.ByteArrayOutputStream(minOf(maxBytes, 16 * 1024))
        val buf = ByteArray(8 * 1024)
        var total = 0
        input.use { stream ->
            while (true) {
                val n = stream.read(buf)
                if (n < 0) break
                total += n
                if (total > maxBytes) {
                    throw java.io.IOException(tooLargeMessage)
                }
                out.write(buf, 0, n)
            }
        }
        return out.toString(Charsets.UTF_8.name())
    }

    suspend fun ensureChecked(context: Context) {
        if (!checked) check(context)
    }
}




