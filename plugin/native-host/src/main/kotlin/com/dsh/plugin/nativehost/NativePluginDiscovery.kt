package com.dsh.plugin.nativehost

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import com.deepseek.dsh.plugin.nativesdk.contract.PluginCapabilities

/**
 * Снимок установленного нативного компаньона.
 *
 * @property pluginId id плагина (`dsh.plugin.id`), совпадает с префиксом componentId JS-плагина.
 * @property packageName имя пакета компаньона APK.
 * @property version версия плагина (из descriptor.version).
 * @property versionCode versionCode APK.
 * @property apiVersion версия ABI нативного SDK, под которую собран компаньон.
 * @property minAppVersion минимальный код версии приложения.
 * @property signatureFingerprint отпечаток сертификата подписи (SHA-256) — для обнаружения подмены.
 * @property status состояние; подключаются только READY.
 * @property serviceComponent компонент Service плагина (для bindService).
 * @property jsPackage адрес парного JS-плагина (`dsh.plugin.jsPackage`).
 * @property lastUpdateTime время установки/обновления APK (мс).
 * @property declaredCapabilities возможности, объявленные в manifest meta-data (`dsh.plugin.capabilities`).
 * @property allowedUrlHosts домены, объявленные в manifest meta-data (`dsh.plugin.urlHosts`).
 */
data class InstalledNativePlugin(
    val pluginId: String,
    val packageName: String,
    val version: Int,
    val versionCode: Int,
    val apiVersion: Int,
    val minAppVersion: Int,
    val signatureFingerprint: String,
    val status: Status,
    val serviceComponent: ComponentName,
    val jsPackage: String? = null,
    val lastUpdateTime: Long = 0L,
    val declaredCapabilities: Set<String> = emptySet(),
    val allowedUrlHosts: Set<String> = emptySet(),
) {
    /** true для устаревшего v1-компаньона (`apiVersion < 2`) без IPC Bound Service (INCOMPATIBLE_V1). */
    val isIncompatibleV1: Boolean
        get() = apiVersion < NativeAbi.MIN_SUPPORTED

    /**
     * - READY: пользователь одобрил, имя пакета и подпись совпадают с одобренными — можно привязать сервис по IPC.
     * - UNTRUSTED: найден впервые, не одобрен; привязка не выполняется.
     * - SIGNATURE_MISMATCH: у того же pluginId другое имя пакета или подпись — не привязывается.
     */
    enum class Status { READY, UNTRUSTED, ABI_TOO_NEW, APP_TOO_OLD, SIGNATURE_MISMATCH, DISABLED }
}

/**
 * Поиск плагинов: компаньоны APK, объявившие сервис `com.deepseek.dsh.action.PLUGIN_UI`,
 * защищённый signature-разрешением `${bindPluginPermission}`. Читается только meta-data,
 * код не загружается и сервис не запускается.
 */
class NativePluginDiscovery(private val context: Context) {

    /**
     * Полное сканирование установленных нативных компаньонов.
     *
     * @param appVersionCode код версии приложения (для проверки ABI).
     * @param supportedApiVersion версия ABI нативного SDK приложения.
     * @param pins одобренные пользователем pluginId → (имя пакета, отпечаток), см. [NativePluginTrustStore].
     * @param expectedBindPermission ожидаемое signature-разрешение сервиса (`${bindPluginPermission}`).
     */
    fun scan(
        appVersionCode: Int,
        supportedApiVersion: Int,
        pins: Map<String, NativePluginPin>,
        expectedBindPermission: String,
    ): List<InstalledNativePlugin> {
        if (expectedBindPermission.isBlank()) return emptyList()
        val pm = context.packageManager
        val intent = Intent(ACTION_PLUGIN_UI)
        val services = pm.queryIntentServices(intent, PackageManager.GET_META_DATA)
        return services.mapNotNull { resolveInfo ->
            val serviceInfo = resolveInfo.serviceInfo ?: return@mapNotNull null
            // Защита от подмены и открытых сервисов: сервис компаньона обязан требовать ${bindPluginPermission}.
            if (serviceInfo.permission != expectedBindPermission) return@mapNotNull null
            val meta = serviceInfo.metaData ?: return@mapNotNull null

            val pluginId = meta.getString(META_ID)?.trim()?.takeIf(::isValidPluginId) ?: return@mapNotNull null
            val apiVersion = meta.getInt(META_API_VERSION, -1).takeIf { it >= 0 } ?: return@mapNotNull null
            val minAppVersion = meta.getInt(META_MIN_APP_VERSION, 0)
            val jsPackage = meta.getString(META_JS_PACKAGE)?.takeIf { it.isNotBlank() }
            val declaredCapabilities = parseCapabilities(meta.getString(META_CAPABILITIES))
            val allowedUrlHosts = parseUrlHosts(meta.getString(META_URL_HOSTS))
            val packageName = serviceInfo.packageName
            val fingerprint = signingFingerprint(pm, packageName) ?: return@mapNotNull null

            val pkgInfo = runCatching { pm.getPackageInfo(packageName, 0) }.getOrNull()
            val versionCode = pkgInfo?.let { androidx.core.content.pm.PackageInfoCompat.getLongVersionCode(it).toInt() } ?: 0
            val lastUpdateTime = pkgInfo?.lastUpdateTime ?: 0L

            val trustVerdict = NativePluginTrustPolicy.evaluate(packageName, fingerprint, pins[pluginId])
            val status = resolveStatus(
                apiVersion = apiVersion,
                supportedApiVersion = supportedApiVersion,
                minAppVersion = minAppVersion,
                appVersionCode = appVersionCode,
                trustVerdict = trustVerdict,
            )

            InstalledNativePlugin(
                pluginId = pluginId,
                packageName = packageName,
                version = meta.getInt(META_VERSION, 1),
                versionCode = versionCode,
                apiVersion = apiVersion,
                minAppVersion = minAppVersion,
                signatureFingerprint = fingerprint,
                status = status,
                serviceComponent = ComponentName(packageName, serviceInfo.name),
                jsPackage = jsPackage,
                lastUpdateTime = lastUpdateTime,
                declaredCapabilities = declaredCapabilities,
                allowedUrlHosts = allowedUrlHosts,
            )
        }
    }

