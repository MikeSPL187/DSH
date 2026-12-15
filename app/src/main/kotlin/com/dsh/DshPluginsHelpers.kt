package com.dsh

import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.OpenableColumns
import com.dsh.core.designsystem.kit.ToastState
import com.dsh.core.model.WorkspacePathGuard
import com.dsh.feature.settings.logic.ToolCallLog
import com.dsh.feature.settings.ui.PluginPerm
import com.dsh.feature.settings.ui.PluginSetting
import com.dsh.feature.settings.ui.TrustCandidate
import com.dsh.plugin.nativehost.InstalledNativePlugin
import com.dsh.runtime.host.SafeFiles
import com.dsh.runtime.host.SafeZip
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import java.io.File
import java.text.DateFormat
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Date
import java.util.Locale

internal fun bundleDir(rootfs: File, name: String): File? {
    val modulesRoot = File(rootfs, "root/.dsh/profiles/web/node_modules")
    return WorkspacePathGuard.resolveInside(modulesRoot, name, allowRoot = false)
}

/** Буква и оттенок иконки — по имени, чтобы у плагина всегда был свой цвет. */
internal fun pluginHue(id: String): Float = ((id.hashCode().toLong() and 0x7fffffff) % 360).toFloat()

internal fun pluginLetter(name: String): String = name.trim().firstOrNull { it.isLetterOrDigit() }?.uppercase() ?: "?"

/** Лист доверия для нативного плагина, найденного при сканировании. */
internal fun trustOf(context: Context, n: InstalledNativePlugin): TrustCandidate {
    val pm = context.packageManager
    val info = runCatching { pm.getPackageInfo(n.packageName, PackageManager.GET_PERMISSIONS) }.getOrNull()
    val label = info?.applicationInfo?.loadLabel(pm)?.toString() ?: n.pluginId.substringAfterLast('.')
    return TrustCandidate(
        id = n.pluginId,
        name = label,
        letter = pluginLetter(label),
        hue = pluginHue(n.pluginId),
        version = info?.versionName ?: n.version.toString(),
        pkg = n.packageName,
        cert = fullCert(n.signatureFingerprint),
        perms = permsOf(context, info, forTrust = true),
        changed = n.status == InstalledNativePlugin.Status.SIGNATURE_MISMATCH,
    )
}

/** Полный отпечаток `A1:7C:…:9B` (верхний регистр, через двоеточие). */
internal fun fullCert(fp: String): String =
    (if (fp.contains(':')) fp.split(':') else fp.chunked(2)).joinToString(":") { it.uppercase(Locale.ROOT) }

/** `A1:7C:0E…54:9B` из полного отпечатка. */
internal fun shortCert(fp: String): String {
    val parts = if (fp.contains(':')) fp.split(':') else fp.chunked(2)
    val up = parts.map { it.uppercase(Locale.ROOT) }
    return if (up.size > 5) up.take(3).joinToString(":") + "…" + up.takeLast(2).joinToString(":") else up.joinToString(":")
}

internal fun shortDay(millis: Long): String =
    DateTimeFormatter.ofPattern("d MMM", Locale.getDefault())
        .format(Instant.ofEpochMilli(millis).atZone(ZoneId.systemDefault()))
        .trimEnd('.')

/** Разрешения Android, которые плагин запросил, — понятными словами. */
internal fun permsOf(context: Context, info: PackageInfo?, forTrust: Boolean = false): List<PluginPerm> {
    info ?: return emptyList()
    val known = linkedMapOf(
        "android.permission.INTERNET" to ("globe" to R.string.plr_perm_internet),
        "android.permission.POST_NOTIFICATIONS" to ("bell" to R.string.plr_perm_notifications),
        "android.permission.CAMERA" to ("camera" to R.string.plr_perm_camera),
        "android.permission.RECORD_AUDIO" to ("mic" to R.string.plr_perm_mic),
        "android.permission.ACCESS_FINE_LOCATION" to ("pin" to R.string.plr_perm_location),
        "android.permission.READ_CONTACTS" to ("msg" to R.string.plr_perm_contacts),
        "android.permission.READ_EXTERNAL_STORAGE" to ("folder" to R.string.plr_perm_files),
        "android.permission.MANAGE_EXTERNAL_STORAGE" to ("folder" to R.string.plr_perm_files),
    )
    val req = info.requestedPermissions.orEmpty()
    val flags = info.requestedPermissionsFlags ?: IntArray(req.size)
    return req.mapIndexedNotNull { i, p ->
        val (icon, name) = known[p] ?: return@mapIndexedNotNull null
        val granted = (flags.getOrElse(i) { 0 } and PackageInfo.REQUESTED_PERMISSION_GRANTED) != 0
        PluginPerm(
            icon,
            context.getString(name),
            if (forTrust) "" else context.getString(if (granted) R.string.plr_perm_granted else R.string.plr_perm_denied),
            granted,
        )
    }.distinctBy { it.name }
}

