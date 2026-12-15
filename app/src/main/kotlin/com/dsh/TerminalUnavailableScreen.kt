package com.dsh

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.dsh.core.designsystem.Dsh
import com.dsh.core.designsystem.DshButton
import com.dsh.core.designsystem.DshButtonKind
import com.dsh.core.designsystem.DshCircleBadge
import com.dsh.core.designsystem.DshGlyphs
import com.dsh.core.designsystem.DshSpace
import com.dsh.core.designsystem.kit.SBar
import com.dsh.core.designsystem.kit.ToastHost
import com.dsh.core.designsystem.kit.rememberToast
import kotlinx.coroutines.launch

/** Экран выключенного плагина терминала `23-3` в Дизайн-системе 2.0. */
@Composable
internal fun TerminalUnavailableScreen(
    onBack: (() -> Unit)?,
    onEnable: suspend () -> Boolean,
    applyStatusBarPadding: Boolean = (onBack != null),
) {
    val c = Dsh.colors
    var enabling by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val toast = rememberToast()
    val failed = stringResource(R.string.terminal_enable_failed)
    Box(Modifier.fillMaxSize().background(c.bg)) {
        Column(Modifier.fillMaxSize()) {
            Box(if (applyStatusBarPadding) Modifier else Modifier.consumeWindowInsets(WindowInsets.statusBars)) {
                SBar(
                    title = stringResource(R.string.terminal_title),
                    subtitle = null,
                    onBack = onBack,
                    backDescription = stringResource(com.dsh.feature.settings.R.string.st_back),
                )
            }
            Column(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .navigationBarsPadding()
                    .imePadding()
                    .padding(DshSpace.screenMargin),
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                DshCircleBadge(size = 42.dp, bg = c.blueSoft, ink = c.accent) {
                    Icon(DshGlyphs.Term, contentDescription = null, modifier = Modifier.size(20.dp))
                }
                Spacer(Modifier.height(14.dp))
                Text(
                    text = stringResource(R.string.terminal_title),
                    style = Dsh.type.title,
                    color = c.ink,
                    textAlign = TextAlign.Center,
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    text = stringResource(R.string.terminal_enable_description),
                    style = Dsh.type.body,
                    color = c.soft,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.widthIn(max = 320.dp),
                )
                Spacer(Modifier.height(20.dp))
                DshButton(
                    text = stringResource(R.string.terminal_enable),
                    onClick = {
                        enabling = true
                        scope.launch {
                            try {
                                if (!onEnable()) toast.show(failed)
                            } finally {
                                enabling = false
                            }
                        }
                    },
                    kind = DshButtonKind.Primary,
                    icon = DshGlyphs.Term,
                    busy = enabling,
                    enabled = !enabling,
                    modifier = Modifier.fillMaxWidth().widthIn(max = 360.dp),
                )
            }
        }
        ToastHost(toast, Modifier.imePadding())
    }
}
