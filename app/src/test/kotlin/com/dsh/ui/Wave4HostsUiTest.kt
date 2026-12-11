package com.dsh.ui

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.dsh.core.designsystem.DshTheme
import com.dsh.core.model.HostDescriptor
import com.dsh.core.model.RemoteHostTransport
import com.dsh.feature.sessions.DrawerHostItem
import com.dsh.feature.sessions.HostSwitcherSheetBody
import com.dsh.feature.settings.ui.RemoteHostRow
import com.dsh.feature.settings.ui.SettingsHomeScreen
import com.dsh.feature.settings.ui.SettingsUi
import com.dsh.feature.settings.ui.StPage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** UI-регрессия Wave 4.2: переключатель Телефон ⇄ Удалённый ПК / Облако / SSH и SettingsUi.remoteHostsSupported = true. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "ru-w360dp-h740dp-xxhdpi")
class Wave4HostsUiTest {

    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun settingsUiHasRemoteHostsSupportedTrueByDefaultAndRendersAt360dpFontScale13() {
        assertTrue(SettingsUi().remoteHostsSupported)
        val ui = SettingsUi(
            activeHostId = "host_pc",
            hostRunning = true,
            remotes = listOf(
                RemoteHostRow(
                    id = "host_pc",
                    name = "Workstation",
                    fingerprint = "ab12…ef90",
                    online = true,
                    transport = RemoteHostTransport.GATEWAY_HTTPS,
                    active = true,
                    tokenLast4 = "7890",
                    subtitle = "HTTPS · ab12…ef90",
                ),
                RemoteHostRow(
                    id = "ssh_1",
                    name = "Prod SSH",
                    fingerprint = "dev@box",
                    online = false,
                    transport = RemoteHostTransport.SSH,
                    sshHost = "dev@box",
                    sshWorkspace = "/srv/app",
                    subtitle = "SSH · dev@box",
                ),
            ),
        )
        compose.setContent {
            val base = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(base.density, fontScale = 1.3f)) {
                DshTheme(darkTheme = true) {
                    Box(Modifier.requiredSize(360.dp, 740.dp)) {
                        SettingsHomeScreen(ui = ui, onClose = {}, initialPage = StPage.Host)
                    }
                }
            }
        }
        compose.waitForIdle()
        compose.onNode(hasText("Телефон")).assertExists()
        compose.onNode(hasText("Workstation")).assertExists()
        compose.onNode(hasText("Prod SSH")).assertExists()
    }

    @Test
    fun hostSwitcherSheetSelectsPhoneRemoteCloudAndSsh() {
        val localId = HostDescriptor.Local().id
        val hosts = listOf(
            DrawerHostItem(localId, "Телефон", null, "Локальный Linux", online = true),
            DrawerHostItem("pc", "Домашний ПК", RemoteHostTransport.GATEWAY_HTTPS, "pc.example.com", online = false),
            DrawerHostItem("cloud", "Облако", RemoteHostTransport.CLOUD, "cloud.example.com", online = false),
            DrawerHostItem("ssh", "Сервер SSH", RemoteHostTransport.SSH, "SSH · dev@box", online = false),
        )
        var picked: String? = null
        compose.setContent {
            DshTheme(darkTheme = false) {
                Column {
                    HostSwitcherSheetBody(
                        hosts = hosts,
                        selectedId = localId,
                        onSelect = { picked = it.id },
                        onManageHosts = {},
                    )
                }
            }
        }
        compose.waitForIdle()
        compose.onNode(hasText("Сервер SSH")).performClick()
        compose.waitForIdle()
        assertEquals("ssh", picked)
    }

    @Test
    fun hostAddPageSwitchesBetweenHttpsAndSshTabsInPorcelainTheme() {
        compose.setContent {
            DshTheme(darkTheme = false) {
                Box(Modifier.requiredSize(412.dp, 915.dp)) {
                    SettingsHomeScreen(ui = SettingsUi(), onClose = {}, initialPage = StPage.HostAdd)
                }
            }
        }
        compose.waitForIdle()
        compose.onNode(hasText("SSH-воркспейс")).performClick()
        compose.waitForIdle()
        compose.onNode(hasText("Алиас хоста OpenSSH")).assertExists()
        compose.onNode(hasText("SHA-256 хелпера")).assertExists()
    }
}