/** Поле Config-схемы → настройка: переключатель или варианты (union из const). */
internal fun settingOf(ns: String, key: String, node: FormNode, value: JsonElement?): PluginSetting? {
    val label = (node.meta["description"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() } ?: key
    val current = value ?: node.meta["default"]
    return when (node.type) {
        "boolean" -> PluginSetting("$ns|$key", label, emptyList(), 0, toggle = (current as? JsonPrimitive)?.booleanOrNull ?: false)
        "union" -> {
            val options = node.list.takeIf { l -> l.isNotEmpty() && l.all { it.type == "const" } } ?: return null
            if (options.size > 4) return null
            val names = options.map { (it.constValue as? JsonPrimitive)?.contentOrNull ?: "?" }
            PluginSetting("$ns|$key", label, names, options.indexOfFirst { it.constValue == current }.coerceAtLeast(0))
        }
        else -> null
    }
}

/** Имя пакета npm (можно с версией) или ссылка на репозиторий GitHub; иначе null. */
internal fun normalizeSpec(link: String): String? {
    val t = link.trim()
    if (t.isEmpty()) return null
    if (Regex("""^(?:https://)?(?:www\.)?github\.com/[^/\s#]+/[^/\s#]+?(?:\.git)?(?:#\S+)?/?$""", RegexOption.IGNORE_CASE).matches(t)) return t
    if (Regex("""^(@[a-z0-9-~][a-z0-9-._~]*/)?[a-z0-9-~][a-z0-9-._~]*(@[\w.^~<>=*| -]+)?$""").matches(t)) return t
    return null
}

internal suspend fun installFromFile(context: Context, uri: Uri, d: PluginDeps, toast: ToastState) {
    val name = runCatching {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        }
    }.getOrNull().orEmpty().lowercase(Locale.ROOT)
    if (name.endsWith(".apk") || context.contentResolver.getType(uri) == "application/vnd.android.package-archive") {
        runCatching {
            context.startActivity(
                Intent(Intent.ACTION_VIEW).setDataAndType(uri, "application/vnd.android.package-archive")
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK),
            )
        }.onFailure {
            toast.show(context.getString(R.string.plr_apk_launch_failed))
        }
        return
    }
    val mime = context.contentResolver.getType(uri).orEmpty().lowercase(Locale.ROOT)
    val isTarGz = name.endsWith(".tgz") || name.endsWith(".tar.gz") || mime == "application/gzip" || mime == "application/x-gzip"
    val dirName = "upload-" + System.currentTimeMillis()
    val root = withContext(Dispatchers.IO) {
        runCatching {
            val uploads = File(d.installCacheDir, "plugin-upload")
            uploads.listFiles()?.forEach { SafeFiles.deleteTree(it) }
            val dest = File(uploads, dirName)
            try {
                context.contentResolver.openInputStream(uri)!!.use { stream ->
                    if (isTarGz) SafeZip.extractTarGz(stream, dest) else SafeZip.extract(stream, dest)
                }
            } catch (error: Exception) {
                SafeFiles.deleteTree(dest)
                throw error
            }
            val single = dest.listFiles()?.singleOrNull()?.takeIf { it.isDirectory && !File(dest, "package.json").exists() }
            "/cache/plugin-upload/$dirName" + (single?.let { "/" + it.name } ?: "")
        }.getOrNull()
    } ?: return toast.show(context.getString(R.string.plr_file_failed))
    val result = d.install(root)
    val msg = when {
        result.isSuccess -> context.getString(R.string.plr_file_done)
        else -> (result.exceptionOrNull() as? ThirdPartyPluginsDisabled)?.message ?: context.getString(R.string.plr_file_failed)
    }
    toast.show(msg)
}

internal fun callTime(context: Context, at: Long): String {
    val day = dayLabel(context, at)
    return if (day == context.getString(R.string.plr_today)) DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(at)) else day
}

internal fun dayLabel(context: Context, at: Long): String {
    val d = Instant.ofEpochMilli(at).atZone(ZoneId.systemDefault()).toLocalDate()
    val today = LocalDate.now()
    return when (d) {
        today -> context.getString(R.string.plr_today)
        today.minusDays(1) -> context.getString(R.string.plr_yesterday)
        else -> shortDay(at)
    }
}

internal fun durationLabel(context: Context, ms: Long): String = when {
    ms < 1_000 -> context.getString(R.string.plr_dur_s, String.format(Locale.getDefault(), "%.1f", ms / 1000.0))
    ms < 60_000 -> context.getString(R.string.plr_dur_s, (ms / 1000).toString())
    else -> context.getString(R.string.plr_dur_m, ms / 60_000, (ms / 1000) % 60)
}

internal fun callResult(context: Context, e: ToolCallLog.Entry): String = when (e.result) {
    "allowed" -> context.getString(R.string.plr_call_allowed)
    "denied" -> context.getString(R.string.plr_call_denied)
    "auto-allowed" -> context.getString(R.string.plr_call_auto_allowed)
    "auto-denied" -> context.getString(R.string.plr_call_auto_denied)
    else -> e.result.ifBlank { context.getString(if (e.status == "err") R.string.plr_call_err else R.string.plr_call_ok) }
}

/**
 * Название плагина для списка. Если Host не прислал названия (или прислал имя пакета —
 * «@deepseek-ai/dsh-base», «web-app»), оно делается из имени пакета.
 */
internal fun pluginDisplayName(title: String?, packageName: String): String {
    val t = title?.trim().orEmpty()
    val last = packageName.substringAfterLast('/')
    val looksRaw = t.isEmpty() || t == packageName || t == last || (t.contains('-') && !t.contains(' ') && t == t.lowercase())
    if (!looksRaw) return t
    val base = (t.ifEmpty { last }).substringAfterLast('/')
        .removePrefix("dsh-").removeSuffix("-plugin").removeSuffix("-bundle").removeSuffix("-profile")
        .replace('-', ' ').replace('_', ' ').trim()
    val words = base.split(' ').filter { it.isNotEmpty() }.map { w -> if (w.lowercase() in PLUGIN_ACRONYMS) w.uppercase() else w }
    return words.joinToString(" ").replaceFirstChar { it.uppercase() }.ifEmpty { last }
}

private val PLUGIN_ACRONYMS = setOf("acp", "sdk", "mcp", "api", "ui", "cli", "lsp", "ai", "pr", "ci", "ssh", "http", "url", "json", "yaml", "sql")
