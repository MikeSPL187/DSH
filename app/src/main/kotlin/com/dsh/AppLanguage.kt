package com.dsh

import android.app.LocaleManager
import android.content.Context
import android.os.Build
import android.os.LocaleList

/**
 * Язык интерфейса: выбирается в «Настройки → Язык»; Host всегда на английском.
 *
 * - `system` — как в системе;
 * - `en` / `ru` — языки приложения (per-app locale); Host получает `en`.
 *   Сохранённый ранее `zh` больше не поддерживается и читается как `system`.
 *
 * Запись — через язык приложения платформы (Android 13+), система пересоздаёт Activity.
 * В Android 8–12 языка приложения нет: раньше переключение там ничего не делало. Теперь
 * язык применяется в [wrap] (attachBaseContext у Application и Activity),
 * а при переключении обновляются ресурсы и пересоздаётся Activity.
 */
object AppLanguage {
    private const val PREFS = "app_locale"
    private const val KEY = "selection"
    /** Хватает, чтобы закрылось меню или лист выбора языка (анимация выхода Compose короче). */
    private const val LEGACY_RECREATE_DELAY_MS = 250L
    private const val KEY_RETURN = "return_to_look_at"
    /** Отметка старше этого — смена языка не пересоздала экран (тот же язык); не открывать Настройки потом. */
    private const val RETURN_WINDOW_MS = 120_000L
    private val SUPPORTED = setOf("system", "en", "ru")

    /**
     * Смена языка в «Настройки → Оформление» пересоздаёт Activity (Android 8–12 — сами, 13+ — система),
     * и навигация терялась: человек оказывался в чате. Перед сменой — отметка, после — [consumeReturnToLook].
     */
    fun markReturnToLook(context: Context) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putLong(KEY_RETURN, System.currentTimeMillis()).apply()
    }

    /** Вернуться ли в «Оформление» после пересоздания; отметка снимается. */
    fun consumeReturnToLook(context: Context, now: Long = System.currentTimeMillis()): Boolean {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val at = prefs.getLong(KEY_RETURN, 0L)
        if (at == 0L) return false
        prefs.edit().remove(KEY_RETURN).apply()
        return now - at in 0..RETURN_WINDOW_MS
    }

    /** Выбор пользователя: `system` / `en` / `ru`. На Android 13+ источник истины — `LocaleManager` (DSH-094). */
    fun selection(context: Context): String {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val manager = context.getSystemService(LocaleManager::class.java)
            if (manager != null) {
                val locales = manager.applicationLocales
                if (locales.isEmpty) return "system"
                val lang = locales[0]?.language?.lowercase(java.util.Locale.ROOT)
                return lang?.takeIf { it in SUPPORTED } ?: "system"
            }
        }
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY, "system")
            ?.takeIf { it in SUPPORTED } ?: "system"
    }

    /**
     * Применить сохранённый выбор при запуске (повторный вызов безопасен).
     * На Android 13+ системный `LocaleManager.applicationLocales` является источником истины —
     * мы синхронизируем кэш настроек с системой, не перезаписывая системный выбор (DSH-094).
     * В Android 8–12 язык уже применён в [wrap]: [applyLegacy] здесь вызвал бы бесконечный цикл.
     */
    fun applySaved(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        val current = selection(context)
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (prefs.getString(KEY, null) != current) {
            prefs.edit().putString(KEY, current).apply()
        }
    }

    /** Применить выбор: язык приложения и сохранение. */
    fun apply(context: Context, selection: String) {
        require(selection in SUPPORTED)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val manager = context.getSystemService(LocaleManager::class.java)
            val targetLocales = if (selection == "system") LocaleList.getEmptyLocaleList() else LocaleList.forLanguageTags(selection)
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().putString(KEY, selection).apply()
            if (manager != null && manager.applicationLocales != targetLocales) {
                manager.applicationLocales = targetLocales
                runCatching { com.dsh.widget.DshQuickWidgetProvider.updateAll(context.applicationContext) }
            }
            return
        }
        if (selection == selection(context)) return
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putString(KEY, selection).apply()
        applyLegacy(context, selection)
        runCatching { com.dsh.widget.DshQuickWidgetProvider.updateAll(context.applicationContext) }
    }

    /** Android 8–12: базовый Context с выбранной локалью (для attachBaseContext). */
    fun wrap(base: Context): Context {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) return base
        val locale = legacyLocale(selection(base)) ?: return base
        java.util.Locale.setDefault(locale)
        // Override only locale: copying the full configuration pins the old font scale,
        // orientation and night mode in this Context across Android configuration changes.
        val config = android.content.res.Configuration().apply {
            fontScale = 0f
            setLocale(locale)
        }
        return base.createConfigurationContext(config)
    }

    private fun legacyLocale(selection: String): java.util.Locale? =
        if (selection == "system") null else java.util.Locale.forLanguageTag(selection)

    /** Keep background/UI error strings localized after device font, rotation or night-mode changes. */
    internal fun refreshLegacyResources(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
            val selected = selection(context)
            java.util.Locale.setDefault(legacyLocale(selected)
                ?: android.content.res.Resources.getSystem().configuration.locales[0])
            applyLegacy(context.applicationContext, selected)
        }
    }

    @Suppress("DEPRECATION")
    private fun applyLegacy(context: Context, selection: String) {
        // Без изменения языка ничего не пересоздаём: recreate() из onCreate зацикливается.
        if (legacyLocale(selection)?.language == context.resources.configuration.locales[0]?.language &&
            selection != "system"
        ) return
        val locale = legacyLocale(selection)
            ?: android.content.res.Resources.getSystem().configuration.locales[0]
        java.util.Locale.setDefault(locale)
        // Строки, которые берутся из applicationContext вне Activity, тоже должны сменить язык.
        val appResources = context.applicationContext.resources
        val config = android.content.res.Configuration(appResources.configuration)
        config.setLocale(locale)
        appResources.updateConfiguration(config, appResources.displayMetrics)
        var current: Context? = context
        while (current is android.content.ContextWrapper && current !is android.app.Activity) {
            current = current.baseContext
        }
        // QA F021: recreate() прямо из нажатия в меню языка пересоздавал Activity, пока окно меню
        // (Popup) ещё открыто: окно «утекало», забирало фокус, и экран переставал отвечать на касания.
        // Сначала меню/лист закрываются (следующий кадр Compose), потом — пересоздание.
        val activity = current as? android.app.Activity ?: return
        activity.window.decorView.postDelayed({
            if (!activity.isFinishing && !activity.isDestroyed) activity.recreate()
        }, LEGACY_RECREATE_DELAY_MS)
    }
}
