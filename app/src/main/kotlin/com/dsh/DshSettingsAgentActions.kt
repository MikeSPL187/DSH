package com.dsh

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.dsh.core.data.AgentLimitValue
import com.dsh.core.data.AgentMemory
import com.dsh.core.data.MemoryState
import com.dsh.core.data.WebSearchState
import com.dsh.core.designsystem.kit.ToastState
import com.dsh.core.model.runSuspendCatching
import com.dsh.feature.runtime.KeyCheck
import com.dsh.feature.runtime.OnboardingProvider
import com.dsh.feature.settings.HostPermissionPreset
import com.dsh.feature.settings.ModelProviderUi
import com.dsh.feature.settings.logic.AgentInstructions
import com.dsh.feature.settings.logic.ConfigScope
import com.dsh.feature.settings.logic.HookRule
import com.dsh.feature.settings.logic.HooksStore
import com.dsh.feature.settings.logic.InstructionFile
import com.dsh.feature.settings.logic.InstructionScope
import com.dsh.feature.settings.logic.ProviderCatalog
import com.dsh.feature.settings.logic.SkillSpec
import com.dsh.feature.settings.logic.SkillsStore
import com.dsh.feature.settings.logic.SubagentSpec
import com.dsh.feature.settings.logic.SubagentsStore
import com.dsh.feature.settings.ui.KeyState
import com.dsh.feature.settings.ui.MemoryTarget
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale

/**
 * Операции настройки провайдеров/ключей, памяти, инструкций, пределов агента, субагентов,
 * хуков и навыков, вынесенные из [DshSettingsRoute].
 */
