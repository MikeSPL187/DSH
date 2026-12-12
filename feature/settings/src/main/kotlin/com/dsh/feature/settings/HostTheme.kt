package com.dsh.feature.settings

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.dsh.core.data.DshRepository
import com.dsh.core.model.runSuspendCatching
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import java.util.concurrent.atomic.AtomicLong

/** Local theme is immediately usable offline; Host synchronization never rolls back a user choice. */
object HostTheme {
    private var selectedPreference by mutableStateOf("system")
    val preference: String get() = selectedPreference
    var fontSize by mutableStateOf<Int?>(null)
        private set
    val syncErrors = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    private var prefs: SharedPreferences? = null

    @Volatile
    private var pending = false
    private val mutex = Mutex()
    private val stateLock = Any()
    private val generation = AtomicLong(0L)

    @Volatile
    private var activeHostId: String? = null

    @Volatile
    private var synchronizer: (() -> Unit)? = null

    fun init(context: Context) {
        synchronized(stateLock) {
            prefs = context.getSharedPreferences("dsh_theme", Context.MODE_PRIVATE)
            selectedPreference = prefs?.getString("preference", "system")?.takeIf { it in VALUES } ?: "system"
            pending = prefs?.getBoolean("pending", false) == true
        }
    }

    fun wire(repository: DshRepository, hostId: String, scope: CoroutineScope) {
        val gen = synchronized(stateLock) {
            if (activeHostId != hostId) {
                activeHostId = hostId
                fontSize = null
                generation.incrementAndGet()
            } else {
                generation.get()
            }
        }
        synchronizer = {
            scope.launch {
                mutex.withLock {
                    if (!isCurrentHost(hostId, gen)) return@withLock
                    val doc = runSuspendCatching { repository.hostSettings.namespace(hostId, NS) }.getOrNull()
                    if (!isCurrentHost(hostId, gen)) return@withLock
                    if (doc == null) {
                        if (pending) syncErrors.tryEmit(Unit)
                        return@withLock
                    }
                    fontSize = (doc.value["fontSize"] as? JsonPrimitive)?.intOrNull
                    if (pending) {
                        val chosen = preference
                        val ok = runSuspendCatching {
                            repository.hostSettings.setSettings(hostId, NS, listOf(listOf("preference") to JsonPrimitive(chosen)), doc.revision)
                        }.getOrDefault(false)
                        if (!isCurrentHost(hostId, gen)) return@withLock
                        synchronized(stateLock) {
                            if (ok && preference == chosen) {
                                pending = false
                                prefs?.edit()?.putBoolean("pending", false)?.apply()
                            } else if (!ok) {
                                syncErrors.tryEmit(Unit)
                            }
                        }
                    } else {
                        val remote = (doc.value["preference"] as? JsonPrimitive)?.contentOrNull
                        synchronized(stateLock) {
                            if (!pending && remote in VALUES && isCurrentHost(hostId, gen)) {
                                selectedPreference = remote!!
                                prefs?.edit()?.putString("preference", preference)?.apply()
                            }
                        }
                    }
                }
            }
        }
        refresh()
    }

    private fun isCurrentHost(hostId: String, gen: Long): Boolean =
        activeHostId == hostId && generation.get() == gen

    fun refresh() { synchronizer?.invoke() }
    fun setPreference(value: String) {
        require(value in VALUES)
        synchronized(stateLock) {
            selectedPreference = value
            pending = true
            prefs?.edit()?.putString("preference", value)?.putBoolean("pending", true)?.apply()
        }
        refresh()
    }
    private val VALUES = setOf("light", "dark", "system")
    private const val NS = "ui-theme"
}
