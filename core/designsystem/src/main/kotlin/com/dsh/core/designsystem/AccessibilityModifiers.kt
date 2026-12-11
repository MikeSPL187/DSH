package com.dsh.core.designsystem

import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.invisibleToUser

/**
 * Скрывает фоновый контент от TalkBack, служб специальных возможностей и клавиатурного фокуса,
 * когда поверх него открыт лист, диалог или полноэкранный оверлей.
 * Совместимо с Compose UI 1.7.x (`invisibleToUser()` + `canFocus = false`).
 */
@OptIn(ExperimentalComposeUiApi::class)
fun Modifier.dshHideBehindOverlay(hidden: Boolean): Modifier =
    if (!hidden) {
        this
    } else {
        this
            .clearAndSetSemantics { invisibleToUser() }
            .focusProperties { canFocus = false }
    }
