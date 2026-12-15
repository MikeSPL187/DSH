package com.dsh.ui

import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dsh.core.designsystem.Dsh
import com.dsh.core.designsystem.DshButton
import com.dsh.core.designsystem.DshButtonKind
import com.dsh.core.designsystem.DshCobaltPanel
import com.dsh.core.designsystem.DshCodeBlock
import com.dsh.core.designsystem.DshFlatRows
import com.dsh.core.designsystem.DshGlyphs
import com.dsh.core.designsystem.DshHeroHeading
import com.dsh.core.designsystem.DshIconButton
import com.dsh.core.designsystem.DshLogoWordmark
import com.dsh.core.designsystem.DshNote
import com.dsh.core.designsystem.DshNoteKind
import com.dsh.core.designsystem.DshRow2
import com.dsh.core.designsystem.DshSectionLabel
import com.dsh.core.designsystem.DshSegmented
import com.dsh.core.designsystem.DshSpace
import com.dsh.core.designsystem.DshSwitch
import com.dsh.core.designsystem.DshTabs
import com.dsh.core.designsystem.DshTheme
import com.dsh.core.designsystem.DshTopBar2
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Витрина компонентов Дизайн-системы DSH 2.0 в светлой, тёмной теме и на узком экране. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "ru-w411dp-h891dp-xxhdpi")
class DesignSystemGalleryTest {

    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private fun render(name: String, dark: Boolean) {
        compose.mainClock.autoAdvance = false
        compose.setContent { DshTheme(darkTheme = dark) { Showcase2() } }
        compose.mainClock.advanceTimeBy(1_500)
        ScreenShots.capture(compose, name, compose.activity)
    }

    @Test fun light() = render("00_design_light", dark = false)

    @Test fun dark() = render("01_design_dark", dark = true)

    @Config(qualifiers = "ru-w360dp-h740dp-xxhdpi")
    @Test fun narrow() = render("02_design_narrow", dark = false)
}

@Composable
private fun Showcase2() {
    var sleep by remember { mutableIntStateOf(1) }
    var tab by remember { mutableIntStateOf(0) }
    var notify by remember { mutableStateOf(true) }
    Column(Modifier.fillMaxSize().background(Dsh.colors.bg)) {
        DshTopBar2(
            leading = { DshLogoWordmark() },
            actions = { DshIconButton(DshGlyphs.Search, "Поиск", onClick = {}) },
        )
        Column(
            Modifier
                .verticalScroll(rememberScrollState())
                .padding(horizontal = DshSpace.screenMargin, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            DshCobaltPanel {
                Text("РАБОЧЕЕ ПРОСТРАНСТВО", style = Dsh.type.sectionLabel, color = Color(0xFFDEE7FF))
                DshHeroHeading("Atlas", italicLine = "feat/search", color = Color.White, fontSize = 36.sp)
                Text("Локальный Host · Подключён", style = Dsh.type.footnote, color = Color(0xFFDEE7FF))
            }
            DshTabs(listOf("Обзор", "Изменения", "История"), tab, { tab = it })
            DshSectionLabel("Провайдеры")
            DshFlatRows {
                row { DshRow2("DeepSeek", subtitle = "Ключ ••••9a65 · добавлен 12 окт", icon = DshGlyphs.Key, trailingText = "работает", trailingColor = Dsh.colors.ok) }
                row { DshRow2("Хранилище", icon = DshGlyphs.HardDrive, trailingText = "3,1 ГБ", chevron = true, onClick = {}) }
                row { DshRow2("Оформление", icon = DshGlyphs.Palette, trailingText = if (Dsh.colors.isDark) "Тёмная" else "Светлая", chevron = true, onClick = {}) }
            }
            DshSectionLabel("Уведомления", trailing = "2")
            DshFlatRows {
                row { DshRow2("Агент закончил задачу", subtitle = "Если приложение свёрнуто", icon = DshGlyphs.Bell, trailing = { DshSwitch(notify, { notify = it }) }) }
                row { DshRow2("Агент ждёт решения", subtitle = "Одобрение правок и удаления", icon = DshGlyphs.Shield, trailing = { DshSwitch(false, {}) }) }
            }
            DshNote("Резервная копия создана локально.", kind = DshNoteKind.Success)
            DshCodeBlock("val theme = DshLight // #1D4BFA", title = "DshTokens.kt", language = "kotlin")
            DshSectionLabel("Засыпать без дела")
            DshSegmented(listOf("5 мин", "15 мин", "30 мин", "Никогда"), sleep, { sleep = it })
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                DshButton("Отклонить", {}, Modifier.weight(1f), kind = DshButtonKind.Ghost)
                DshButton("Удалить 1,4 ГБ", {}, Modifier.weight(1.3f), kind = DshButtonKind.Danger)
            }
            DshButton("Продолжить", {}, Modifier.fillMaxWidth())
            DshButton("Ничего не выбрано", {}, Modifier.fillMaxWidth(), enabled = false)
            Spacer(Modifier.height(16.dp))
        }
    }
}