internal class SettingsAgentActions(
    private val context: Context,
    private val d: SettingsDeps,
    private val hostId: String,
    private val toast: ToastState,
    private val providers: () -> List<ModelProviderUi>,
    private val currentMemory: () -> MemoryState,
    private val currentMemProject: () -> String?,
    private val currentWebSearch: () -> WebSearchState?,
    private val currentInstFiles: () -> List<InstructionFile>,
    private val onKeyTick: () -> Unit,
    private val onKeyDeleted: () -> Unit,
    private val onLimitsTick: () -> Unit,
    private val onGhTick: () -> Unit,
    private val onInstTick: () -> Unit,
    private val onSubagentsTick: () -> Unit,
    private val onHooksTick: () -> Unit,
    private val onSkillsTick: () -> Unit,
) {
    private val hooksProjectTrust = com.dsh.runtime.host.HooksProjectTrust(d.layout)
    private val hooksRuntime = com.dsh.runtime.host.HooksRuntime(d.layout, hooksProjectTrust)
    suspend fun checkKey(baseUrl: String?, key: String): KeyState = when (
        checkApiKey(if (baseUrl == null) OnboardingProvider.DEEPSEEK else OnboardingProvider.CUSTOM, baseUrl.orEmpty(), key)
    ) {
        is KeyCheck.Ok -> KeyState.Ok
        KeyCheck.Bad, KeyCheck.Subscription -> KeyState.Bad
        KeyCheck.Offline -> KeyState.Offline
    }

    suspend fun saveKey(key: String): Boolean {
        if (ProviderCatalog.isSubscriptionToken(key)) return false
        val hostReady = d.runtimeUi.localHostBound || hostId != com.dsh.core.model.HostDescriptor.Local().id
        val provider = if (hostReady) {
            if (!d.modelProviders.hasRefreshed) {
                d.modelProviders.refresh(hostId)
            }
            d.modelProviders.deepSeek(d.officialNamespaces)
        } else null
        if (provider != null && d.modelProviders.save(hostId, provider, key)) {
            d.oauthManager.signInWithApiKey(key)
            onKeyTick()
            return true
        }
        if (hostReady && provider != null) return false
        val saved = withContext(Dispatchers.IO) {
            com.dsh.feature.settings.logic.ApiKeyVault.save(DEEPSEEK_VAULT_REF, key.trim())
        }
        if (saved) {
            d.oauthManager.signInWithApiKey(key.trim())
            onKeyTick()
        }
        return saved
    }

    suspend fun addProvider(name: String, baseUrl: String, key: String): Boolean {
        val cleanUrl = baseUrl.trim().trimEnd('/')
        val cleanKey = key.trim()
        if (cleanKey.isNotEmpty() && ProviderCatalog.isSubscriptionToken(cleanKey)) return false
        val allowLan = com.dsh.feature.settings.logic.DshUserPrefs.allowLanLocalModels
        val isLocalOrLan = com.dsh.core.model.PublicNetGuard.validateLanOrRemoteHttpUrl(
            url = cleanUrl,
            allowLoopback = true,
            allowLan = allowLan,
        )?.let { com.dsh.feature.runtime.isLocalOrLanModelBaseUrl(it, allowLan = allowLan) } == true
        val localHostId = com.dsh.core.model.HostDescriptor.Local().id
        val hostReady = d.runtimeUi.localHostBound || hostId != localHostId
        if (isLocalOrLan) {
            val normalizedUrl = if (cleanUrl.endsWith("/v1")) cleanUrl else "$cleanUrl/v1"
            val discoveredModels = (checkApiKey(OnboardingProvider.CUSTOM, normalizedUrl, cleanKey) as? KeyCheck.Ok)
                ?.models.orEmpty()
            val parsedUri = runCatching { java.net.URI(normalizedUrl) }.getOrNull()
            val parsedHost = parsedUri?.host?.takeIf { it.isNotBlank() } ?: "127.0.0.1"
            val parsedPort = parsedUri?.port ?: -1
            val isLmStudio = name.contains("lm studio", ignoreCase = true) ||
                name.contains("lmstudio", ignoreCase = true) ||
                (parsedPort == 1234 && !name.contains("ollama", ignoreCase = true))
            val isOllama = !isLmStudio && (name.contains("ollama", ignoreCase = true) || parsedPort == 11434)
            if (isLmStudio || isOllama) {
                val presetId = if (isLmStudio) "lmstudio-local" else "ollama-local"
                val presetName = if (isLmStudio) "LM Studio" else "Ollama"
                val vaultRef = if (isLmStudio) "LMSTUDIO_API_KEY" else "OLLAMA_API_KEY"
                val effectiveKey = cleanKey.ifBlank { if (isLmStudio) "lm-studio" else "ollama" }
                val vaultSaved = withContext(Dispatchers.IO) {
                    com.dsh.feature.settings.logic.ApiKeyVault.save(vaultRef, effectiveKey)
                }
                if (cleanKey.isNotBlank() && !vaultSaved) return false
                if (isLmStudio) {
                    com.dsh.feature.settings.logic.DshUserPrefs.lmStudioBaseUrl = normalizedUrl
                    com.dsh.feature.settings.logic.DshUserPrefs.lmStudioEnabled = true
                    if (discoveredModels.isNotEmpty()) {
                        com.dsh.feature.settings.logic.DshUserPrefs.lmStudioModels = discoveredModels.joinToString(",")
                    }
                } else {
                    com.dsh.feature.settings.logic.DshUserPrefs.ollamaBaseUrl = normalizedUrl
                    com.dsh.feature.settings.logic.DshUserPrefs.ollamaEnabled = true
                    if (discoveredModels.isNotEmpty()) {
                        com.dsh.feature.settings.logic.DshUserPrefs.ollamaModels = discoveredModels.joinToString(",")
                    }
                }
                com.dsh.runtime.host.AgentNetworkPolicy.allowHost(parsedHost)
                // Синхронизируем локальный/LAN провайдер с локальным Host для режима Агента (никогда не шлём на удалённый хост).
                if (hostId == localHostId && d.runtimeUi.localHostBound) {
                    val existing = providers().firstOrNull { it.id == presetId }
                    val localProvider = ModelProviderUi(
                        id = presetId,
                        name = presetName,
                        models = discoveredModels,
                        keyRef = vaultRef,
                        keyConfigured = existing?.keyConfigured == true,
                        settingsNs = "llm-pi-ai",
                        settingsPath = listOf("providers", presetId),
                        baseUrl = normalizedUrl,
                        declared = false,
                        configured = existing?.configured == true,
                    )
                    runSuspendCatching {
                        d.modelProviders.save(hostId, localProvider, effectiveKey, normalizedUrl, discoveredModels)
                    }
                }
                onKeyTick()
                return true
            }
            // Произвольный локальный/LAN OpenAI-совместимый сервер (например vLLM / llama.cpp) — под своим ID, не затирая Ollama.
            val effectiveKey = cleanKey.ifBlank { "local" }
            com.dsh.runtime.host.AgentNetworkPolicy.allowHost(parsedHost)
            if (hostId == localHostId && d.runtimeUi.localHostBound) {
                val id = customProviderId(name, providers().map { it.id }.toSet())
                val provider = ModelProviderUi(
                    id = id,
                    name = name,
                    models = discoveredModels,
                    keyRef = id.uppercase(Locale.ROOT).replace('-', '_') + "_API_KEY",
                    keyConfigured = false,
                    settingsNs = "llm-pi-ai",
                    settingsPath = listOf("providers", id),
                    baseUrl = normalizedUrl,
                    declared = false,
                    configured = false,
                )
                if (d.modelProviders.save(hostId, provider, effectiveKey, normalizedUrl, discoveredModels)) {
                    if (com.dsh.feature.settings.logic.DshUserPrefs.customDirectBaseUrl.isBlank()) {
                        val mirrored = withContext(Dispatchers.IO) {
                            com.dsh.feature.settings.logic.ApiKeyVault.save("CUSTOM_API_API_KEY", effectiveKey)
                        }
                        if (mirrored) {
                            com.dsh.feature.settings.logic.DshUserPrefs.customDirectBaseUrl = normalizedUrl
                            com.dsh.feature.settings.logic.DshUserPrefs.customDirectModels = discoveredModels.joinToString(",")
                        }
                    }
                    onKeyTick()
                    return true
                }
                return false
            }
            val ok = withContext(Dispatchers.IO) {
                com.dsh.feature.settings.logic.ApiKeyVault.save("CUSTOM_API_API_KEY", effectiveKey)
            }
            if (ok) {
                com.dsh.feature.settings.logic.DshUserPrefs.customDirectBaseUrl = normalizedUrl
                com.dsh.feature.settings.logic.DshUserPrefs.customDirectModels = discoveredModels.joinToString(",")
                onKeyTick()
            }
            return ok
        }
        val safeRemoteUrl = com.dsh.core.model.PublicNetGuard.validateRemoteHttpUrl(cleanUrl, allowLoopback = false)
            ?: return false
        val models = (checkApiKey(OnboardingProvider.CUSTOM, safeRemoteUrl, cleanKey) as? KeyCheck.Ok)?.models.orEmpty()
        if (hostReady) {
            val id = customProviderId(name, providers().map { it.id }.toSet())
            val provider = ModelProviderUi(
                id = id,
                name = name,
                models = models,
                keyRef = id.uppercase(Locale.ROOT).replace('-', '_') + "_API_KEY",
                keyConfigured = false,
                settingsNs = "llm-pi-ai",
                settingsPath = listOf("providers", id),
                baseUrl = safeRemoteUrl,
                declared = false,
                configured = false,
            )
            if (d.modelProviders.save(hostId, provider, cleanKey, safeRemoteUrl, models)) {
                // Зеркалим в Direct-профиль, чтобы провайдер работал и в 0ms Direct Chat.
                if (com.dsh.feature.settings.logic.DshUserPrefs.customDirectBaseUrl.isBlank()) {
                    val mirrored = withContext(Dispatchers.IO) {
                        com.dsh.feature.settings.logic.ApiKeyVault.save("CUSTOM_API_API_KEY", cleanKey)
                    }
                    if (mirrored) {
                        com.dsh.feature.settings.logic.DshUserPrefs.customDirectBaseUrl = safeRemoteUrl
                        com.dsh.feature.settings.logic.DshUserPrefs.customDirectModels = models.joinToString(",")
                    }
                }
                onKeyTick()
                return true
            }
            return false
        }
        val ok = withContext(Dispatchers.IO) {
            com.dsh.feature.settings.logic.ApiKeyVault.save("CUSTOM_API_API_KEY", cleanKey)
        }
        if (ok) {
            com.dsh.feature.settings.logic.DshUserPrefs.customDirectBaseUrl = safeRemoteUrl
            com.dsh.feature.settings.logic.DshUserPrefs.customDirectModels = models.joinToString(",")
            onKeyTick()
        }
        return ok
    }

    suspend fun checkProviderKey(id: String, key: String): Pair<KeyState, Int?> {
        if (ProviderCatalog.issue(id, key) != null) return KeyState.Bad to null
        return when (val r = checkCatalogKey(id, key)) {
            is KeyCheck.Ok -> KeyState.Ok to r.models.size.takeIf { it > 0 }
            KeyCheck.Bad, KeyCheck.Subscription -> KeyState.Bad to null
            KeyCheck.Offline -> KeyState.Offline to null
        }
    }

    suspend fun addCatalogProvider(id: String, key: String): Boolean {
        if (ProviderCatalog.blocked(id) || ProviderCatalog.spec(id) == null || ProviderCatalog.issue(id, key) != null) return false
        val hostReady = d.runtimeUi.localHostBound || hostId != com.dsh.core.model.HostDescriptor.Local().id
        val provider = if (hostReady) {
            fun find() = d.modelProviders.list(d.officialNamespaces).firstOrNull { it.id == id }
            find() ?: run { d.modelProviders.refresh(hostId); find() }
        } else null
        if (provider != null) {
            if (d.modelProviders.save(hostId, provider, key.trim())) {
                withContext(Dispatchers.IO) {
                    com.dsh.feature.settings.logic.ApiKeyVault.save(catalogVaultRefFor(id), key.trim())
                }
                onKeyTick()
                return true
            }
            return false
        }
        if (hostReady || hostId != com.dsh.core.model.HostDescriptor.Local().id) return false
        val saved = withContext(Dispatchers.IO) {
            com.dsh.feature.settings.logic.ApiKeyVault.save(catalogVaultRefFor(id), key.trim())
        }
        if (saved) onKeyTick()
        return saved
    }

    suspend fun removeProvider(id: String): Boolean {
        val hostReady = d.runtimeUi.localHostBound || hostId != com.dsh.core.model.HostDescriptor.Local().id
        if (id == "ollama-local") {
            if (hostReady) {
                d.modelProviders.list(d.officialNamespaces).firstOrNull { it.id == id }?.let { hostProv ->
                    if (!d.modelProviders.remove(hostId, hostProv)) return false
                }
            }
            com.dsh.feature.settings.logic.DshUserPrefs.ollamaEnabled = false
            com.dsh.feature.settings.logic.DshUserPrefs.ollamaModels = ""
            withContext(Dispatchers.IO) { com.dsh.feature.settings.logic.ApiKeyVault.delete("OLLAMA_API_KEY") }
            onKeyTick()
            return true
        }
        if (id == "lmstudio-local") {
            if (hostReady) {
                d.modelProviders.list(d.officialNamespaces).firstOrNull { it.id == id }?.let { hostProv ->
                    if (!d.modelProviders.remove(hostId, hostProv)) return false
                }
            }
            com.dsh.feature.settings.logic.DshUserPrefs.lmStudioEnabled = false
            com.dsh.feature.settings.logic.DshUserPrefs.lmStudioModels = ""
            withContext(Dispatchers.IO) { com.dsh.feature.settings.logic.ApiKeyVault.delete("LMSTUDIO_API_KEY") }
            onKeyTick()
            return true
        }
        val provider = if (hostReady) d.modelProviders.list(d.officialNamespaces).firstOrNull { it.id == id } else null
        if (provider != null) {
            val ok = d.modelProviders.remove(hostId, provider)
            if (ok) {
                if (ProviderCatalog.spec(id) != null) {
                    withContext(Dispatchers.IO) { com.dsh.feature.settings.logic.ApiKeyVault.delete(catalogVaultRefFor(id)) }
                }
                val directUrl = com.dsh.feature.settings.logic.DshUserPrefs.customDirectBaseUrl
                val matchesMirroredDirect = directUrl.isNotBlank() &&
                    normalizedProviderBaseUrl(provider.baseUrl) == normalizedProviderBaseUrl(directUrl)
                if (id == "custom-api" || matchesMirroredDirect) {
                    com.dsh.feature.settings.logic.DshUserPrefs.customDirectBaseUrl = ""
                    com.dsh.feature.settings.logic.DshUserPrefs.customDirectModels = ""
                    withContext(Dispatchers.IO) { com.dsh.feature.settings.logic.ApiKeyVault.delete("CUSTOM_API_API_KEY") }
                }
                onKeyTick()
            }
            return ok
        }
        if (id == "custom-api") {
            com.dsh.feature.settings.logic.DshUserPrefs.customDirectBaseUrl = ""
            com.dsh.feature.settings.logic.DshUserPrefs.customDirectModels = ""
            withContext(Dispatchers.IO) { com.dsh.feature.settings.logic.ApiKeyVault.delete("CUSTOM_API_API_KEY") }
            onKeyTick()
            return true
        }
        if (ProviderCatalog.spec(id) != null) {
            withContext(Dispatchers.IO) { com.dsh.feature.settings.logic.ApiKeyVault.delete(catalogVaultRefFor(id)) }
            onKeyTick()
            return true
        }
        return false
    }

    suspend fun deleteKey(): Boolean {
        val hostReady = d.runtimeUi.localHostBound || hostId != com.dsh.core.model.HostDescriptor.Local().id
        if (hostReady && !d.modelProviders.deleteKey(hostId, providers().firstOrNull(::isDeepSeek))) {
            toast.show(context.getString(R.string.st_key_delete_failed))
            return false
        }
        if (!hostReady) {
            withContext(Dispatchers.IO) { com.dsh.feature.settings.logic.ApiKeyVault.delete(DEEPSEEK_VAULT_REF) }
        }
        d.oauthManager.signInWithApiKey("")
        onKeyDeleted()
        return true
    }

    suspend fun setMemoryOn(on: Boolean): Boolean = withContext(Dispatchers.IO) { AgentMemory.setOn(on) }
    suspend fun setMemoryAuto(on: Boolean): Boolean = withContext(Dispatchers.IO) { AgentMemory.setAuto(on) }

    suspend fun saveMemory(id: Long?, text: String, target: MemoryTarget): Boolean = withContext(Dispatchers.IO) {
        val project = when (target) {
            MemoryTarget.ALL -> null
            MemoryTarget.HERE -> currentMemProject()
            MemoryTarget.KEEP -> currentMemory().facts.firstOrNull { it.id == id }?.project
        }
        (if (id == null) AgentMemory.add(text, fromChat = false, project = project) else AgentMemory.edit(id, text, project)) == null
    }

    suspend fun removeMemory(id: Long): Boolean = withContext(Dispatchers.IO) { AgentMemory.remove(id) }
    suspend fun clearMemory(): Boolean = withContext(Dispatchers.IO) { AgentMemory.clear() }

    fun setAutoApprove(auto: Boolean) {
        val options = HostPermissionPreset.options.map { it.value }
        val pick = PendingAutoApprove.pickPreset(options, auto)
        if (pick != null) {
            PendingAutoApprove.pending = null
            HostPermissionPreset.set(pick)
        } else {
            PendingAutoApprove.pending = hostId to auto
        }
    }

    suspend fun setAgentLimit(current: AgentLimitValue, value: Long?): Boolean {
        val ok = runSuspendCatching { d.repository.hostSettings.setAgentLimit(hostId, current, value) }.getOrDefault(false)
        onLimitsTick()
        return ok
    }

    suspend fun gitHubBegin() = GitHubAccount.begin()
    suspend fun gitHubAwait() = GitHubAccount.await(context).also { onGhTick() }
    fun gitHubErrorOf(t: Throwable) = GitHubAccount.errorOf(t)
    fun gitHubSignOut() { GitHubAccount.signOut(context); onGhTick() }

    private fun instRoot(scope: InstructionScope): File =
        if (scope == InstructionScope.GLOBAL) d.layout.dshHomeDir else d.activeProjectDir

    private fun instFile(scope: InstructionScope): File? =
        currentInstFiles().firstOrNull { it.scope == scope }?.file

    suspend fun readInstruction(scope: InstructionScope): Result<String?> {
        val file = instFile(scope) ?: return Result.success(null)
        return withContext(Dispatchers.IO) { AgentInstructions.read(file, instRoot(scope)) }
    }

    suspend fun saveInstruction(scope: InstructionScope, text: String): Boolean {
        val file = instFile(scope) ?: return false
        val ok = withContext(Dispatchers.IO) { AgentInstructions.write(file, text, instRoot(scope)) }
        onInstTick()
        return ok
    }

    suspend fun deleteInstruction(scope: InstructionScope): Boolean {
        val file = instFile(scope) ?: return false
        val ok = withContext(Dispatchers.IO) { AgentInstructions.delete(file, instRoot(scope)) }
        onInstTick()
        return ok
    }

    suspend fun setWebSearchApi(on: Boolean): Boolean {
        val state = currentWebSearch() ?: return false
        val ok = runSuspendCatching { d.repository.hostSettings.setWebSearchApi(hostId, state, on) }.getOrDefault(false)
        onLimitsTick()
        return ok
    }

    suspend fun setWebSendQuestion(on: Boolean): Boolean {
        val state = currentWebSearch() ?: return false
        val ok = runSuspendCatching { d.repository.hostSettings.setWebSendQuestion(hostId, state, on) }.getOrDefault(false)
        onLimitsTick()
        return ok
    }

    suspend fun saveSubagent(spec: SubagentSpec): Boolean {
        val ok = withContext(Dispatchers.IO) {
            SubagentsStore.save(d.layout.dshHomeDir, d.activeProjectDir, spec)
        }
        if (ok) {
            runSuspendCatching {
                d.repository.plugins.syncAgentPresets(hostId, "/workspace/${d.activeProjectDir.name}")
            }
        }
        onSubagentsTick()
        return ok
    }

    suspend fun deleteSubagent(id: String, scope: ConfigScope, fileName: String? = null): Boolean {
        val ok = withContext(Dispatchers.IO) {
            SubagentsStore.delete(d.layout.dshHomeDir, d.activeProjectDir, id, scope, fileName)
        }
        if (ok) {
            runSuspendCatching {
                d.repository.plugins.syncAgentPresets(hostId, "/workspace/${d.activeProjectDir.name}")
            }
        }
        onSubagentsTick()
        return ok
    }

    private fun resolveHookIndex(
        existing: List<HookRule>,
        fallbackIndex: Int?,
        expectedFingerprint: String?,
        expectedOccurrence: Int,
    ): Int? {
        if (expectedFingerprint.isNullOrBlank()) {
            return fallbackIndex?.takeIf { it in existing.indices }
        }
        var seen = 0
        for (i in existing.indices) {
            if (HooksStore.ruleFingerprint(existing[i]) == expectedFingerprint) {
                if (seen == expectedOccurrence) return i
                seen++
            }
        }
        return null
    }

    suspend fun saveHook(
        editIndex: Int?,
        rule: HookRule,
        expectedFingerprint: String? = null,
        expectedOccurrence: Int = 0,
        expectedRevision: String? = null,
    ): Boolean {
        val ok = withContext(Dispatchers.IO) {
            val priorTrust = if (rule.scope == ConfigScope.PROJECT) hooksProjectTrust.inspectProject(d.activeProjectDir) else null
            val wasCleanOrTrusted = priorTrust == null || priorTrust.trusted
            val snapshot = HooksStore.readScopeSnapshot(d.layout.dshHomeDir, d.activeProjectDir, rule.scope)
            if (!expectedRevision.isNullOrBlank() && snapshot.revision != expectedRevision) {
                return@withContext false
            }
            val existing = snapshot.rules.toMutableList()
            if (editIndex != null || !expectedFingerprint.isNullOrBlank()) {
                val targetIdx = resolveHookIndex(existing, editIndex, expectedFingerprint, expectedOccurrence)
                    ?: return@withContext false
                existing[targetIdx] = rule
            } else {
                existing += rule
            }
            val saved = HooksStore.saveScope(d.layout.dshHomeDir, d.activeProjectDir, rule.scope, existing)
            if (saved) {
                if (rule.scope == ConfigScope.PROJECT && wasCleanOrTrusted) {
                    hooksProjectTrust.inspectProject(d.activeProjectDir)?.let { info ->
                        runCatching { hooksProjectTrust.trustProject(d.activeProjectDir, info.sha256) }
                    }
                }
                runCatching { hooksRuntime.applyOrClear(d.activeProjectDir) }
            }
            saved
        }
        onHooksTick()
        return ok
    }

    suspend fun deleteHook(
        index: Int,
        scope: ConfigScope,
        expectedFingerprint: String? = null,
        expectedOccurrence: Int = 0,
        expectedRevision: String? = null,
    ): Boolean {
        val ok = withContext(Dispatchers.IO) {
            val priorTrust = if (scope == ConfigScope.PROJECT) hooksProjectTrust.inspectProject(d.activeProjectDir) else null
            val wasCleanOrTrusted = priorTrust == null || priorTrust.trusted
            val snapshot = HooksStore.readScopeSnapshot(d.layout.dshHomeDir, d.activeProjectDir, scope)
            if (!expectedRevision.isNullOrBlank() && snapshot.revision != expectedRevision) {
                return@withContext false
            }
            val existing = snapshot.rules.toMutableList()
            val targetIdx = resolveHookIndex(existing, index, expectedFingerprint, expectedOccurrence)
                ?: return@withContext false
            existing.removeAt(targetIdx)
            val saved = HooksStore.saveScope(d.layout.dshHomeDir, d.activeProjectDir, scope, existing)
            if (saved) {
                if (scope == ConfigScope.PROJECT && wasCleanOrTrusted) {
                    val after = hooksProjectTrust.inspectProject(d.activeProjectDir)
                    if (after != null && after.commandCount > 0) {
                        runCatching { hooksProjectTrust.trustProject(d.activeProjectDir, after.sha256) }
                    } else {
                        runCatching { hooksProjectTrust.revokeProject(d.activeProjectDir) }
                    }
                }
                runCatching { hooksRuntime.applyOrClear(d.activeProjectDir) }
            }
            saved
        }
        onHooksTick()
        return ok
    }

    suspend fun hooksTrustProject(sha256: String): Boolean {
        val ok = withContext(Dispatchers.IO) {
            val saved = runCatching { hooksProjectTrust.trustProject(d.activeProjectDir, sha256) }.isSuccess
            if (saved) runCatching { hooksRuntime.applyOrClear(d.activeProjectDir) }
            saved
        }
        onHooksTick()
        return ok
    }

    suspend fun hooksRevokeProject(): Boolean {
        val ok = withContext(Dispatchers.IO) {
            val revoked = runCatching { hooksProjectTrust.revokeProject(d.activeProjectDir) }.isSuccess
            if (revoked) runCatching { hooksRuntime.applyOrClear(d.activeProjectDir) }
            revoked
        }
        onHooksTick()
        return ok
    }

    suspend fun saveSkill(spec: SkillSpec): Boolean {
        val ok = withContext(Dispatchers.IO) {
            SkillsStore.save(d.layout.dshHomeDir, d.activeProjectDir, spec)
        }
        if (ok) {
            d.ui.selectedSessionId?.let { sid ->
                runSuspendCatching { d.repository.commands.refreshHostSkills(hostId, sid) }
            }
        }
        onSkillsTick()
        return ok
    }

    suspend fun deleteSkill(id: String, scope: ConfigScope, fileName: String? = null): Boolean {
        val ok = withContext(Dispatchers.IO) {
            SkillsStore.delete(d.layout.dshHomeDir, d.activeProjectDir, id, scope, fileName)
        }
        if (ok) {
            d.ui.selectedSessionId?.let { sid ->
                runSuspendCatching { d.repository.commands.refreshHostSkills(hostId, sid) }
            }
        }
        onSkillsTick()
        return ok
    }
}

