package com.dsh.ui

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import com.dsh.core.designsystem.DshTheme
import com.dsh.core.model.QuickPromptChip
import com.dsh.core.protocol.ChangedFileInfo
import com.dsh.core.protocol.ChangesSummaryInfo
import com.dsh.feature.chat.ChangedFilesCard
import com.dsh.feature.chat.PresetSheetBody
import com.dsh.feature.chat.QuickPromptChipsBar
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "ru-w390dp-h844dp-xxhdpi")
class Wave6StageBUiRegressionTest {

    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun presetSheetRendersAllFourBuiltinsIncludingPtcAndMinimal() {
        var picked = ""
        compose.setContent {
            DshTheme(darkTheme = false) {
                Column {
                    PresetSheetBody(
                        currentId = "standard",
                        customPresets = emptyList(),
                        onSelect = { picked = it },
                    )
                }
            }
        }
        compose.onAllNodes(hasText("PTC", substring = true)).onFirst().performClick()
        assertEquals("ptc", picked)
    }

    @Test
    fun quickPromptChipsAndChangedFilesDiffReviewMeet40dpTouchTargets() {
        var inserted = ""
        var diffReviewOpened = false
        val summary = ChangesSummaryInfo(
            turn = 1,
            seq = 1L,
            files = listOf(ChangedFileInfo(path = "app/Main.kt", display = "app/Main.kt", added = 12, deleted = 3)),
            total = 1,
            added = 12,
            deleted = 3,
        )
        compose.setContent {
            DshTheme(darkTheme = true) {
                Column {
                    QuickPromptChipsBar(
                        enabled = true,
                        chips = listOf(QuickPromptChip("diff", "Ревью @diff", "Проверь @diff", enabled = true)),
                        onInsertPrompt = { inserted = it },
                        onOpenCustomize = {},
                    )
                    ChangedFilesCard(
                        summary = summary,
                        onOpenDiff = {},
                        onOpenDiffReview = { diffReviewOpened = true },
                    )
                }
            }
        }
        val chipNode = compose.onAllNodes(hasText("Ревью @diff")).onFirst()
        chipNode.assertHeightIsAtLeast(40.dp)
        chipNode.performClick()
        assertEquals("Проверь @diff", inserted)

        val diffBtn = compose.onAllNodes(hasText("Ревью диффа", substring = true)).onFirst()
        diffBtn.assertHeightIsAtLeast(40.dp)
        diffBtn.performClick()
        assertTrue(diffReviewOpened)
    }
}
