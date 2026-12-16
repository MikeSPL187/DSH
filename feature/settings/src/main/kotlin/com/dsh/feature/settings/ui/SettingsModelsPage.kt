package com.dsh.feature.settings.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectableGroup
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringArrayResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dsh.core.designsystem.Dsh
import com.dsh.core.designsystem.DshCobaltPanel
import com.dsh.core.designsystem.DshGlyphs
import com.dsh.core.designsystem.DshNote
import com.dsh.core.designsystem.DshNoteKind
import com.dsh.core.designsystem.kit.BtnKind
import com.dsh.core.designsystem.kit.FsEmpty
import com.dsh.core.designsystem.kit.FsView
import com.dsh.core.designsystem.kit.GLabel
import com.dsh.core.designsystem.kit.Gl
import com.dsh.core.designsystem.kit.IconBtn
import com.dsh.core.designsystem.kit.KBtn
import com.dsh.core.designsystem.kit.Rad
import com.dsh.core.designsystem.kit.Segm
import com.dsh.core.designsystem.kit.SheetTitle
import com.dsh.core.designsystem.kit.Spinner
import com.dsh.core.designsystem.kit.StRow
import com.dsh.core.designsystem.kit.StToggle
import com.dsh.core.designsystem.kit.SubNote
import com.dsh.core.designsystem.kit.ToastState
import com.dsh.core.designsystem.kit.rememberArm
import com.dsh.core.model.PublicNetGuard
import com.dsh.core.model.runSuspendCatching
import com.dsh.feature.settings.R
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch

