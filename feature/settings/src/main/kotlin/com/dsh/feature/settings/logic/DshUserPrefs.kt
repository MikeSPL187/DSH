package com.dsh.feature.settings.logic

import com.dsh.core.designsystem.kit.*
import android.content.Context
import androidx.compose.runtime.getValue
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
    private var _customDirectBaseUrl by mutableStateOf("")
    private var _customDirectModels by mutableStateOf("")

    var codeSize: Int get() = _codeSize; set(v) { _codeSize = v.coerceIn(11, 16); edit { putInt("codeSize", _codeSize) } }
    var haptics: Boolean get() = _haptics; set(v) { _haptics = v; edit { putBoolean("haptics", v) } }
    var biometric: Boolean get() = _biometric; set(v) { _biometric = v; edit { putBoolean("biometric", v) } }
    var notifAsk: Boolean get() = _notifAsk; set(v) { _notifAsk = v; edit { putBoolean("notifAsk", v) } }
    /** `always` / `err` / `never`. */
    var notifAuto: String get() = _notifAuto; set(v) { _notifAuto = v; edit { putString("notifAuto", v) } }
    var ollamaEnabled: Boolean get() = _ollamaEnabled; set(v) { _ollamaEnabled = v; edit { putBoolean("ollamaEnabled", v) } }
    var ollamaBaseUrl: String get() = _ollamaBaseUrl; set(v) { _ollamaBaseUrl = v.ifBlank { "http://127.0.0.1:11434/v1" }; edit { putString("ollamaBaseUrl", _ollamaBaseUrl) } }
    var customDirectBaseUrl: String get() = _customDirectBaseUrl; set(v) { _customDirectBaseUrl = v; edit { putString("customDirectBaseUrl", v) } }
    var customDirectModels: String get() = _customDirectModels; set(v) { _customDirectModels = v; edit { putString("customDirectModels", v) } }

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
        _customDirectBaseUrl = p.getString("customDirectBaseUrl", "").orEmpty()
        _customDirectModels = p.getString("customDirectModels", "").orEmpty()
    }

    private fun edit(block: android.content.SharedPreferences.Editor.() -> Unit) {
        app?.getSharedPreferences(PREFS, Context.MODE_PRIVATE)?.edit()?.apply(block)?.apply()
    }

}
