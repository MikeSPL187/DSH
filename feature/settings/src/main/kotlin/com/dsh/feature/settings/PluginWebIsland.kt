package com.dsh.feature.settings

import android.annotation.SuppressLint
import android.widget.FrameLayout
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.dsh.core.designsystem.Dsh
import com.dsh.core.designsystem.DshCircleBadge
import com.dsh.core.designsystem.DshGlyphs
import com.dsh.core.designsystem.DshSpace
import com.dsh.plugin.runtimeweb.WebIslandContainer

/**
 * «Полный интерфейс» плагина (`49-2`): веб-клиент Host в островке WebView.
 *
 * WebView обёрнут в `FrameLayout` для перерасчёта раскладки родителя (`nudgeViewport`).
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun PluginWebIsland(
    port: Int,
    token: String?,
    modifier: Modifier = Modifier,
    reloadKey: Int = 0,
    focusSettingsLabels: List<String> = emptyList(),
    focusSectionId: String? = null,
    onLoadingChanged: (Boolean) -> Unit = {},
    onFailed: (String) -> Unit = {},
) {
    if (port <= 0) {
        val c = Dsh.colors
        Column(
            modifier = modifier.fillMaxSize().padding(DshSpace.screenMargin),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            DshCircleBadge(size = 42.dp, bg = c.blueSoft, ink = c.accent) {
                Icon(DshGlyphs.Server, contentDescription = null, modifier = Modifier.size(20.dp))
            }
            Spacer(Modifier.height(14.dp))
            Text(
                text = stringResource(R.string.pwi_host_not_running),
                style = Dsh.type.body,
                color = c.soft,
                textAlign = TextAlign.Center,
            )
        }
        return
    }
    var generation by remember(port, token) { mutableIntStateOf(0) }
    var needsRecreate by remember(port, token) { mutableStateOf(false) }
    var lastSeenReloadKey by remember(port, token) { mutableIntStateOf(reloadKey) }
    LaunchedEffect(reloadKey, needsRecreate) {
        if (reloadKey != lastSeenReloadKey) {
            lastSeenReloadKey = reloadKey
            if (needsRecreate) {
                needsRecreate = false
                generation += 1
            }
        }
    }
    val currentReloadKey = rememberUpdatedState(reloadKey)
    val currentFocusLabels = rememberUpdatedState(focusSettingsLabels)
    val currentFocusSectionId = rememberUpdatedState(focusSectionId)
    val loadingSink = rememberUpdatedState(onLoadingChanged)
    val failedSink = rememberUpdatedState(onFailed)
    key(port, token, generation) {
        val appliedReloadKey = remember { intArrayOf(reloadKey) }
        val appliedFocusLabels = remember { mutableStateOf(focusSettingsLabels) }
        val appliedFocusSectionId = remember { mutableStateOf(focusSectionId) }
        AndroidView(
            modifier = modifier.fillMaxSize(),
            factory = { context ->
                val frame = FrameLayout(context)
                val web = WebIslandContainer(
                    context = context,
                    allowedPort = port,
                    onLoadingChanged = { loading -> loadingSink.value(loading) },
                    onFailed = { reason ->
                        if (reason.contains("renderer crashed", ignoreCase = true)) {
                            needsRecreate = true
                        }
                        failedSink.value(reason)
                    },
                )
                frame.addView(
                    web,
                    FrameLayout.LayoutParams(
                        FrameLayout.LayoutParams.MATCH_PARENT,
                        FrameLayout.LayoutParams.MATCH_PARENT,
                    ),
                )
                web.apply {
                    focusSettingsSection(focusSettingsLabels, focusSectionId)
                    loadSurface(
                        surfaceSlot = "settings.section",
                        pluginId = "",
                        isolated = false,
                        token = token,
                    )
                }
                frame
            },
            update = { frame ->
                val view = frame.getChildAt(0) as? WebIslandContainer
                if (view == null || view.isReleased) {
                    val target = currentReloadKey.value
                    if (appliedReloadKey[0] != target) {
                        appliedReloadKey[0] = target
                        needsRecreate = false
                        generation += 1
                    }
                    return@AndroidView
                }
                val target = currentReloadKey.value
                if (appliedReloadKey[0] != target) {
                    appliedReloadKey[0] = target
                    view.reloadLast()
                }
                val labels = currentFocusLabels.value
                val focusId = currentFocusSectionId.value
                if (labels != appliedFocusLabels.value || focusId != appliedFocusSectionId.value) {
                    appliedFocusLabels.value = labels
                    appliedFocusSectionId.value = focusId
                    view.focusSettingsSection(labels, focusId)
                }
            },
            onRelease = { frame ->
                (frame.getChildAt(0) as? WebIslandContainer)?.let { web ->
                    runCatching { web.release() }
                }
            },
        )
    }
}