/** Страница «Модели и ключи» (`29-1..29-4`, `50-2`, `61-1..61-4`, `62-3`). */
@Composable
internal fun ModelsPage(
    ui: SettingsUi,
    a: SettingsActions,
    toast: ToastState,
    onSheet: (String) -> Unit,
    onDeleted: () -> Unit,
    onAddProvider: () -> Unit = {},
    onOpenExpenses: () -> Unit = {},
) {
    val scope = rememberCoroutineScope()
    val arm = rememberArm()
    FsView {
        DshCobaltPanel {
            Text(
                text = stringResource(R.string.st_bal_title, ui.provider).uppercase(),
                style = Dsh.type.sectionLabel,
                color = Color.White.copy(alpha = 0.78f),
            )
            Text(
                text = ui.balance ?: "—",
                style = Dsh.type.bigNumber,
                color = Color.White,
            )
            val heroSub = listOfNotNull(
                ui.balanceDays?.let { pluralStringResource(R.plurals.st_bal_days, it, it) },
                ui.monthSpent?.let {
                    val month = stringArrayResource(R.array.st_month_spent)[java.time.LocalDate.now().monthValue - 1]
                    "$month: $it"
                },
                ui.usageTokens?.let { "${stringResource(R.string.st_usage_tokens_label)}: $it" },
            ).joinToString(" · ")
            if (heroSub.isNotEmpty()) {
                Text(
                    text = heroSub,
                    style = Dsh.type.footnote,
                    color = Color.White.copy(alpha = 0.86f),
                )
            }
        }
        Spacer(Modifier.height(6.dp))
        Gl {
            row {
                StRow(
                    title = stringResource(R.string.st_open_expenses),
                    icon = DshGlyphs.Wallet,
                    value = ui.monthSpent ?: ui.today,
                    chevron = true,
                    onClick = onOpenExpenses,
                )
            }
        }
        if (ui.monthSpent != null) {
            SubNote(stringResource(R.string.st_usage_note))
            if (ui.usageIncomplete) SubNote(stringResource(R.string.st_usage_incomplete))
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
                    KeyState.Offline -> stringResource(R.string.st_key_offline) to Dsh.colors.muted
                    KeyState.Unknown -> stringResource(R.string.st_key_unknown) to Dsh.colors.muted
                    KeyState.None -> stringResource(R.string.st_key_add) to Dsh.colors.accent
                }
                StRow(
                    title = ui.provider,
                    icon = DshGlyphs.Key,
                    sub = sub,
                    value = v,
                    valueColor = vc,
                    onClick = if (ui.keyState == KeyState.None) ({ onSheet("key") }) else null,
                )
            }
            ui.customProviders.forEach { p -> row { ProviderListRow(p) { onSheet(PROV_SHEET + p.id) } } }
            row {
                StRow(
                    title = stringResource(R.string.st_pv_add),
                    icon = DshGlyphs.Plus,
                    sub = stringResource(R.string.st_pv_add_sub),
                    chevron = true,
                    onClick = onAddProvider,
                )
            }
            row {
                StToggle(
                    title = stringResource(R.string.w6_st_pv_allow_lan),
                    checked = ui.allowLanLocalModels,
                    onChange = a::setAllowLanLocalModels,
                    icon = DshGlyphs.Globe,
                    sub = stringResource(R.string.w6_st_pv_allow_lan_sub),
                )
            }
        }

        GLabel(stringResource(R.string.st_defaults))
        Gl {
            row {
                StRow(
                    title = stringResource(R.string.st_model),
                    icon = DshGlyphs.Cpu,
                    value = ui.defaultModel.ifBlank { "—" },
                    chevron = true,
                    onClick = { onSheet("model") },
                )
            }
            row {
                StRow(
                    title = stringResource(R.string.st_reasoning),
                    icon = DshGlyphs.Sliders,
                    value = ui.reasoning.ifBlank { "—" },
                    chevron = true,
                    onClick = { onSheet("model") },
                )
            }
            row {
                StRow(
                    title = stringResource(R.string.st_for_auto),
                    icon = DshGlyphs.Clock,
                    value = ui.automationModel.ifBlank { "—" },
                    chevron = true,
                    onClick = { onSheet("automodel") },
                )
            }
        }

        GLabel(stringResource(R.string.st_key))
        Gl {
            row {
                StRow(
                    title = stringResource(if (ui.keyLast4 != null) R.string.st_key_replace else R.string.st_key_add_full),
                    icon = DshGlyphs.Key,
                    chevron = true,
                    onClick = { onSheet("key") },
                )
            }
            row {
                StRow(
                    title = stringResource(R.string.st_key_site),
                    icon = DshGlyphs.Globe,
                    chevron = true,
                    onClick = a::manageKeysOnSite,
                )
            }
            if (ui.keyLast4 != null) row {
                val done = stringResource(R.string.st_key_deleted)
                StRow(
                    title = stringResource(if (arm.armed) R.string.st_key_delete_arm else R.string.st_key_delete),
                    icon = DshGlyphs.Trash,
                    titleColor = Dsh.colors.danger,
                    onClick = { arm.tap { scope.launch { if (a.deleteKey()) { toast.show(done); onDeleted() } } } },
                )
            }
        }
        Spacer(Modifier.height(10.dp))
        DshNote(text = stringResource(R.string.st_key_note), kind = DshNoteKind.Neutral, icon = DshGlyphs.Lock)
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
        text = stringResource(
            when {
                isLocalOrLan -> R.string.st_local_provider_lead
                custom -> R.string.st_custom_lead
                hasExistingKey -> R.string.st_key_lead
                else -> R.string.st_key_add_lead
            },
        ),
        style = Dsh.type.callout,
        color = Dsh.colors.soft,
        modifier = Modifier.padding(start = 2.dp, end = 2.dp, bottom = 14.dp),
    )
    if (custom) {
        Field(name, { name = it }, stringResource(R.string.st_custom_name))
        Spacer(Modifier.height(8.dp))
        Field(url, { url = it }, stringResource(R.string.st_custom_url), keyboard = KeyboardType.Uri, onCommit = { committedUrl = url.trim() })
        Spacer(Modifier.height(8.dp))
    }
    Field(
        key,
        { key = it },
        stringResource(if (isLocalOrLan) R.string.w6_st_pv_ollama_hint else R.string.st_key_field),
        secret = !shown,
        keyboard = KeyboardType.Password,
        onCommit = {
            if (custom) committedUrl = url.trim()
            keyboard?.hide()
        },
        trailing = {
            IconBtn(
                icon = if (shown) DshGlyphs.EyeOff else DshGlyphs.Eye,
                description = stringResource(if (shown) R.string.st_key_hide else R.string.st_key_show),
                size = 40.dp,
                iconSize = 18.dp,
                tint = Dsh.colors.muted,
            ) { shown = !shown }
            KBtn(
                text = stringResource(R.string.st_key_paste),
                onClick = {
                    if (custom) committedUrl = url.trim()
                    focus.clearFocus()
                    clipboard.getText()?.text?.trim()?.takeIf { it.isNotEmpty() }?.let {
                        key = it
                        clipboard.setText(AnnotatedString(""))
                    }
                },
                height = 40.dp,
                radius = 10.dp,
                fontSize = 13.sp,
                horizontal = 10.dp,
                ink = Dsh.colors.accent,
            )
        },
    )
    val (msg, color) = when {
        busy -> stringResource(R.string.st_key_checking) to Dsh.colors.muted
        state == KeyState.Ok -> stringResource(R.string.st_key_works) to Dsh.colors.ok
        state == KeyState.Bad -> stringResource(R.string.st_key_rejected) to Dsh.colors.danger
        state == KeyState.Offline -> stringResource(R.string.st_key_noconn) to Dsh.colors.warn
        else -> stringResource(R.string.st_key_safe) to Dsh.colors.muted
    }
    Row(
        Modifier.padding(start = 2.dp, end = 2.dp, top = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        if (busy) {
            Spinner(color, 13.dp)
        } else {
            Icon(
                imageVector = if (state == KeyState.Ok) DshGlyphs.Check else if (state == KeyState.Bad) DshGlyphs.Alert else DshGlyphs.Lock,
                contentDescription = null,
                tint = color,
                modifier = Modifier.size(15.dp),
            )
        }
        Text(msg, style = Dsh.type.footnote, color = color)
    }

    val urlTrimmed = url.trim()
    val effectiveKey = key.trim().ifEmpty { if (isLocalOrLan) "ollama" else "" }
    val urlValid = !custom || (name.isNotBlank() && committedUrl == urlTrimmed && ((urlTrimmed.startsWith("https://") && urlTrimmed.length > 9) || isAllowedLocalOrLanModelUrl(urlTrimmed, allowLan)))
    val keyValid = isLocalOrLan || (!busy && checked == ((if (custom) urlTrimmed else null) to effectiveKey) &&
        (state == KeyState.Ok || (state == KeyState.Offline && effectiveKey.length >= 16)))
    val canSave = !busy && urlValid && keyValid

    val saved = stringResource(R.string.st_key_saved)
    val failed = stringResource(R.string.st_key_save_failed)
    var saving by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().padding(top = 14.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        KBtn(stringResource(R.string.st_cancel), close, Modifier.weight(1f))
        KBtn(
            text = stringResource(R.string.st_save),
            onClick = {
                focus.clearFocus()
                keyboard?.hide()
                if (saving || !canSave) return@KBtn
                val savedKey = effectiveKey
                val savedUrl = urlTrimmed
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
            modifier = Modifier.weight(1f),
            kind = BtnKind.Primary,
            enabled = canSave && !saving,
            busy = saving,
        )
    }
}

/** Лист выбора модели: список моделей и сегменты уровня рассуждения. */
@Composable
internal fun ModelSheet(
    title: String,
    models: List<String>,
    current: String,
    levels: List<String>,
    level: Int,
    onPick: (String, Int) -> Unit,
) {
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
    KBtn(
        text = stringResource(R.string.st_done),
        onClick = { onPick(m, r) },
        modifier = Modifier.fillMaxWidth().padding(top = 16.dp),
        kind = BtnKind.Primary,
        enabled = m.isNotBlank(),
    )
}
