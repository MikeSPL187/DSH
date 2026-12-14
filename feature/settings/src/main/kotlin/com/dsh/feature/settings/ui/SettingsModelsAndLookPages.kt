package com.dsh.feature.settings.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringArrayResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dsh.core.designsystem.Dsh
import com.dsh.core.designsystem.DshGlyphs
import com.dsh.core.designsystem.ProtectedTextField
import com.dsh.core.designsystem.kit.*
import com.dsh.core.model.PublicNetGuard
import com.dsh.core.model.runSuspendCatching
import com.dsh.feature.settings.R
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch

@Composable
internal fun ModelsPage(
    ui: SettingsUi,
    a: SettingsActions,
    toast: ToastState,
    onSheet: (String) -> Unit,
    onDeleted: () -> Unit,
    onAddProvider: () -> Unit = {},
) {
    val scope = rememberCoroutineScope()
    val arm = rememberArm()
    FsView {
        StCard {
            Text(stringResource(R.string.st_bal_title, ui.provider), style = small(12.5.sp, 16.sp), color = Dsh.colors.t3)
            Spacer(Modifier.height(4.dp))
            BigWithNote(ui.balance ?: "—", ui.balanceDays?.let { pluralStringResource(R.plurals.st_bal_days, it, it) })
            ui.usageTokens?.let { KvRow(stringResource(R.string.st_usage_tokens_label), it) }
            if (ui.monthSpent != null) {
                Spacer(Modifier.height(14.dp))
                val month = stringArrayResource(R.array.st_month_spent)[java.time.LocalDate.now().monthValue - 1]
                KvRow(month, ui.monthSpent)
                SubNote(stringResource(R.string.st_usage_note))
                if (ui.usageIncomplete) SubNote(stringResource(R.string.st_usage_incomplete))
            }
        }
        GLabel(stringResource(R.string.st_providers))
        Gl {
            row {
                val sub = when {
                    ui.keyLast4 == null -> stringResource(R.string.st_key_none)
                    ui.keyAdded != null -> stringResource(R.string.st_key_dots_added, ui.keyLast4, ui.keyAdded.replace(' ', '\u00A0'))
                    else -> stringResource(R.string.st_key_dots, ui.keyLast4)
                }
                val (v, vc) = when (ui.keyState) {
                    KeyState.Ok -> stringResource(R.string.st_key_ok) to Dsh.colors.ok
                    KeyState.Bad -> stringResource(R.string.st_key_bad) to Dsh.colors.danger
                    KeyState.Offline -> stringResource(R.string.st_key_offline) to Dsh.colors.t3
                    KeyState.Unknown -> stringResource(R.string.st_key_unknown) to Dsh.colors.t3
                    KeyState.None -> stringResource(R.string.st_key_add) to Dsh.colors.accent
                }
                StRow(ui.provider, icon = DshGlyphs.Key, tile = Si.c1, sub = sub, value = v, valueColor = vc, onClick = if (ui.keyState == KeyState.None) ({ onSheet("key") }) else null)
            }
            ui.customProviders.forEach { p -> row { ProviderListRow(p) { onSheet(PROV_SHEET + p.id) } } }
            row { StRow(stringResource(R.string.st_pv_add), icon = DshGlyphs.Plus, tile = Si.c6, sub = stringResource(R.string.st_pv_add_sub), chevron = true, onClick = onAddProvider) }
            row {
                StToggle(
                    title = stringResource(R.string.w6_st_pv_allow_lan),
                    checked = ui.allowLanLocalModels,
                    onChange = a::setAllowLanLocalModels,
                    icon = DshGlyphs.Globe,
                    tile = Si.c7,
                    sub = stringResource(R.string.w6_st_pv_allow_lan_sub),
                )
            }
        }
        GLabel(stringResource(R.string.st_defaults))
        Gl {
            row { StRow(stringResource(R.string.st_model), icon = DshGlyphs.Cpu, tile = Si.c1, value = ui.defaultModel.ifBlank { "—" }, onClick = { onSheet("model") }) }
            row { StRow(stringResource(R.string.st_reasoning), icon = DshGlyphs.Sliders, tile = Si.c2, value = ui.reasoning.ifBlank { "—" }, onClick = { onSheet("model") }) }
            row { StRow(stringResource(R.string.st_for_auto), icon = DshGlyphs.Clock, tile = Si.c7, value = ui.automationModel.ifBlank { "—" }, onClick = { onSheet("automodel") }) }
        }
        GLabel(stringResource(R.string.st_key))
        Gl {
            row { StRow(stringResource(if (ui.keyLast4 != null) R.string.st_key_replace else R.string.st_key_add_full), icon = DshGlyphs.Key, tile = Si.c1, chevron = true, onClick = { onSheet("key") }) }
            row { StRow(stringResource(R.string.st_key_site), icon = DshGlyphs.Globe, tile = Si.c2, chevron = true, onClick = a::manageKeysOnSite) }
            if (ui.keyLast4 != null) row {
                val done = stringResource(R.string.st_key_deleted)
                StRow(
                    stringResource(if (arm.armed) R.string.st_key_delete_arm else R.string.st_key_delete),
                    icon = DshGlyphs.Trash, tile = Si.c5, titleColor = Dsh.colors.danger,
                    onClick = { arm.tap { scope.launch { if (a.deleteKey()) { toast.show(done); onDeleted() } } } },
                )
            }
        }
        SubNote(stringResource(R.string.st_key_note))
    }
}

