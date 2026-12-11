package com.dsh.ui

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.performClick
import com.dsh.core.designsystem.DshLightPanelColors
import com.dsh.core.designsystem.DshPanelColors
import com.dsh.core.designsystem.DshSegmented
import com.dsh.core.designsystem.DshSheetScaffold
import com.dsh.core.designsystem.DshTheme
import com.dsh.core.designsystem.dshPanelColors
import com.dsh.core.designsystem.kit.DshStackScreen
import com.dsh.core.designsystem.kit.PageStack
import com.dsh.core.designsystem.kit.Segm
import com.dsh.core.protocol.SessionRawFrame
import com.dsh.feature.chat.PlanReviewInfo
import com.dsh.feature.chat.PlanReviewScreen
import com.dsh.feature.chat.buildTrajectory
import com.dsh.planReviewOf
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class Wave3UiRegressionTest {

    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    @Test
    @Config(sdk = [34], qualifiers = "night")
    fun dshPanelColorsRespectsExplicitPorcelainThemeUnderSystemDarkMode() {
        var resolved: DshPanelColors? = null
        compose.setContent {
            DshTheme(darkTheme = false) {
                resolved = dshPanelColors()
            }
        }
        compose.waitForIdle()
        assertEquals(DshLightPanelColors, resolved)
        assertFalse(resolved!!.isDark)
    }

    @Test
    fun segmentedControlsDoNotCrashOnEmptyOptions() {
        compose.setContent {
            DshTheme {
                Column {
                    Segm(options = emptyList(), selected = 0, onSelect = {})
                    DshSegmented(options = emptyList(), selected = 0, onSelect = {})
                }
            }
        }
        compose.waitForIdle()
    }

    @Test
    fun sheetScaffoldAndStackScreenHideBackgroundFromSemanticsWhenSheetOpen() {
        var open by mutableStateOf(true)
        compose.setContent {
            DshTheme {
                DshSheetScaffold(
                    sheet = if (open) { { Text("SheetContent") } } else null,
                    onDismiss = { open = false },
                ) {
                    Text("BackgroundContent")
                }
            }
        }
        compose.waitForIdle()
        compose.onAllNodes(hasText("BackgroundContent")).assertCountEquals(0)
        compose.onAllNodes(hasText("SheetContent")).assertCountEquals(1)

        open = false
        compose.waitForIdle()
        compose.onAllNodes(hasText("BackgroundContent")).assertCountEquals(1)
    }

    @Test
    fun stackScreenHidesBackgroundWhenSheetOpen() {
        var open by mutableStateOf(true)
        val stack = PageStack("root")
        compose.setContent {
            DshTheme {
                DshStackScreen(
                    stack = stack,
                    onClose = {},
                    sheetOpen = open,
                    bar = { _, _ -> Box {} },
                    overlay = { if (open) Text("OverlaySheet") },
                ) {
                    Text("MainPageBody")
                }
            }
        }
        compose.waitForIdle()
        compose.onAllNodes(hasText("MainPageBody")).assertCountEquals(0)
        open = false
        compose.waitForIdle()
        compose.onAllNodes(hasText("MainPageBody")).assertCountEquals(1)
    }

    @Test
    fun planReviewScreenResetsSentStateWhenSubmittingFailsAndReturnsFalse() {
        var submitting by mutableStateOf(false)
        var approveClicks = 0
        val review = PlanReviewInfo(
            eventId = "ev-1",
            questionId = "q-1",
            markdown = "# Plan\n1. Step one",
            approveLabel = "Approve",
            keepLabel = "Revise",
        )
        compose.setContent {
            DshTheme {
                PlanReviewScreen(
                    review = review,
                    session = "Test Session",
                    onBack = {},
                    onApprove = {
                        approveClicks++
                        submitting = true
                    },
                    onFeedback = {},
                    submitting = submitting,
                )
            }
        }
        compose.waitForIdle()
        val approveText = compose.activity.getString(com.dsh.feature.chat.R.string.plan_review_go)
        compose.onNode(hasText(approveText)).performClick()
        compose.waitForIdle()
        assertEquals(1, approveClicks)

        // Пока идёт отправка, повторное нажатие заблокировано.
        compose.onNode(hasText(approveText)).performClick()
        compose.waitForIdle()
        assertEquals(1, approveClicks)

        // Ошибка отправки (submitting -> false) разблокирует кнопку для повтора.
        submitting = false
        compose.waitForIdle()
        compose.onNode(hasText(approveText)).performClick()
        compose.waitForIdle()
        assertEquals(2, approveClicks)
    }

    @Test
    fun planReviewOfIgnoresJsonNullFields() {
        val array = Json.parseToJsonElement(
            """[{"id":null,"detail":null,"intent":{"kind":"plan-review","approve":null},"options":[{"label":null}]}]""",
        ) as JsonArray
        assertNull(planReviewOf("ev-null", array))
    }

    @Test
    fun buildTrajectoryMasksSecretsAndTruncatesOversizedRawFrames() {
        val secret = "sk-1234567890abcdefghijklmnop"
        val filler = "a".repeat(12_000)
        val frameJson = """{"type":"item","value":{"type":"event","event":{"type":"assistant/message","seq":7,"data":{"turn":1,"step":1,"message":{"content":"Bearer $secret $filler"}}}}}"""
        val rows = buildTrajectory(listOf(SessionRawFrame(1, "event", frameJson, 100L)))
        assertEquals(1, rows.size)
        val row = rows.single()
        assertFalse("raw must mask secret token", row.raw.contains(secret))
        assertFalse("detail must mask secret token", row.detail.contains(secret))
        assertTrue("raw must be bounded", row.raw.length <= 8_100)
    }
}
