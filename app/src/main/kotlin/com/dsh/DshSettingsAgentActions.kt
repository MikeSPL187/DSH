package com.dsh

import android.content.Context
import com.dsh.core.data.AgentLimitValue
import com.dsh.core.data.AgentMemory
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
    private val currentMemory: () -> AgentMemory.State,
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
    suspend fun checkKey(baseUrl: String?, key: String): KeyState = when (
        checkApiKey(if (baseUrl == null) OnboardingProvider.DEEPSEEK else OnboardingProvider.CUSTOM, baseUrl.orEmpty(), key)
    ) {
        is KeyCheck.Ok -> KeyState.Ok
        KeyCheck.Bad, KeyCheck.Subscription -> KeyState.Bad
        KeyCheck.Offline -> KeyState.Offline
    }

    suspend fun saveKey(key: String): Boolean {
        val provider = d.modelProviders.deepSeek(d.officialNamespaces) ?: run {
            d.modelProviders.refresh(hostId)
            d.modelProviders.deepSeek(d.officialNamespaces)
        } ?: return false
        if (!d.modelProviders.save(hostId, provider, key)) return false
        d.oauthManager.signInWithApiKey(key)
        onKeyTick()
        return true
    }

    suspend fun addProvider(name: String, baseUrl: String, key: String): Boolean {
        val id = customProviderId(name, providers().map { it.id }.toSet())
        val models = (checkApiKey(OnboardingProvider.CUSTOM, baseUrl, key) as? KeyCheck.Ok)?.models.orEmpty()
        val provider = ModelProviderUi(
            id = id,
            name = name,
            models = models,
            keyRef = id.uppercase(Locale.ROOT).replace('-', '_') + "_API_KEY",
            keyConfigured = false,
            settingsNs = "llm-pi-ai",
            settingsPath = listOf("providers", id),
            baseUrl = baseUrl,
            declared = false,
            configured = false,
        )
        return d.modelProviders.save(hostId, provider, key, baseUrl, models)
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
        fun find() = d.modelProviders.list(d.officialNamespaces).firstOrNull { it.id == id }
        val provider = find() ?: run { d.modelProviders.refresh(hostId); find() } ?: return false
        if (!d.modelProviders.save(hostId, provider, key.trim())) return false
        onKeyTick()
        return true
    }

    suspend fun removeProvider(id: String): Boolean {
        val provider = d.modelProviders.list(d.officialNamespaces).firstOrNull { it.id == id } ?: return false
        val ok = d.modelProviders.remove(hostId, provider)
        if (ok) onKeyTick()
        return ok
    }

    suspend fun deleteKey(): Boolean {
        if (!d.modelProviders.deleteKey(hostId, providers().firstOrNull(::isDeepSeek))) {
            toast.show(context.getString(R.string.st_key_delete_failed))
            return false
        }
        d.oauthManager.signInWithApiKey("")
        onKeyDeleted()
        return true
    }

    fun setMemoryOn(on: Boolean) { AgentMemory.setOn(on) }
    fun setMemoryAuto(on: Boolean) { AgentMemory.setAuto(on) }

    fun saveMemory(id: Long?, text: String, target: MemoryTarget): Boolean {
        val project = when (target) {
            MemoryTarget.ALL -> null
            MemoryTarget.HERE -> currentMemProject()
            MemoryTarget.KEEP -> currentMemory().facts.firstOrNull { it.id == id }?.project
        }
        return (if (id == null) AgentMemory.add(text, fromChat = false, project = project) else AgentMemory.edit(id, text, project)) == null
    }

    fun removeMemory(id: Long) { AgentMemory.remove(id) }
    fun clearMemory() { AgentMemory.clear() }

    fun setAutoApprove(auto: Boolean) {
        val options = HostPermissionPreset.options.map { it.value }
        val pick = if (auto) options.firstOrNull { "workspace" in it || ("write" in it && "danger" !in it) }
        else options.firstOrNull { "read" in it || "ask" in it || "default" in it || "untrusted" in it }
        if (pick != null) HostPermissionPreset.set(pick)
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

    suspend fun deleteSubagent(id: String, scope: ConfigScope): Boolean {
        val ok = withContext(Dispatchers.IO) {
            SubagentsStore.delete(d.layout.dshHomeDir, d.activeProjectDir, id, scope)
        }
        if (ok) {
            runSuspendCatching {
                d.repository.plugins.syncAgentPresets(hostId, "/workspace/${d.activeProjectDir.name}")
            }
        }
        onSubagentsTick()
        return ok
    }

    suspend fun saveHook(editIndex: Int?, rule: HookRule): Boolean {
        val ok = withContext(Dispatchers.IO) {
            val existing = HooksStore.readScope(d.layout.dshHomeDir, d.activeProjectDir, rule.scope).toMutableList()
            if (editIndex != null && editIndex in existing.indices) {
                existing[editIndex] = rule
            } else {
                existing += rule
            }
            HooksStore.saveScope(d.layout.dshHomeDir, d.activeProjectDir, rule.scope, existing)
        }
        onHooksTick()
        return ok
    }

    suspend fun deleteHook(index: Int, scope: ConfigScope): Boolean {
        val ok = withContext(Dispatchers.IO) {
            val existing = HooksStore.readScope(d.layout.dshHomeDir, d.activeProjectDir, scope).toMutableList()
            if (index !in existing.indices) return@withContext false
            existing.removeAt(index)
            HooksStore.saveScope(d.layout.dshHomeDir, d.activeProjectDir, scope, existing)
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

    suspend fun deleteSkill(id: String, scope: ConfigScope): Boolean {
        val ok = withContext(Dispatchers.IO) {
            SkillsStore.delete(d.layout.dshHomeDir, d.activeProjectDir, id, scope)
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
