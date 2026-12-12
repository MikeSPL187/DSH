package com.dsh

import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.graphics.toArgb
import androidx.core.view.WindowCompat
import com.dsh.core.designsystem.Dsh
import com.dsh.core.designsystem.DshTheme
import com.dsh.feature.settings.HostTheme
import java.io.File

/**
 * Изолированная Activity встроенного браузера (`android:process=":browser"`).
 *
 * Работает в отдельном процессе того же APK с собственным каталогом WebView
 * (`WebView.setDataDirectorySuffix("browser")`), не делит `CookieManager`, Room и Keystore
 * с основным процессом и блокирует доступ к внутренним портам DSH (`localHostPort`,
 * `bridgePort`, `proxyPort`).
 */
class BrowserActivity : ComponentActivity() {
    private var protectRecents = false

    override fun attachBaseContext(base: Context) {
        super.attachBaseContext(AppLanguage.wrap(base))
    }

    override fun onResume() {
        super.onResume()
        applyRecentsProtection(
            this,
            protectRecents || com.dsh.feature.settings.logic.DshUserPrefs.biometric,
        )
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        AppLanguage.applySaved(this)
        protectRecents = intent.getBooleanExtra(EXTRA_PROTECT_RECENTS, false) ||
            com.dsh.feature.settings.logic.DshUserPrefs.biometric
        applyRecentsProtection(this, protectRecents)

        val url = intent.getStringExtra(EXTRA_URL)?.trim().orEmpty()
        val workspaceRoot = intent.getStringExtra(EXTRA_WORKSPACE_ROOT)
            ?.takeIf { it.isNotBlank() }
            ?.let(::File)
        val canvasId = intent.getStringExtra(EXTRA_CANVAS_ID)
            ?.trim()
            ?.takeIf { CanvasStage.isValidId(it) }
        val blockedPorts = intent.getIntArrayExtra(EXTRA_BLOCKED_PORTS)
            ?.filter { it in 1..65535 }
            ?.toSet()
            .orEmpty()

        val validWorkspaceTarget = workspaceRoot != null && url.startsWith(BrowserUrls.WORKSPACE_ORIGIN)
        val validCanvasTarget = canvasId != null && url == BrowserUrls.canvasUrl(canvasId)
        if (url.isBlank() || (!validWorkspaceTarget && !validCanvasTarget && !BrowserUrls.allowed(url, blockedPorts))) {
            finish()
            return
        }

        val staged = if (validCanvasTarget && canvasId != null) {
            CanvasStage.load(cacheDir, canvasId)
        } else {
            null
        }
        val target = BrowserTarget(url = url, workspaceRoot = workspaceRoot, canvasId = canvasId)
        setContent {
            val effectiveDark = when (HostTheme.preference) {
                "dark" -> true
                "light" -> false
                else -> isSystemInDarkTheme()
            }
            DshTheme(darkTheme = effectiveDark) {
                val barBackground = Dsh.colors.bg.toArgb()
                SideEffect {
                    applyRecentsProtection(
                        this@BrowserActivity,
                        protectRecents || com.dsh.feature.settings.logic.DshUserPrefs.biometric,
                    )
                    @Suppress("DEPRECATION")
                    window.statusBarColor = android.graphics.Color.TRANSPARENT
                    @Suppress("DEPRECATION")
                    window.navigationBarColor = barBackground
                    if (Build.VERSION.SDK_INT >= 29) window.isNavigationBarContrastEnforced = false
                    WindowCompat.getInsetsController(window, window.decorView).apply {
                        isAppearanceLightStatusBars = !effectiveDark
                        isAppearanceLightNavigationBars = !effectiveDark
                    }
                }
                BrowserScreen(
                    target = target,
                    blockedPorts = blockedPorts,
                    onClose = { finish() },
                    isolatedProcess = true,
                    skipDevToolsJs = (staged?.kind == "svg"),
                    onSendToChat = { md ->
                        BrowserDevTools.sendToMainActivity(this@BrowserActivity, md)
                        finish()
                    },
                )
            }
        }
    }

    companion object {
        const val EXTRA_URL = "dsh.browser.url"
        const val EXTRA_WORKSPACE_ROOT = "dsh.browser.workspaceRoot"
        const val EXTRA_CANVAS_ID = "dsh.browser.canvasId"
        const val EXTRA_BLOCKED_PORTS = "dsh.browser.blockedPorts"
        const val EXTRA_PROTECT_RECENTS = "dsh.browser.protectRecents"

        fun launch(
            context: Context,
            target: BrowserTarget,
            blockedPorts: Set<Int>,
            protectRecents: Boolean = com.dsh.feature.settings.logic.DshUserPrefs.biometric,
        ) {
            val intent = Intent(context, BrowserActivity::class.java).apply {
                putExtra(EXTRA_URL, target.url)
                target.workspaceRoot?.absolutePath?.let { putExtra(EXTRA_WORKSPACE_ROOT, it) }
                target.canvasId?.let { putExtra(EXTRA_CANVAS_ID, it) }
                putExtra(EXTRA_BLOCKED_PORTS, blockedPorts.filter { it in 1..65535 }.toIntArray())
                putExtra(EXTRA_PROTECT_RECENTS, protectRecents)
                if (context !is android.app.Activity) {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
            }
            context.startActivity(intent)
        }
    }
}
