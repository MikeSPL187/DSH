package com.dsh.ui

import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.performTextReplacement
import com.dsh.core.designsystem.DshTheme
import com.dsh.feature.settings.logic.AutoFreq
import com.dsh.feature.settings.logic.Automation
import com.dsh.feature.settings.ui.AutomationActions
import com.dsh.feature.settings.ui.AutomationHomeScreen
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AutomationHomeScreenEditNameTest {

    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun existingAutomationNameCanBeEditedAndSaved() {
        var items by mutableStateOf(
            listOf(
                Automation(
                    id = "au-1",
                    name = "Старое имя",
                    freq = AutoFreq.Daily,
                    time = "09:00",
                    prompt = "Проверь тесты",
                ),
            ),
        )
        val savedNames = mutableListOf<String>()
        val actions = object : AutomationActions {
            override fun save(a: Automation): Boolean {
                savedNames += a.name
                items = items.map { if (it.id == a.id) a else it }
                return true
            }
        }
        compose.setContent {
            DshTheme {
                AutomationHomeScreen(
                    items = items,
                    onClose = {},
                    actions = actions,
                    now = 1_700_000_000_000L,
                    initialEdit = "au-1",
                )
            }
        }
        compose.waitForIdle()
        // Поле имени должно быть доступно и для существующей автоматизации.
        compose.onNode(hasSetTextAction() and hasText("Старое имя")).performTextReplacement("Новое имя")
        compose.mainClock.advanceTimeBy(600)
        compose.waitForIdle()

        assertTrue("save must be called with the updated name", "Новое имя" in savedNames)
        assertEquals("Новое имя", items.single().name)
        // Заголовок верхней панели SBar также должен отразить новое имя.
        assertTrue(compose.onAllNodes(hasText("Новое имя")).fetchSemanticsNodes().size >= 2)
    }
}
