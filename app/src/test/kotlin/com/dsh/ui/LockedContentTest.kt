package com.dsh.ui

import androidx.activity.ComponentActivity
import androidx.compose.material3.Text
import androidx.compose.foundation.clickable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.performClick
import androidx.compose.runtime.CompositionLocalProvider
import com.dsh.LockedContent
import com.dsh.core.designsystem.DshTheme
import com.dsh.core.designsystem.LocalScreenLocked
import com.dsh.core.designsystem.ScreenLockState
import com.dsh.feature.chat.QueueOrSteerSheet
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * G-07: под замком основной интерфейс не виден службам специальных возможностей — раньше блокировка была
 * только картинкой поверх, и TalkBack читал чат и нажимал «Разрешить» в одобрении агента.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34])
class LockedContentTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun lockedUiHasNoSemanticsAndUnlockRestoresIt() {
        var locked by mutableStateOf(true)
        var allowed = 0
        compose.setContent {
            DshTheme {
                LockedContent(locked) { Text("Разрешить", Modifier.clickable { allowed++ }) }
            }
        }
        assertTrue(compose.onAllNodes(hasText("Разрешить")).fetchSemanticsNodes().isEmpty())
        locked = false
        compose.waitForIdle()
        compose.onNode(hasText("Разрешить")).performClick()
        assertEquals(1, allowed)
    }

    @Test
    fun queueOrSteerSheetDoesNotRenderWhenScreenLocked() {
        try {
            ScreenLockState.locked = false
            val queueLabel = compose.activity.getString(com.dsh.feature.chat.R.string.qs_queue_title)
            var locked by mutableStateOf(true)
            compose.setContent {
                DshTheme {
                    CompositionLocalProvider(LocalScreenLocked provides locked) {
                        QueueOrSteerSheet(
                            initialText = "Секретное сообщение",
                            onConfirm = { _, _ -> },
                            onDismiss = {},
                        )
                    }
                }
            }
            compose.waitForIdle()
            assertTrue(compose.onAllNodes(hasText("Секретное сообщение")).fetchSemanticsNodes().isEmpty())
            assertTrue(compose.onAllNodes(hasText(queueLabel)).fetchSemanticsNodes().isEmpty())

            compose.runOnUiThread { locked = false }
            compose.waitForIdle()
            assertTrue(compose.onAllNodes(hasText("Секретное сообщение")).fetchSemanticsNodes().isNotEmpty())
            assertTrue(compose.onAllNodes(hasText(queueLabel)).fetchSemanticsNodes().isNotEmpty())

            compose.runOnUiThread { ScreenLockState.locked = true }
            compose.waitForIdle()
            assertTrue(compose.onAllNodes(hasText("Секретное сообщение")).fetchSemanticsNodes().isEmpty())
            assertTrue(compose.onAllNodes(hasText(queueLabel)).fetchSemanticsNodes().isEmpty())
        } finally {
            ScreenLockState.locked = false
        }
    }
}
