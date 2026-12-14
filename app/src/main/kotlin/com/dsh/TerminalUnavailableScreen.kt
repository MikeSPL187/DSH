package com.dsh

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import com.dsh.core.designsystem.Dsh
import com.dsh.core.designsystem.kit.*
import kotlinx.coroutines.launch

@Composable
internal fun TerminalUnavailableScreen(
    onBack: (() -> Unit)?,
    onEnable: suspend () -> Boolean,
    applyStatusBarPadding: Boolean = (onBack != null),
) {
    var enabling by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val toast = rememberToast()
    val failed = stringResource(R.string.terminal_enable_failed)
    Box(Modifier.fillMaxSize().background(Dsh.colors.bg)) {
        Column(Modifier.fillMaxSize()) {
            Box(if (applyStatusBarPadding) Modifier else Modifier.consumeWindowInsets(WindowInsets.statusBars)) {
                SBar(
                    title = stringResource(R.string.terminal_title),
                    subtitle = null,
                    onBack = onBack,
                    backDescription = stringResource(com.dsh.feature.settings.R.string.st_back),
                )
            }
            FsView {
                FsEmpty(stringResource(R.string.terminal_enable_description))
                KBtn(stringResource(R.string.terminal_enable), {
                    enabling = true
                    scope.launch {
                        try { if (!onEnable()) toast.show(failed) } finally { enabling = false }
                    }
                }, Modifier.fillMaxWidth(), kind = BtnKind.Primary, busy = enabling, enabled = !enabling)
            }
        }
        ToastHost(toast, Modifier.imePadding())
    }
}
