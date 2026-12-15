package com.dsh.feature.chat

import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.dsh.core.designsystem.DshButton
import com.dsh.core.designsystem.DshButtonKind
import com.dsh.core.designsystem.DshGlyphs
import com.dsh.core.designsystem.DshNote
import com.dsh.core.designsystem.DshNoteKind

/** Есть ли у телефона интернет (Android проверил доступ), с подпиской на изменения. */
@Composable
fun rememberOnline(): Boolean {
    val ctx = LocalContext.current
    val cm = remember { ctx.getSystemService(ConnectivityManager::class.java) }
    fun now(excludeLost: Network? = null): Boolean {
        if (cm == null) return true
        val active = cm.activeNetwork ?: return false
        if (excludeLost != null && active == excludeLost) return false
        val caps = cm.getNetworkCapabilities(active) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }
    val state = remember { mutableStateOf(now()) }
    DisposableEffect(cm) {
        state.value = now()
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                val hasInternet = cm?.getNetworkCapabilities(network)?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) ?: true
                state.value = hasInternet || now()
            }

            override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) {
                state.value = networkCapabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) || now()
            }

            override fun onLost(network: Network) {
                state.value = now(excludeLost = network)
            }

            override fun onUnavailable() {
                state.value = false
            }
        }
        runCatching { cm?.registerDefaultNetworkCallback(cb) }
        onDispose { runCatching { cm?.unregisterNetworkCallback(cb) } }
    }
    return state.value
}

/** Состояние плашки сети `.netbar` (39-1..40-4, 65-1..66-3). */
/** HostDenied — Host запущен, но не принял вход приложения (G-19): все вызовы падали бы по одному. */
enum class NetState { Offline, Checking, Back, HostDenied }

/**
 * Плашка «Нет соединения» / «Снова в сети» под шапкой в Дизайн-системе 2.0 (`DshNote`).
 */
@Composable
fun NetBar(state: NetState, onRetry: () -> Unit, modifier: Modifier = Modifier) {
    val ok = state == NetState.Back
    val kind = when (state) {
        NetState.Back -> DshNoteKind.Success
        NetState.HostDenied -> DshNoteKind.Danger
        NetState.Offline, NetState.Checking -> DshNoteKind.Warn
    }
    val icon = when (state) {
        NetState.Back -> DshGlyphs.Wifi
        NetState.HostDenied -> DshGlyphs.Alert
        NetState.Checking -> DshGlyphs.Refresh
        NetState.Offline -> DshGlyphs.WifiOff
    }
    val title = stringResource(
        when (state) {
            NetState.Offline -> R.string.ck_net_off
            NetState.Checking -> R.string.ck_net_checking
            NetState.Back -> R.string.ck_net_back
            NetState.HostDenied -> R.string.ck_host_denied
        },
    )
    val subtitle = stringResource(
        when (state) {
            NetState.Offline -> R.string.ck_net_off_sub
            NetState.Checking -> R.string.ck_net_checking_sub
            NetState.Back -> R.string.ck_net_back_sub
            NetState.HostDenied -> R.string.ck_host_denied_sub
        },
    )
    val actionText = stringResource(if (state == NetState.HostDenied) R.string.ck_host_restart else R.string.ck_retry)
    Column(modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite }) {
        DshNote(
            text = "$title\n$subtitle",
            kind = kind,
            icon = icon,
            trailing = if (!ok) {
                {
                    DshButton(
                        text = actionText,
                        onClick = onRetry,
                        kind = DshButtonKind.Text,
                        modifier = Modifier.padding(start = 4.dp),
                    )
                }
            } else null,
        )
    }
}
