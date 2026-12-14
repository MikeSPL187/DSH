package com.dsh.runtime.host

import android.content.Context
import java.io.File

/**
 * Управление патчами runtime и слоем подключения плагинов в `cordis.patch.yml` web-app.
 * Выделено из [DefaultHostRuntimeManager] для модульности и простоты тестирования.
 */
internal class RuntimePatchCoordinator(
    private val context: Context,
    private val layout: RuntimeLayout,
) {
    /**
     * Установить политику согласия Android и рабочую временную папку Host.
     * Все Android-патчи движка агента вшиты в исходники MikeSPL187/DSH-agent (`DSH_ANDROID=1`).
     */
    fun applyBundledRuntimePatches() {
        val policy = context.assets.open("rootfs-patches/android-consent-policy.mjs").bufferedReader().use { it.readText() }
        val policyFile = File(layout.rootfsDir, "root/.dsh/android-consent-policy.mjs")
        policyFile.parentFile?.mkdirs()
        if (!policyFile.isFile || policyFile.readText() != policy) writeTextAtomically(policyFile, policy)
        File(layout.rootfsDir, "root/.dsh/tmp").mkdirs()
    }

    /** Добавить строку Loader установленным сторонним плагинам с клиентской половиной (`dsh.client`). */
    fun applyInstalledPluginRows(preloadedProtectedPatches: List<String>? = null) {
        val webAppPatch = webAppPatchFile()
        if (!webAppPatch.isFile) return
        val profileModules = File(layout.rootfsDir, "root/.dsh/profiles/web/node_modules")
        val packages = profileModules.listFiles()?.filter { it.isDirectory } ?: return
        runCatching {
            WebAppPatchStore.withPatchLock {
                var current = webAppPatch.readText()
                val protectedPatches = preloadedProtectedPatches ?: readInstalledBundlePatches(profileModules)
                val (pruned, removed) = prunePluginRows(current, protectedPatches)
                var changed = false
                if (removed.isNotEmpty()) {
                    current = pruned
                    changed = true
                }
                val appended = StringBuilder()
                for (dir in packages) {
                    val name = dir.name
                    if (name == "@deepseek-ai" || name.startsWith(".")) continue
                    if (name.startsWith("@")) {
                        dir.listFiles()?.forEach { scoped ->
                            if (!scoped.isDirectory) return@forEach
                            val scopedName = "${name}/${scoped.name}"
                            if (!declaresClientHalf(scoped)) return@forEach
                            if (rowMounted(current, scopedName) || appended.contains(scopedName)) return@forEach
                            appended.appendLine().append("- insert:").appendLine().append("    - id: \"").append(scopedName).append("\"")
                                .appendLine().append("      name: \"").append(scopedName).append("\"").appendLine()
                        }
                        continue
                    }
                    if (name == BridgePluginManifest.DEFAULT_PACKAGE) continue
                    if (rowMounted(current, name) || appended.contains(name)) continue
                    if (!declaresClientHalf(dir)) continue
                    appended.appendLine().append("- insert:").appendLine().append("    - id: ").append(name)
                        .appendLine().append("      name: ").append(name).appendLine()
                }
                if (appended.isNotEmpty()) {
                    current += appended.toString()
                    changed = true
                }
                if (changed) WebAppPatchStore.atomicWrite(webAppPatch, current)
            }
        }
    }

    /** Перед запуском починить висящие строки подключения в патче слоя web-app. */
    fun sanitizeWebAppPatchRows(preloadedProtectedPatches: List<String>? = null) {
        val webAppPatch = webAppPatchFile()
        if (!webAppPatch.isFile) return
        try {
            WebAppPatchStore.withPatchLock {
                val original = webAppPatch.readText()
                val profileModules = File(layout.rootfsDir, "root/.dsh/profiles/web/node_modules")
                val protectedPatches = preloadedProtectedPatches ?: readInstalledBundlePatches(profileModules)
                val bridgeInstalled = pluginPackageInstalled(BridgePluginManifest.DEFAULT_PACKAGE)
                val (sanitized, dropped) = dropDanglingMountRows(
                    text = original,
                    protectedPatches = protectedPatches,
                    dropBridgeRow = !bridgeInstalled,
                )
                if (dropped.isEmpty() || sanitized == original) return@withPatchLock
                WebAppPatchStore.atomicWrite(webAppPatch, sanitized)
                dropped.forEach { name ->
                    android.util.Log.w(TAG, "web-app patch: removed stale plugin mount line: $name")
                }
            }
        } catch (e: Exception) {
            android.util.Log.w(TAG, "web-app patch: failed to check mount lines", e)
        }
    }

    /** Подключить bridge-плагин к слою web-app, если пакет установлен. */
    fun applyBridgeBundleRow() {
        val webAppPatch = webAppPatchFile()
        if (!webAppPatch.isFile) return
        if (!pluginPackageInstalled(BridgePluginManifest.DEFAULT_PACKAGE)) return
        val row = runCatching {
            context.assets.open("rootfs-patches/bridge-bundle-row.yml").bufferedReader().use { it.readText() }
        }.getOrNull() ?: return
        runCatching {
            WebAppPatchStore.withPatchLock {
                val current = webAppPatch.readText()
                if (current.contains(BRIDGE_BUNDLE_ID)) return@withPatchLock
                WebAppPatchStore.upsertBlock(webAppPatch, WebAppPatchStore.KIND_BRIDGE, BridgePluginManifest.DEFAULT_PACKAGE, row)
            }
        }
    }

    /** Подключён ли пакет в патче: точное совпадение значения после `name:` (без ложных префиксов). */
    fun rowMounted(patchText: String, packageName: String): Boolean {
        val wanted = packageName.trim()
        if (wanted.isEmpty()) return false
        for (rawLine in patchText.lineSequence()) {
            val trimmed = rawLine.trim().removePrefix("-").trim()
            if (!trimmed.startsWith("name:")) continue
            val valuePart = trimmed.substringAfter("name:").trim()
            val candidate = when {
                valuePart.startsWith("\"") -> valuePart.substring(1).substringBefore("\"")
                valuePart.startsWith("'") -> valuePart.substring(1).substringBefore("'")
                else -> valuePart.substringBefore('#').trim()
            }
            if (candidate == wanted) return true
        }
        return false
    }

    internal fun readInstalledBundlePatches(
        profileModules: File = File(layout.rootfsDir, "root/.dsh/profiles/web/node_modules"),
    ): List<String> {
        val texts = mutableListOf<String>()
        fun readPackage(dir: File) {
            val manifest = File(dir, "package.json")
            val text = runCatching { manifest.readText() }.getOrNull() ?: return
            if (com.dsh.core.model.jsonTooDeep(text)) return
            val patchPath = runCatching {
                org.json.JSONObject(text)
                    .optJSONObject("dsh")
                    ?.optJSONObject("bundle")
                    ?.optString("patch")
                    ?.takeIf { it.isNotBlank() }
            }.getOrNull() ?: return
            val file = com.dsh.core.model.WorkspacePathGuard.resolveInside(dir, patchPath) ?: return
            runCatching { file.readText() }.getOrNull()?.let { texts += it }
        }
        for (dir in profileModules.listFiles() ?: emptyArray()) {
            if (!dir.isDirectory) continue
            if (dir.name.startsWith("@")) {
                dir.listFiles()?.filter { it.isDirectory }?.forEach(::readPackage)
            } else {
                readPackage(dir)
            }
        }
        return texts
    }

    private fun declaresClientHalf(dir: File): Boolean {
        val manifest = File(dir, "package.json")
        val text = runCatching { manifest.readText() }.getOrNull() ?: return false
        if (com.dsh.core.model.jsonTooDeep(text)) return false
        return runCatching {
            val root = org.json.JSONObject(text)
            val dsh = root.optJSONObject("dsh") ?: return@runCatching false
            dsh.has("client")
        }.getOrDefault(false)
    }

    private fun prunePluginRows(
        text: String,
        protectedPatches: List<String>,
    ): Pair<String, List<String>> = pruneUnmanagedPluginRows(text, protectedPatches)

    private fun webAppPatchFile(): File = File(
        layout.rootfsDir,
        "usr/local/lib/node_modules/@deepseek-ai/dsh/node_modules/" +
            "@deepseek-ai/dsh-web-app/cordis.patch.yml",
    )

    private fun rootfsGlobalModulesDir(): File =
        File(layout.rootfsDir, "usr/local/lib/node_modules/@deepseek-ai/dsh/node_modules")

    internal fun pluginPackageInstalled(packageName: String): Boolean {
        val rootName = packageRootName(packageName)
        if (rootName.isBlank()) return false
        val profileModules = File(layout.rootfsDir, "root/.dsh/profiles/web/node_modules")
        if (File(profileModules, "$rootName/package.json").isFile) return true
        val mayLiveInRootfs = rootName.startsWith("@deepseek-ai/") ||
            rootName == BridgePluginManifest.DEFAULT_PACKAGE
        if (!mayLiveInRootfs) return false
        return File(rootfsGlobalModulesDir(), "$rootName/package.json").isFile
    }

    private fun packageRootName(specifier: String): String {
        val name = specifier.trim().trim('"', '\'')
        if (name.isEmpty()) return ""
        val parts = name.split('/')
        return when {
            name.startsWith("@") -> parts.take(2).joinToString("/")
            parts[0].isNotEmpty() -> parts[0]
            else -> name
        }
    }

    private fun writeTextAtomically(file: File, text: String) {
        val temp = File(file.parentFile, "${file.name}.tmp-${System.nanoTime()}")
        try {
            temp.writeText(text)
            if (!temp.renameTo(file)) {
                file.writeText(text)
            }
        } finally {
            if (temp.exists()) temp.delete()
        }
    }

    private fun dropDanglingMountRows(
        text: String,
        protectedPatches: List<String> = emptyList(),
        dropBridgeRow: Boolean = false,
    ): Pair<String, List<String>> = dropUnmanagedDanglingRows(
        text = text,
        protectedPatches = protectedPatches,
        dropBridgeRow = dropBridgeRow,
        isInstalled = ::pluginPackageInstalled,
    )

    internal companion object {
        const val TAG = "DshHostRuntime"
        const val BRIDGE_BUNDLE_ID = "id: dsh-mobile-bridge-plugin"

        internal fun pruneUnmanagedPluginRows(
            text: String,
            protectedPatches: List<String>,
        ): Pair<String, List<String>> {
            val lines = text.lines().toMutableList()
            val removed = mutableListOf<String>()
            var insideManagedBlock = false
            var index = 0
            while (index < lines.size) {
                val trimmed = lines[index].trim()
                if (trimmed.startsWith("# begin-android-")) {
                    insideManagedBlock = true
                    index += 1
                    continue
                }
                if (trimmed.startsWith("# end-android-")) {
                    insideManagedBlock = false
                    index += 1
                    continue
                }
                if (insideManagedBlock || index + 2 >= lines.size) {
                    index += 1
                    continue
                }
                if (lines[index] != "- insert:") {
                    index += 1
                    continue
                }
                val idLine = lines[index + 1]
                val nameLine = lines[index + 2]
                if (!idLine.startsWith("    - id: ") || !nameLine.startsWith("      name: ")) {
                    index += 1
                    continue
                }
                val following = lines.getOrNull(index + 3)
                val standalone = following == null || following.isBlank() ||
                    following.startsWith("- ") || following.startsWith("#")
                if (!standalone) {
                    index += 1
                    continue
                }
                val blockText = "${lines[index]}\n${lines[index + 1]}\n${lines[index + 2]}"
                if (protectedPatches.any { it.contains(blockText) }) {
                    index += 3
                    continue
                }
                val packageName = nameLine.removePrefix("      name: ").trim().trim('"', '\'')
                if (packageName.isEmpty() || packageName.startsWith("@deepseek-ai/") || packageName.startsWith("/root/.dsh/")) {
                    index += 3
                    continue
                }
                removed += packageName
                repeat(3) { if (index < lines.size) lines.removeAt(index) }
                if (index < lines.size && lines[index].isBlank()) lines.removeAt(index)
            }
            return lines.joinToString("\n") to removed
        }

        internal fun dropUnmanagedDanglingRows(
            text: String,
            protectedPatches: List<String> = emptyList(),
            dropBridgeRow: Boolean = false,
            isInstalled: (String) -> Boolean,
        ): Pair<String, List<String>> {
            val bridgeStripped = if (dropBridgeRow) {
                WebAppPatchStore.removeAllOfKindFromText(text, WebAppPatchStore.KIND_BRIDGE)
            } else {
                text
            }
            val bridgeResult = if (dropBridgeRow) {
                dropBridgeMountBlock(bridgeStripped.lines().toMutableList())
            } else {
                bridgeStripped.lines().toMutableList() to mutableListOf<String>()
            }
            val lines = bridgeResult.first
            val dropped = bridgeResult.second
            if (dropBridgeRow && bridgeStripped != text && BridgePluginManifest.DEFAULT_PACKAGE !in dropped) {
                dropped += BridgePluginManifest.DEFAULT_PACKAGE
            }
            val keptNames = mutableSetOf<String>()
            var insideManagedBlock = false
            var index = 0
            while (index < lines.size) {
                val trimmed = lines[index].trim()
                if (trimmed.startsWith("# begin-android-")) {
                    insideManagedBlock = true
                    index += 1
                    continue
                }
                if (trimmed.startsWith("# end-android-")) {
                    insideManagedBlock = false
                    index += 1
                    continue
                }
                if (insideManagedBlock || index + 2 >= lines.size) {
                    index += 1
                    continue
                }
                if (lines[index] != "- insert:") {
                    index += 1
                    continue
                }
                val idLine = lines[index + 1]
                val nameLine = lines[index + 2]
                if (!idLine.startsWith("    - id: ") || !nameLine.startsWith("      name: ")) {
                    index += 1
                    continue
                }
                val following = lines.getOrNull(index + 3)
                val standalone = following == null || following.isBlank() ||
                    following.startsWith("- ") || following.startsWith("#")
                if (!standalone) {
                    index += 1
                    continue
                }
                val blockText = "${lines[index]}\n${lines[index + 1]}\n${lines[index + 2]}"
                if (protectedPatches.any { it.contains(blockText) }) {
                    index += 3
                    continue
                }
                val name = nameLine.removePrefix("      name: ").trim().trim('"', '\'')
                val duplicated = name.isNotEmpty() && name in keptNames
                if (name.startsWith("/root/.dsh/") || (name.isNotEmpty() && !duplicated && isInstalled(name))) {
                    keptNames += name
                    index += 3
                    continue
                }
                dropped += name.ifEmpty { idLine.removePrefix("    - id: ").trim().trim('"', '\'') }
                repeat(3) { if (index < lines.size) lines.removeAt(index) }
                if (index < lines.size && lines[index].isBlank()) lines.removeAt(index)
            }
            return lines.joinToString("\n") to dropped
        }

        private fun dropBridgeMountBlock(
            lines: MutableList<String>,
        ): Pair<MutableList<String>, MutableList<String>> {
            val dropped = mutableListOf<String>()
            var index = 0
            while (index < lines.size) {
                if (lines[index] != "- insert:") {
                    index += 1
                    continue
                }
                var end = index + 1
                while (end < lines.size &&
                    !lines[end].startsWith("- ") && !lines[end].startsWith("#")
                ) {
                    end += 1
                }
                val block = lines.subList(index, end)
                if (block.any { it.contains(BRIDGE_BUNDLE_ID) }) {
                    dropped += BridgePluginManifest.DEFAULT_PACKAGE
                    repeat(end - index) { lines.removeAt(index) }
                    if (index < lines.size && lines[index].isBlank()) lines.removeAt(index)
                    continue
                }
                index = end
            }
            return lines to dropped
        }
    }
}
