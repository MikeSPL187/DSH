package com.dsh.feature.settings.logic

import com.dsh.core.designsystem.kit.*
import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/**
 * Настройки, которые живут только в приложении: размер шрифта кода, вибрация,
 * вход по отпечатку, уведомления «агент ждёт решения» и об автоматизациях.
 * Значения — Compose-состояние: экраны перерисовываются сразу после изменения.
 */
object DshUserPrefs {
    private const val PREFS = "dsh_user_prefs"
    private var app: Context? = null

    private var _codeSize by mutableIntStateOf(13)
    private var _haptics by mutableStateOf(true)
    private var _biometric by mutableStateOf(false)
    private var _notifAsk by mutableStateOf(true)
    private var _notifAuto by mutableStateOf("err")
    private var _ollamaEnabled by mutableStateOf(false)
    private var _ollamaBaseUrl by mutableStateOf("http://127.0.0.1:11434/v1")
    private var _ollamaModels by mutableStateOf("")
    private var _lmStudioEnabled by mutableStateOf(false)
    private var _lmStudioBaseUrl by mutableStateOf("http://127.0.0.1:1234/v1")
    private var _lmStudioModels by mutableStateOf("")
    private var _allowLanLocalModels by mutableStateOf(false)
    private var _customDirectBaseUrl by mutableStateOf("")
    private var _customDirectModels by mutableStateOf("")
    private var _ideSplitRatio by mutableFloatStateOf(0.48f)
    private var _quickPromptsEnabled by mutableStateOf(true)
    private var _quickPromptsJson by mutableStateOf("")
    private var _lspAutoFeedErrors by mutableStateOf(false)
    private var _textScalePercent by mutableIntStateOf(100)
    private var _highContrast by mutableStateOf(false)
    private var _reducedMotion by mutableStateOf(false)
    private var _announceSummaries by mutableStateOf(true)
    private var _developerMode by mutableStateOf(false)
    private var _termWordWrap by mutableStateOf(true)
    private var _termShowKeysRow by mutableStateOf(true)

    var codeSize: Int get() = _codeSize; set(v) { _codeSize = v.coerceIn(11, 16); edit { putInt("codeSize", _codeSize) } }
    var haptics: Boolean get() = _haptics; set(v) { _haptics = v; edit { putBoolean("haptics", v) } }
    var biometric: Boolean get() = _biometric; set(v) { _biometric = v; edit { putBoolean("biometric", v) } }
    var notifAsk: Boolean get() = _notifAsk; set(v) { _notifAsk = v; edit { putBoolean("notifAsk", v) } }
    /** `always` / `err` / `never`. */
    var notifAuto: String get() = _notifAuto; set(v) { _notifAuto = v; edit { putString("notifAuto", v) } }
    var ollamaEnabled: Boolean get() = _ollamaEnabled; set(v) { _ollamaEnabled = v; edit { putBoolean("ollamaEnabled", v) } }
    var ollamaBaseUrl: String get() = _ollamaBaseUrl; set(v) { _ollamaBaseUrl = v.ifBlank { "http://127.0.0.1:11434/v1" }; edit { putString("ollamaBaseUrl", _ollamaBaseUrl) } }
    var ollamaModels: String get() = _ollamaModels; set(v) { _ollamaModels = v; edit { putString("ollamaModels", v) } }
    var lmStudioEnabled: Boolean get() = _lmStudioEnabled; set(v) { _lmStudioEnabled = v; edit { putBoolean("lmStudioEnabled", v) } }
    var lmStudioBaseUrl: String get() = _lmStudioBaseUrl; set(v) { _lmStudioBaseUrl = v.ifBlank { "http://127.0.0.1:1234/v1" }; edit { putString("lmStudioBaseUrl", _lmStudioBaseUrl) } }
    var lmStudioModels: String get() = _lmStudioModels; set(v) { _lmStudioModels = v; edit { putString("lmStudioModels", v) } }
    var allowLanLocalModels: Boolean get() = _allowLanLocalModels; set(v) { _allowLanLocalModels = v; edit { putBoolean("allowLanLocalModels", v) } }
    var customDirectBaseUrl: String get() = _customDirectBaseUrl; set(v) { _customDirectBaseUrl = v; edit { putString("customDirectBaseUrl", v) } }
    var customDirectModels: String get() = _customDirectModels; set(v) { _customDirectModels = v; edit { putString("customDirectModels", v) } }
    var ideSplitRatio: Float get() = _ideSplitRatio; set(v) { _ideSplitRatio = v.coerceIn(0.30f, 0.70f); edit { putFloat("ideSplitRatio", _ideSplitRatio) } }
    var quickPromptsEnabled: Boolean get() = _quickPromptsEnabled; set(v) { _quickPromptsEnabled = v; edit { putBoolean("quickPromptsEnabled", v) } }
    var quickPromptsJson: String get() = _quickPromptsJson; set(v) { _quickPromptsJson = v; edit { putString("quickPromptsJson", v) } }
    var lspAutoFeedErrors: Boolean get() = _lspAutoFeedErrors; set(v) { _lspAutoFeedErrors = v; edit { putBoolean("lspAutoFeedErrors", v) } }
    var textScalePercent: Int
        get() = _textScalePercent
        set(v) {
            val snapped = ((v.coerceIn(100, 200) + 5) / 10) * 10
            _textScalePercent = snapped.coerceIn(100, 200)
            edit { putInt("textScalePercent", _textScalePercent) }
        }
    var highContrast: Boolean get() = _highContrast; set(v) { _highContrast = v; edit { putBoolean("highContrast", v) } }
    var reducedMotion: Boolean get() = _reducedMotion; set(v) { _reducedMotion = v; edit { putBoolean("reducedMotion", v) } }
    var announceSummaries: Boolean get() = _announceSummaries; set(v) { _announceSummaries = v; edit { putBoolean("announceSummaries", v) } }
    var developerMode: Boolean get() = _developerMode; set(v) { _developerMode = v; edit { putBoolean("developerMode", v) } }
    var termWordWrap: Boolean get() = _termWordWrap; set(v) { _termWordWrap = v; edit { putBoolean("termWordWrap", v) } }
    var termShowKeysRow: Boolean get() = _termShowKeysRow; set(v) { _termShowKeysRow = v; edit { putBoolean("termShowKeysRow", v) } }

