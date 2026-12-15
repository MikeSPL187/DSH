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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.graphics.toArgb
import androidx.core.view.WindowCompat
import com.dsh.core.designsystem.Dsh
import com.dsh.core.designsystem.DshTheme
import com.dsh.feature.settings.HostTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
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
        applyRecentsProtection(this, protectRecents)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        @Suppress("DEPRECATION")
        window.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        AppLanguage.applySaved(this)
        protectRecents = if (intent.hasExtra(EXTRA_PROTECT_RECENTS)) {
            intent.getBooleanExtra(EXTRA_PROTECT_RECENTS, false)
        } else {
            com.dsh.feature.settings.logic.DshUserPrefs.biometric
        }
        applyRecentsProtection(this, protectRecents)

        val url = intent.getStringExtra(EXTRA_URL)?.trim().orEmpty()
        val workspaceRoot = intent.getStringExtra(EXTRA_WORKSPACE_ROOT)
            ?.takeIf { it.isNotBlank() }
            ?.let(::File)
        val canvasId = intent.getStringExtra(EXTRA_CANVAS_ID)
            ?.trim()
            ?.takeIf { CanvasStage.isValidId(it) }
        val canvasKind = intent.getStringExtra(EXTRA_CANVAS_KIND)
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?.let(CanvasStage::normalizeKind)
        val blockedPorts = intent.getIntArrayExtra(EXTRA_BLOCKED_PORTS)
            ?.filter { it in 1..65535 }
            ?.toSet()
            .orEmpty()
        val themePreference = intent.getStringExtra(EXTRA_THEME_PREFERENCE)
            ?.takeIf { it == "dark" || it == "light" || it == "system" }
            ?: HostTheme.preference

        val validWorkspaceTarget = workspaceRoot != null && url.startsWith(BrowserUrls.WORKSPACE_ORIGIN)
        val validCanvasTarget = canvasId != null && url == BrowserUrls.canvasUrl(canvasId)
        if (url.isBlank() || (!validWorkspaceTarget && !validCanvasTarget && !BrowserUrls.allowed(url, blockedPorts))) {
            finish()
            return
        }

        val target = BrowserTarget(
            url = url,
            workspaceRoot = workspaceRoot,
            canvasId = canvasId,
            canvasKind = canvasKind,
        )
        setContent {
            val effectiveDark = when (themePreference) {
                "dark" -> true
                "light" -> false
                else -> isSystemInDarkTheme()
            }
            val isSvgCanvas by produceState(
                initialValue = canvasKind == "svg",
                key1 = canvasId,
                key2 = canvasKind,
            ) {
                value = when {
                    canvasKind != null -> canvasKind == "svg"
                    validCanvasTarget && canvasId != null -> withContext(Dispatchers.IO) {
                        CanvasStage.load(cacheDir, canvasId)?.kind == "svg"
                    }
                    else -> false
                }
            }
            DshTheme(
                darkTheme = effectiveDark,
                highContrast = intent.getBooleanExtra(EXTRA_HIGH_CONTRAST, com.dsh.feature.settings.logic.DshUserPrefs.highContrast),
                reducedMotion = intent.getBooleanExtra(EXTRA_REDUCED_MOTION, com.dsh.feature.settings.logic.DshUserPrefs.reducedMotion),
                textScalePercent = intent.getIntExtra(EXTRA_TEXT_SCALE_PERCENT, com.dsh.feature.settings.logic.DshUserPrefs.textScalePercent),
            ) {
                val barBackground = Dsh.colors.bg.toArgb()
                SideEffect {
                    applyRecentsProtection(this@BrowserActivity, protectRecents)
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
                    skipDevToolsJs = isSvgCanvas,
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
        const val EXTRA_CANVAS_KIND = "dsh.browser.canvasKind"
        const val EXTRA_BLOCKED_PORTS = "dsh.browser.blockedPorts"
        const val EXTRA_PROTECT_RECENTS = "dsh.browser.protectRecents"
        const val EXTRA_THEME_PREFERENCE = "dsh.browser.themePreference"
        const val EXTRA_HIGH_CONTRAST = "dsh.browser.highContrast"
        const val EXTRA_REDUCED_MOTION = "dsh.browser.reducedMotion"
        const val EXTRA_TEXT_SCALE_PERCENT = "dsh.browser.textScalePercent"

        fun launch(
            context: Context,
            target: BrowserTarget,
            blockedPorts: Set<Int>,
            protectRecents: Boolean = com.dsh.feature.settings.logic.DshUserPrefs.biometric,
            themePreference: String = HostTheme.preference,
        ) {
            val intent = Intent(context, BrowserActivity::class.java).apply {
                putExtra(EXTRA_URL, target.url)
                target.workspaceRoot?.absolutePath?.let { putExtra(EXTRA_WORKSPACE_ROOT, it) }
                target.canvasId?.let { putExtra(EXTRA_CANVAS_ID, it) }
                target.canvasKind?.let { putExtra(EXTRA_CANVAS_KIND, it) }
                putExtra(EXTRA_BLOCKED_PORTS, blockedPorts.filter { it in 1..65535 }.toIntArray())
                putExtra(EXTRA_PROTECT_RECENTS, protectRecents)
                putExtra(EXTRA_THEME_PREFERENCE, themePreference)
                putExtra(EXTRA_HIGH_CONTRAST, com.dsh.feature.settings.logic.DshUserPrefs.highContrast)
                putExtra(EXTRA_REDUCED_MOTION, com.dsh.feature.settings.logic.DshUserPrefs.reducedMotion)
                putExtra(EXTRA_TEXT_SCALE_PERCENT, com.dsh.feature.settings.logic.DshUserPrefs.textScalePercent)
                if (context !is android.app.Activity) {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
            }
            context.startActivity(intent)
        }
    }
}