    internal companion object {
        private val PLUGIN_ID_REGEX = Regex("^[a-z0-9][a-z0-9._-]{1,127}$")
        private val HOST_REGEX = Regex("^[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?(?:\\.[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?)+$")

        fun isValidPluginId(id: String): Boolean = PLUGIN_ID_REGEX.matches(id)

        /**
         * Вычислить статус компаньона: v1-плагины (`apiVersion < NativeAbi.MIN_SUPPORTED`, INCOMPATIBLE_V1)
         * и слишком новые ABI отклоняются fail-closed со статусом [InstalledNativePlugin.Status.ABI_TOO_NEW]
         * («Обновите плагин»), сохраняя обратную совместимость enum с модулем `app`.
         */
        fun resolveStatus(
            apiVersion: Int,
            supportedApiVersion: Int,
            minAppVersion: Int,
            appVersionCode: Int,
            trustVerdict: NativePluginTrustPolicy.Verdict,
        ): InstalledNativePlugin.Status = when {
            apiVersion < NativeAbi.MIN_SUPPORTED -> InstalledNativePlugin.Status.ABI_TOO_NEW
            apiVersion > supportedApiVersion -> InstalledNativePlugin.Status.ABI_TOO_NEW
            minAppVersion > appVersionCode -> InstalledNativePlugin.Status.APP_TOO_OLD
            else -> when (trustVerdict) {
                NativePluginTrustPolicy.Verdict.TRUSTED -> InstalledNativePlugin.Status.READY
                NativePluginTrustPolicy.Verdict.UNTRUSTED -> InstalledNativePlugin.Status.UNTRUSTED
                NativePluginTrustPolicy.Verdict.MISMATCH -> InstalledNativePlugin.Status.SIGNATURE_MISMATCH
            }
        }

        fun parseCapabilities(raw: String?): Set<String> {
            if (raw.isNullOrBlank()) return emptySet()
            return raw.split(',', ';', ' ')
                .map { it.trim() }
                .filter { it in PluginCapabilities.ALL }
                .toSet()
        }

        fun parseUrlHosts(raw: String?): Set<String> {
            if (raw.isNullOrBlank()) return emptySet()
            return raw.split(',', ';', ' ')
                .map { it.trim().lowercase().removePrefix(".") }
                .filter { HOST_REGEX.matches(it) }
                .toSet()
        }

        /**
         * Отпечаток SHA-256 сертификата подписи пакета (нижний регистр, без разделителей).
         * APK с несколькими подписантами отклоняются.
         */
        fun signingFingerprint(pm: PackageManager, packageName: String): String? = runCatching {
            val cert = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.P) {
                val info = pm.getPackageInfo(packageName, PackageManager.GET_SIGNING_CERTIFICATES)
                val signingInfo = info.signingInfo ?: return null
                if (signingInfo.hasMultipleSigners()) return null
                signingInfo.apkContentsSigners?.singleOrNull()?.toByteArray() ?: return null
            } else {
                @Suppress("DEPRECATION")
                val info = pm.getPackageInfo(packageName, PackageManager.GET_SIGNATURES)
                @Suppress("DEPRECATION")
                info.signatures?.singleOrNull()?.toByteArray() ?: return null
            }
            val digest = java.security.MessageDigest.getInstance("SHA-256").digest(cert)
            digest.joinToString("") { "%02x".format(it) }
        }.getOrNull()

        const val ACTION_PLUGIN_UI = "com.deepseek.dsh.action.PLUGIN_UI"
        const val META_ID = "dsh.plugin.id"
        const val META_API_VERSION = "dsh.plugin.apiVersion"
        const val META_MIN_APP_VERSION = "dsh.plugin.minAppVersion"
        const val META_VERSION = "dsh.plugin.version"
        const val META_JS_PACKAGE = "dsh.plugin.jsPackage"
        const val META_CAPABILITIES = "dsh.plugin.capabilities"
        const val META_URL_HOSTS = "dsh.plugin.urlHosts"
    }
}