    fun init(context: Context) {
        app = context.applicationContext
        val p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        _codeSize = p.getInt("codeSize", 13).coerceIn(11, 16)
        _haptics = p.getBoolean("haptics", true)
        _biometric = p.getBoolean("biometric", false)
        _notifAsk = p.getBoolean("notifAsk", true)
        _notifAuto = p.getString("notifAuto", "err") ?: "err"
        _ollamaEnabled = p.getBoolean("ollamaEnabled", false)
        _ollamaBaseUrl = p.getString("ollamaBaseUrl", "http://127.0.0.1:11434/v1")?.ifBlank { "http://127.0.0.1:11434/v1" } ?: "http://127.0.0.1:11434/v1"
        _ollamaModels = p.getString("ollamaModels", "").orEmpty()
        _lmStudioEnabled = p.getBoolean("lmStudioEnabled", false)
        _lmStudioBaseUrl = p.getString("lmStudioBaseUrl", "http://127.0.0.1:1234/v1")?.ifBlank { "http://127.0.0.1:1234/v1" } ?: "http://127.0.0.1:1234/v1"
        _lmStudioModels = p.getString("lmStudioModels", "").orEmpty()
        _allowLanLocalModels = p.getBoolean("allowLanLocalModels", false)
        _customDirectBaseUrl = p.getString("customDirectBaseUrl", "").orEmpty()
        _customDirectModels = p.getString("customDirectModels", "").orEmpty()
        _ideSplitRatio = p.getFloat("ideSplitRatio", 0.48f).coerceIn(0.30f, 0.70f)
        _quickPromptsEnabled = p.getBoolean("quickPromptsEnabled", true)
        _quickPromptsJson = p.getString("quickPromptsJson", "").orEmpty()
        _lspAutoFeedErrors = p.getBoolean("lspAutoFeedErrors", false)
        _textScalePercent = (((p.getInt("textScalePercent", 100).coerceIn(100, 200) + 5) / 10) * 10).coerceIn(100, 200)
        _highContrast = p.getBoolean("highContrast", false)
        _reducedMotion = p.getBoolean("reducedMotion", false)
        _announceSummaries = p.getBoolean("announceSummaries", true)
        _developerMode = p.getBoolean("developerMode", false)
        _termWordWrap = p.getBoolean("termWordWrap", true)
        _termShowKeysRow = p.getBoolean("termShowKeysRow", true)
    }

    private fun edit(block: android.content.SharedPreferences.Editor.() -> Unit) {
        app?.getSharedPreferences(PREFS, Context.MODE_PRIVATE)?.edit()?.apply(block)?.apply()
    }

}