internal fun isLoopbackOllamaUrl(url: String): Boolean {
    val clean = url.trim().lowercase()
    return clean.startsWith("http://127.0.0.1:") || clean == "http://127.0.0.1" ||
        clean.startsWith("http://localhost:") || clean == "http://localhost"
}

internal fun isAllowedLocalOrLanModelUrl(url: String, allowLan: Boolean): Boolean {
    val clean = url.trim()
    if (isLoopbackOllamaUrl(clean)) return true
    if (!allowLan) return false
    val validated = PublicNetGuard.validateLanOrRemoteHttpUrl(clean, allowLoopback = true, allowLan = true) ?: return false
    val host = runCatching { java.net.URI(validated).host }.getOrNull() ?: return false
    return PublicNetGuard.isExplicitLanIpv4Host(host)
}

/** Лист «Заменить ключ» / «Свой провайдер»: поле скрыто точками, «Показать», «Вставить», проверка у провайдера. */
@Composable
internal fun KeySheet(
    custom: Boolean,
    a: SettingsActions,
    toast: ToastState,
    initialName: String = "",
    initialUrl: String = "https://",
    allowLan: Boolean = false,
    hasExistingKey: Boolean = true,
    close: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val focus = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val clipboard = LocalClipboardManager.current
    var name by rememberSaveable(initialName) { mutableStateOf(initialName) }
    var url by rememberSaveable(initialUrl) { mutableStateOf(initialUrl) }
    var key by remember { mutableStateOf("") }
    var shown by remember { mutableStateOf(false) }
    var state by remember { mutableStateOf<KeyState?>(null) }
    var busy by remember { mutableStateOf(false) }
    var checked by remember { mutableStateOf<Pair<String?, String>?>(null) }
    var committedUrl by rememberSaveable(initialUrl) { mutableStateOf(if (initialUrl != "https://") initialUrl.trim() else "") }
    val isLocalOrLan = custom && isAllowedLocalOrLanModelUrl(url, allowLan)
    LaunchedEffect(url, allowLan, custom) {
        val trimmed = url.trim()
        if (!custom || trimmed == committedUrl || !isAllowedLocalOrLanModelUrl(trimmed, allowLan)) return@LaunchedEffect
        delay(400)
        committedUrl = trimmed
    }
    LaunchedEffect(key, url, committedUrl, allowLan) {
        state = null
        checked = null
        busy = false
        if (key.isBlank() && !isLocalOrLan) return@LaunchedEffect
        if (custom && url.trim() != committedUrl) return@LaunchedEffect
        delay(400)
        busy = true
        val effectiveKey = key.trim().ifEmpty { if (isLocalOrLan) "ollama" else "" }
        val input = (if (custom) committedUrl else null) to effectiveKey
        val result = try {
            runSuspendCatching { a.checkKey(input.first, input.second) }.getOrDefault(KeyState.Offline)
        } finally {
            busy = false
        }
        currentCoroutineContext().ensureActive()
        checked = input
        state = result
    }
    SheetTitle(
        stringResource(
            when {
                custom -> R.string.st_custom
                hasExistingKey -> R.string.st_key_replace
                else -> R.string.st_key_add_full
            },
        ),
    )
    Text(
        stringResource(
            when {
                isLocalOrLan -> R.string.st_local_provider_lead
                custom -> R.string.st_custom_lead
                hasExistingKey -> R.string.st_key_lead
                else -> R.string.st_key_add_lead
            },
        ),
        style = body(14.5.sp, 21.sp),
        color = Dsh.colors.t2,
        modifier = Modifier.padding(start = 4.dp, end = 4.dp, bottom = 14.dp),
    )
    if (custom) {
        Field(name, { name = it }, stringResource(R.string.st_custom_name))
        Spacer(Modifier.height(8.dp))
        Field(url, { url = it }, stringResource(R.string.st_custom_url), keyboard = KeyboardType.Uri, onCommit = { committedUrl = url.trim() })
        Spacer(Modifier.height(8.dp))
    }
    Field(
        key, { key = it },
        stringResource(if (isLocalOrLan) R.string.w6_st_pv_ollama_hint else R.string.st_key_field),
        secret = !shown, keyboard = KeyboardType.Password,
        onCommit = {
            if (custom) committedUrl = url.trim()
            keyboard?.hide()
        },
        trailing = {
            IconBtn(DshGlyphs.Eye, stringResource(if (shown) R.string.st_key_hide else R.string.st_key_show), size = 40.dp, iconSize = 18.dp, tint = Dsh.colors.t3) { shown = !shown }
            KBtn(stringResource(R.string.st_key_paste), {
                if (custom) committedUrl = url.trim()
                focus.clearFocus()
                clipboard.getText()?.text?.trim()?.takeIf { it.isNotEmpty() }?.let { key = it; clipboard.setText(AnnotatedString("")) }
            }, height = 40.dp, radius = 10.dp, fontSize = 13.sp, horizontal = 10.dp, ink = Dsh.colors.accent)
        },
    )
    val (msg, color) = when {
        busy -> stringResource(R.string.st_key_checking) to Dsh.colors.t3
        state == KeyState.Ok -> stringResource(R.string.st_key_works) to Dsh.colors.ok
        state == KeyState.Bad -> stringResource(R.string.st_key_rejected) to Dsh.colors.danger
        state == KeyState.Offline -> stringResource(R.string.st_key_noconn) to Dsh.colors.warn
        else -> stringResource(R.string.st_key_safe) to Dsh.colors.t3
    }
    Row(Modifier.padding(start = 4.dp, end = 4.dp, top = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        if (busy) Spinner(color, 13.dp) else Icon(if (state == KeyState.Ok) DshGlyphs.Check else if (state == KeyState.Bad) DshGlyphs.Alert else DshGlyphs.Lock, null, tint = color, modifier = Modifier.size(15.dp))
        Text(msg, style = small(12.5.sp, 17.sp), color = color)
    }
    fun accepted(): Boolean {
        val urlTrimmed = url.trim()
        val effectiveKey = key.trim().ifEmpty { if (isLocalOrLan) "ollama" else "" }
        val urlValid = !custom || (name.isNotBlank() && committedUrl == urlTrimmed && ((urlTrimmed.startsWith("https://") && urlTrimmed.length > 9) || isAllowedLocalOrLanModelUrl(urlTrimmed, allowLan)))
        val keyValid = isLocalOrLan || (!busy && checked == ((if (custom) urlTrimmed else null) to effectiveKey) &&
            (state == KeyState.Ok || (state == KeyState.Offline && effectiveKey.length >= 16)))
        return !busy && urlValid && keyValid
    }
    val saved = stringResource(R.string.st_key_saved)
    val failed = stringResource(R.string.st_key_save_failed)
    var saving by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().padding(top = 14.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        KBtn(stringResource(R.string.st_cancel), close, Modifier.weight(1f))
        KBtn(
            stringResource(R.string.st_save), {
                focus.clearFocus()
                keyboard?.hide()
                if (saving || !accepted()) return@KBtn
                val savedKey = key.trim().ifEmpty { if (isLocalOrLan) "ollama" else "" }
                val savedUrl = url.trim()
                val savedName = name.trim()
                saving = true
                scope.launch {
                    val ok = try {
                        runSuspendCatching {
                            if (custom) a.addProvider(savedName, savedUrl, savedKey) else a.saveKey(savedKey)
                        }.getOrDefault(false)
                    } finally {
                        saving = false
                    }
                    if (ok) { key = ""; toast.show(saved); close() } else toast.show(failed)
                }
            },
            Modifier.weight(1f), kind = BtnKind.Primary, enabled = accepted() && !saving, busy = saving,
        )
    }
}

/** Лист выбора модели: список моделей и сегменты уровня рассуждения. */
@Composable
internal fun ModelSheet(title: String, models: List<String>, current: String, levels: List<String>, level: Int, onPick: (String, Int) -> Unit) {
    var m by remember(current) { mutableStateOf(current) }
    var r by remember(level) { mutableStateOf(level) }
    SheetTitle(title)
    if (models.isEmpty()) {
        FsEmpty(stringResource(R.string.st_models_empty))
    } else {
        Gl(Modifier.selectableGroup()) { models.forEach { name -> row { Rad(name, null, name == m) { m = name } } } }
    }
    if (levels.isNotEmpty()) {
        GLabel(stringResource(R.string.st_reasoning))
        Segm(levels, r, { r = it })
    }
    KBtn(stringResource(R.string.st_done), { onPick(m, r) }, Modifier.fillMaxWidth().padding(top = 16.dp), kind = BtnKind.Primary, height = 50.dp, radius = 16.dp, enabled = m.isNotBlank())
}

@Composable
internal fun Field(
    value: String,
    onChange: (String) -> Unit,
    placeholder: String,
    secret: Boolean = false,
    keyboard: KeyboardType = KeyboardType.Text,
    trailing: (@Composable () -> Unit)? = null,
    onCommit: (() -> Unit)? = null,
) {
    val c = Dsh.colors
    var focused by remember { mutableStateOf(false) }
    Row(
        Modifier.fillMaxWidth().height(52.dp).clip(RoundedCornerShape(16.dp)).background(c.s2).padding(start = 14.dp, end = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
            if (value.isEmpty()) Text(placeholder, style = body(15.sp), color = c.t3, maxLines = 1, overflow = TextOverflow.Ellipsis)
            ProtectedTextField(
                value, onChange, singleLine = true,
                textStyle = (if (secret || keyboard == KeyboardType.Password) mono(14.sp, FontWeight.Normal) else body(15.sp)).copy(color = c.t1),
                cursorBrush = SolidColor(c.accent),
                secret = secret || keyboard == KeyboardType.Password, revealed = !secret && keyboard == KeyboardType.Password, label = placeholder,
                keyboardOptions = KeyboardOptions(keyboardType = keyboard, autoCorrectEnabled = false, imeAction = if (onCommit != null) ImeAction.Done else ImeAction.Default),
                keyboardActions = KeyboardActions(onDone = { onCommit?.invoke(); defaultKeyboardAction(ImeAction.Done) }),
                modifier = Modifier.fillMaxWidth().semantics { contentDescription = placeholder }.onFocusChanged {
                    if (focused && !it.isFocused) onCommit?.invoke()
                    focused = it.isFocused
                },
            )
        }
        trailing?.invoke()
    }
}

/** Крупное число `.st-card .big` и пояснение `small` в одной строке с переносом, как в прототипе. */
@Composable
internal fun BigWithNote(big: String, note: String?) {
    Text(
        buildAnnotatedString {
            append(big)
            if (note != null) withStyle(body(14.sp).copy(color = Dsh.colors.t3).toSpanStyle()) { append(" " + note.replace(' ', '\u00A0')) }
        },
        style = display(26.sp, 25.sp), color = Dsh.colors.t1,
    )
}

@Composable
internal fun LookPage(ui: SettingsUi, a: SettingsActions, toast: ToastState) {
    val scope = rememberCoroutineScope()
    var size by remember { mutableStateOf(ui.codeSize.toFloat()) }
    LaunchedEffect(ui.codeSize) { size = ui.codeSize.toFloat() }
    var codingView by remember(ui.showCodingView) { mutableStateOf(ui.showCodingView) }
    val modeSaved = stringResource(R.string.w6_st_coding_saved)
    FsView {
        GLabel(stringResource(R.string.st_theme), top = 4.dp)
        Row(Modifier.fillMaxWidth().selectableGroup(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf("light" to R.string.st_theme_light, "dark" to R.string.st_theme_dark, "system" to R.string.st_theme_system).forEach { (k, n) ->
                ThemeCard(k, stringResource(n), ui.theme == k, Modifier.weight(1f)) { a.setTheme(k) }
            }
        }
        GLabel(stringResource(R.string.st_language))
        val langs = listOf("ru" to "Русский", "en" to "English")
        val instant = stringResource(R.string.st_lang_instant)
        StChips(langs.map { it.second }, langs.indexOfFirst { it.first == ui.language }, { i -> a.setLanguage(langs[i].first); if (langs[i].first != ui.language) toast.show(instant) })
        GLabel(stringResource(R.string.st_code_size))
        Gl {
            row {
                Column {
                    Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text("A", style = small(12.sp), color = Dsh.colors.t3)
                        KSlider(size.toInt(), 11..16, { size = it.toFloat() }, { a.setCodeSize(size.toInt()) }, stringResource(R.string.st_code_size), Modifier.weight(1f))
                        Text("A", style = body(18.sp, 22.sp, FontWeight.SemiBold), color = Dsh.colors.t2)
                    }
                    val term = if (Dsh.colors.isDark) Color(0xFF0B0C0F) to Color(0xFFDCDEE6) else Color(0xFFFCFCFE) to Color(0xFF23242E)
                    Text(
                        "kotlin = \"2.0.21\"",
                        style = mono(size.toInt().sp, FontWeight.Normal),
                        color = term.second,
                        modifier = Modifier.padding(start = 14.dp, end = 14.dp, bottom = 12.dp).fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(term.first)
                            .border(1.dp, Dsh.colors.line, RoundedCornerShape(12.dp)).padding(horizontal = 12.dp, vertical = 10.dp),
                    )
                }
            }
        }
        Gl(Modifier.padding(top = 12.dp)) { row { StToggle(stringResource(R.string.st_haptics), ui.haptics, a::setHaptics, DshGlyphs.Phone, Si.c6) } }
        SubNote(stringResource(R.string.st_chat_size_note))
        GLabel(stringResource(R.string.w6_st_coding_group))
        Gl {
            row {
                StToggle(
                    title = stringResource(R.string.w6_st_coding_view),
                    checked = codingView,
                    onChange = { on ->
                        codingView = on
                        scope.launch {
                            val ok = runSuspendCatching { a.setShowCodingView(on) }.getOrDefault(false)
                            if (ok) toast.show(modeSaved) else codingView = ui.showCodingView
                        }
                    },
                    icon = DshGlyphs.Code,
                    tile = Si.c1,
                    sub = stringResource(R.string.w6_st_coding_view_sub),
                )
            }
        }
    }
}

/** Карточка темы `.st-th`: превью 64 с тремя полосками и подпись. */
@Composable
private fun ThemeCard(kind: String, label: String, on: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val c = Dsh.colors
    val border by animateColorAsState(if (on) c.accent else c.line, tween(200), label = "th")
    val shape = RoundedCornerShape(18.dp)
    Column(
        modifier.actionSemantics(label, role = Role.RadioButton, selected = on, action = onClick)
            .then(
                if (on) Modifier.drawBehind {
                    val r = 4.dp.toPx()
                    drawRoundRect(c.accentSoft, topLeft = androidx.compose.ui.geometry.Offset(-r, -r), size = androidx.compose.ui.geometry.Size(size.width + 2 * r, size.height + 2 * r), cornerRadius = androidx.compose.ui.geometry.CornerRadius(22.dp.toPx()))
                } else Modifier,
            )
            .clip(shape).background(c.s1).border(1.5.dp, border, shape)
            .selectable(on, role = Role.RadioButton, onClick = onClick)
            .padding(start = 6.dp, end = 6.dp, top = 10.dp, bottom = 12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        val light = Color(0xFFF6F6F9); val dark = Color(0xFF0E0F12); val lb = Color(0xFFE4E4EC); val db = Color(0xFF282930)
        BoxWithConstraints(Modifier.fillMaxWidth().height(64.dp).clip(RoundedCornerShape(11.dp)).border(1.dp, c.line, RoundedCornerShape(11.dp))) {
            val w = maxWidth
            when (kind) {
                "light" -> Box(Modifier.fillMaxWidth().height(64.dp).background(light))
                "dark" -> Box(Modifier.fillMaxWidth().height(64.dp).background(dark))
                else -> Row(Modifier.fillMaxWidth().height(64.dp)) { Box(Modifier.weight(1f).fillMaxHeight().background(light)); Box(Modifier.weight(1f).fillMaxHeight().background(dark)) }
            }
            val bar1 = if (kind == "dark") db else lb
            val bar2 = if (kind == "light") lb else db
            Box(Modifier.offset(8.dp, 10.dp).width(w * 0.7f - 8.dp).height(7.dp).clip(CircleShape).background(bar1))
            Box(Modifier.offset(8.dp, 24.dp).width(w * 0.55f - 8.dp).height(7.dp).clip(CircleShape).background(bar2))
            Box(Modifier.offset(w * 0.4f, 40.dp).width(w * 0.6f - 8.dp).height(7.dp).clip(CircleShape).background(Color(0xFF5A4CF0)))
        }
        Text(label, style = body(13.5.sp, 17.sp, FontWeight.Medium), color = if (on) c.t1 else c.t2, minLines = 2, maxLines = 2, textAlign = TextAlign.Center, overflow = TextOverflow.Ellipsis)
    }
}