/** Отложенный выбор режима одобрения правок до ответа Host с каталогом пресетов. */
internal object PendingAutoApprove {
    var pending by mutableStateOf<Pair<String, Boolean>?>(null)

    fun pickPreset(options: List<String>, auto: Boolean): String? =
        if (auto) options.firstOrNull { "workspace" in it || ("write" in it && "danger" !in it) }
        else options.firstOrNull { "read" in it || "ask" in it || "default" in it || "untrusted" in it }

    fun applyIfReady(hostId: String) {
        val entry = pending ?: return
        if (entry.first != hostId) return
        val options = HostPermissionPreset.options.map { it.value }
        if (options.isEmpty()) return
        val pick = pickPreset(options, entry.second)
        pending = null
        if (pick != null) HostPermissionPreset.set(pick)
    }
}

/** Сопоставление ID провайдера из каталога с ключом в [com.dsh.feature.settings.logic.ApiKeyVault]. */
internal fun catalogVaultRefFor(id: String): String = when (id.lowercase(java.util.Locale.ROOT)) {
    "anthropic" -> "ANTHROPIC_API_KEY"
    "openai" -> "OPENAI_API_KEY"
    "google" -> "GOOGLE_API_KEY"
    "openrouter" -> "OPENROUTER_API_KEY"
    "deepseek" -> DEEPSEEK_VAULT_REF
    else -> id.uppercase(java.util.Locale.ROOT).replace('-', '_') + "_API_KEY"
}
