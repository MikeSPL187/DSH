package com.dsh.feature.settings.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dsh.core.designsystem.Dsh
import com.dsh.core.designsystem.DshFonts
import com.dsh.core.designsystem.DshGlyphs
import com.dsh.core.designsystem.DshHeadlessModal
import com.dsh.core.designsystem.kit.BtnKind
import com.dsh.core.designsystem.kit.FsView
import com.dsh.core.designsystem.kit.GLabel
import com.dsh.core.designsystem.kit.Gl
import com.dsh.core.designsystem.kit.KBtn
import com.dsh.core.designsystem.kit.SheetTitle
import com.dsh.core.designsystem.kit.Si
import com.dsh.core.designsystem.kit.Spinner
import com.dsh.core.designsystem.kit.StRow
import com.dsh.core.designsystem.kit.StToggle
import com.dsh.core.designsystem.kit.ToastState
import com.dsh.core.designsystem.kit.body
import com.dsh.core.designsystem.kit.rememberToast
import com.dsh.core.designsystem.kit.small
import com.dsh.feature.settings.R
import com.dsh.feature.settings.logic.ApiKeyVault
import com.dsh.feature.settings.logic.ProviderCatalog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Провайдеры моделей по API-ключу (Claude, OpenAI, Gemini, OpenRouter): выбор, ключ с проверкой у провайдера,
 * лист подключённого — «Заменить ключ» и «Удалить ключ». Вход по подписке не предлагается нигде: он запрещён
 * правилами провайдеров в сторонних приложениях ([ProviderCatalog]).
 */

/** Цвет плитки и описание провайдера каталога (`PCAT` прототипа). */
private fun tileOf(id: String): Color = when (id) {
    "anthropic", "exa" -> Si.c2
    "openai", "tavily" -> Si.c4
    "google" -> Si.c3
    "openrouter", "perplexity" -> Si.c7
    else -> Si.c6
}

@Composable
private fun descOf(id: String): String = stringResource(
    when (id) {
        "anthropic" -> R.string.st_pv_desc_anthropic
        "openai" -> R.string.st_pv_desc_openai
        "google" -> R.string.st_pv_desc_google
        else -> R.string.st_pv_desc_openrouter
    },
)

@Composable
private fun leadOf(id: String): String = stringResource(
    when (id) {
        "anthropic" -> R.string.st_pv_lead_anthropic
        "openai" -> R.string.st_pv_lead_openai
        "google" -> R.string.st_pv_lead_google
        else -> R.string.st_pv_lead_openrouter
    },
)

/** Почему не подходит токен подписки — по провайдеру. */
@Composable
private fun subscriptionWhy(id: String): String = stringResource(
    when (id) {
        "anthropic" -> R.string.st_pv_sub_anthropic
        "openai" -> R.string.st_pv_sub_openai
        "google" -> R.string.st_pv_sub_google
        else -> R.string.st_pv_sub_other
    },
)

/** `.si.pv-l`: буква бренда в цветной плитке 30 dp — крупная и жирная (контраст 3:1 для крупного текста). */
@Composable
internal fun ProviderTile(name: String, id: String) {
    Box(Modifier.size(30.dp).clip(RoundedCornerShape(9.dp)).background(tileOf(id)), contentAlignment = Alignment.Center) {
        Text(name.take(1), style = androidx.compose.ui.text.TextStyle(fontFamily = DshFonts.display, fontWeight = FontWeight.Bold, fontSize = 19.sp), color = Color.White)
    }
}

internal fun isCustomProviderId(id: String): Boolean =
    id.startsWith("custom-") || ProviderCatalog.spec(id) == null

internal fun isCatalogProviderRow(row: ProviderRow): Boolean =
    row.catalog && !row.id.startsWith("custom-") && ProviderCatalog.spec(row.id) != null

internal data class SearchKeyPreset(
    val id: String,
    val name: String,
    val vaultRef: String,
    val site: String,
    val placeholder: String,
    val tileColor: Color,
    val subRes: Int,
)

internal val Wave6SearchKeyPresets = listOf(
    SearchKeyPreset("perplexity", "Perplexity", "PERPLEXITY_API_KEY", "perplexity.ai/settings/api", "pplx-…", Si.c7, R.string.w6_st_pv_perplexity_sub),
    SearchKeyPreset("exa", "Exa", "EXA_API_KEY", "dashboard.exa.ai/api-keys", "exa-…", Si.c2, R.string.w6_st_pv_exa_sub),
    SearchKeyPreset("tavily", "Tavily", "TAVILY_API_KEY", "app.tavily.com/home", "tvly-…", Si.c4, R.string.w6_st_pv_tavily_sub),
)

/** «Добавить провайдера» (`provadd`): модели по API-ключу, локальные Ollama / LM Studio, LAN-режим, ключи поиска и свой адрес. */
@Composable
internal fun ProviderAddPage(
    ui: SettingsUi,
    onPick: (String) -> Unit,
    onCustom: () -> Unit,
    onOllama: () -> Unit = {},
    onLmStudio: () -> Unit = {},
    onToggleAllowLan: (Boolean) -> Unit = {},
    toast: ToastState = rememberToast(),
) {
    val c = Dsh.colors
    var searchKeyDialog by remember { mutableStateOf<SearchKeyPreset?>(null) }
    var searchKeyLast4 by remember { mutableStateOf<Map<String, String?>>(emptyMap()) }
    var refreshTick by remember { mutableStateOf(0) }
    LaunchedEffect(refreshTick) {
        searchKeyLast4 = withContext(Dispatchers.IO) {
            Wave6SearchKeyPresets.associate { it.id to ApiKeyVault.last4(it.vaultRef) }
        }
    }
    val activePreset = searchKeyDialog
    if (activePreset != null) {
        DshHeadlessModal(onDismiss = { searchKeyDialog = null }) {
            SearchProviderKeySheet(
                preset = activePreset,
                existingLast4 = searchKeyLast4[activePreset.id],
                toast = toast,
                onChanged = { refreshTick++; searchKeyDialog = null },
                onDismiss = { searchKeyDialog = null },
            )
        }
    }
    FsView {
        Gl {
            ProviderCatalog.all.forEach { spec ->
                row {
                    val on = ui.customProviders.any { it.id == spec.id && isCatalogProviderRow(it) }
                    StRow(
                        spec.name, sub = descOf(spec.id), leading = { ProviderTile(spec.name, spec.id) },
                        value = if (on) stringResource(R.string.st_pv_connected) else null, chevron = true, onClick = { onPick(spec.id) },
                    )
                }
            }
            row {
                StRow(
                    stringResource(R.string.w6_st_pv_ollama),
                    icon = DshGlyphs.Server,
                    tile = Si.c3,
                    sub = stringResource(R.string.w6_st_pv_ollama_sub),
                    chevron = true,
                    onClick = onOllama,
                )
            }
            row {
                StRow(
                    stringResource(R.string.w6_st_pv_lmstudio),
                    icon = DshGlyphs.Server,
                    tile = Si.c2,
                    sub = stringResource(R.string.w6_st_pv_lmstudio_sub),
                    chevron = true,
                    onClick = onLmStudio,
                )
            }
            row {
                StToggle(
                    title = stringResource(R.string.w6_st_pv_allow_lan),
                    checked = ui.allowLanLocalModels,
                    onChange = onToggleAllowLan,
                    icon = DshGlyphs.Globe,
                    tile = Si.c7,
                    sub = stringResource(R.string.w6_st_pv_allow_lan_sub),
                )
            }
            row { StRow(stringResource(R.string.st_custom), icon = DshGlyphs.Server, tile = Si.c6, sub = stringResource(R.string.st_pv_custom_sub), chevron = true, onClick = onCustom) }
        }
        GLabel(stringResource(R.string.w6_st_pv_search_group))
        Gl {
            Wave6SearchKeyPresets.forEach { preset ->
                row {
                    val last4 = searchKeyLast4[preset.id]
                    StRow(
                        title = preset.name,
                        sub = stringResource(preset.subRes),
                        leading = { ProviderTile(preset.name, preset.id) },
                        value = if (last4 != null) stringResource(R.string.w6_st_pv_key_set, last4) else stringResource(R.string.w6_st_pv_key_unset),
                        valueColor = if (last4 != null) c.ok else c.t3,
                        chevron = true,
                        onClick = { searchKeyDialog = preset },
                    )
                }
            }
        }
        // `.pv-safe`
        Row(
            Modifier.padding(top = 14.dp).fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(c.s1).border(1.dp, c.line, RoundedCornerShape(18.dp)).padding(14.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Icon(DshGlyphs.Shield, null, tint = c.ok, modifier = Modifier.padding(top = 1.dp).size(18.dp))
            Column {
                Text(stringResource(R.string.st_pv_safe_title), style = body(14.sp, 20.sp, FontWeight.SemiBold), color = c.t1)
                Text(stringResource(R.string.st_pv_safe_body), style = small(13.sp, 19.5.sp), color = c.t2, modifier = Modifier.padding(top = 2.dp))
            }
        }
    }
}

@Composable
private fun ColumnScope.SearchProviderKeySheet(
    preset: SearchKeyPreset,
    existingLast4: String?,
    toast: ToastState,
    onChanged: () -> Unit,
    onDismiss: () -> Unit,
) {
    val c = Dsh.colors
    val scope = rememberCoroutineScope()
    val clipboard = LocalClipboardManager.current
    var key by remember(preset.id) { mutableStateOf("") }
    var shown by remember(preset.id) { mutableStateOf(false) }
    var activeAction by remember(preset.id) { mutableStateOf<String?>(null) }
    var armedDelete by remember(preset.id) { mutableStateOf(false) }
    var saveError by remember(preset.id) { mutableStateOf<String?>(null) }
    val busy = activeAction != null
    val trimmed = key.trim()
    val isSubscription = ProviderCatalog.isSubscriptionToken(trimmed)
    val savedToast = stringResource(R.string.st_key_saved)
    val saveFailedToast = stringResource(R.string.w6_st_pv_search_save_failed)
    val removedToast = stringResource(R.string.st_pv_removed, preset.name)
    SheetTitle(preset.name)
    Text(
        stringResource(R.string.w6_st_pv_search_lead),
        style = body(14.sp, 20.sp),
        color = c.t2,
        modifier = Modifier.padding(start = 4.dp, end = 4.dp, bottom = 12.dp),
    )
    ObField(
        stringResource(R.string.st_key_field),
        key,
        { key = it; saveError = null },
        preset.placeholder,
        mono = true,
        icon = DshGlyphs.Key,
        secret = !shown,
        keyboard = KeyboardType.Password,
        verdict = if (isSubscription || saveError != null) false else null,
    ) {
        val label = stringResource(if (shown) R.string.st_key_hide else R.string.st_key_show)
        Box(
            Modifier.size(40.dp).clip(RoundedCornerShape(12.dp)).clickable(role = Role.Button) { shown = !shown }.semantics { contentDescription = label },
            contentAlignment = Alignment.Center,
        ) { Icon(DshGlyphs.Eye, null, tint = if (shown) c.accent else c.t3, modifier = Modifier.size(18.dp)) }
        KBtn(
            stringResource(R.string.st_key_paste),
            { clipboard.getText()?.text?.trim()?.takeIf { it.isNotEmpty() }?.let { key = it; saveError = null; clipboard.setText(AnnotatedString("")) } },
            height = 40.dp, radius = 12.dp, fontSize = 14.sp, horizontal = 12.dp, ink = c.accent,
        )
    }
    val inlineError = when {
        isSubscription -> stringResource(R.string.st_pv_sub_other)
        saveError != null -> saveError
        else -> null
    }
    if (inlineError != null) {
        Row(
            Modifier.padding(start = 4.dp, end = 4.dp, top = 8.dp).semantics { liveRegion = LiveRegionMode.Assertive },
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.Top,
        ) {
            Icon(DshGlyphs.Alert, null, tint = c.danger, modifier = Modifier.padding(top = 2.dp).size(15.dp))
            Text(inlineError, style = small(12.5.sp, 18.sp), color = c.danger)
        }
    }
    Text(preset.site, style = small(12.5.sp, 17.sp), color = c.t3, modifier = Modifier.padding(start = 4.dp, top = 8.dp))
    val leftLabel = if (existingLast4 != null) {
        stringResource(if (armedDelete) R.string.st_pv_delete_confirm else R.string.st_pv_delete)
    } else {
        stringResource(R.string.st_cancel)
    }
    val saveLabel = stringResource(R.string.st_save)
    AdaptiveButtonPair(
        firstLabel = leftLabel,
        secondLabel = saveLabel,
        modifier = Modifier.padding(top = 14.dp),
        firstWeight = 1f,
        secondWeight = 1.2f,
        fontSize = 15.sp,
        horizontalPadding = 10.dp,
        first = { mod ->
            if (existingLast4 != null) {
                KBtn(
                    leftLabel,
                    {
                        if (busy) return@KBtn
                        if (!armedDelete) { armedDelete = true; return@KBtn }
                        activeAction = "delete"
                        scope.launch {
                            try {
                                withContext(Dispatchers.IO) { ApiKeyVault.delete(preset.vaultRef) }
                            } finally {
                                activeAction = null
                                armedDelete = false
                            }
                            toast.show(removedToast)
                            onChanged()
                        }
                    },
                    mod, kind = BtnKind.Ghost, ink = c.danger, height = 48.dp, radius = 14.dp, fontSize = 15.sp, horizontal = 10.dp,
                    enabled = !busy, busy = activeAction == "delete",
                )
            } else {
                KBtn(leftLabel, onDismiss, mod, height = 48.dp, radius = 14.dp, fontSize = 15.sp, horizontal = 10.dp, enabled = !busy)
            }
        },
        second = { mod ->
            KBtn(
                saveLabel,
                {
                    if (busy || trimmed.isBlank() || isSubscription) return@KBtn
                    activeAction = "save"
                    saveError = null
                    scope.launch {
                        val ok = try {
                            withContext(Dispatchers.IO) { ApiKeyVault.save(preset.vaultRef, trimmed) }
                        } finally {
                            activeAction = null
                        }
                        if (ok) {
                            key = ""
                            toast.show(savedToast)
                            onChanged()
                        } else {
                            saveError = saveFailedToast
                            toast.show(saveFailedToast)
                        }
                    }
                },
                mod, kind = BtnKind.Primary, height = 48.dp, radius = 14.dp, fontSize = 15.sp, horizontal = 10.dp,
                enabled = trimmed.isNotBlank() && !isSubscription && !busy, busy = activeAction == "save",
            )
        },
    )
}

/**
 * Ключ провайдера (`provkey`): лид, поле с точками, «Показать» и «Вставить» (буфер после вставки очищается),
 * проверка у провайдера с паузой 400 мс, токен подписки — сразу отказ с объяснением; «Где взять ключ»; «Подключить».
 */
@Composable
internal fun ProviderKeyPage(id: String, a: SettingsActions, toast: ToastState, initialKey: String = "", onDone: () -> Unit) {
    val c = Dsh.colors
    val spec = ProviderCatalog.spec(id) ?: return
    val scope = rememberCoroutineScope()
    val clipboard = LocalClipboardManager.current
    // Ключ не сохраняется в состоянии экрана: он не должен попасть в сохранённое состояние активности.
    var key by remember(id) { mutableStateOf(initialKey) }
    var shown by remember(id) { mutableStateOf(false) }
    var state by remember(id) { mutableStateOf<KeyState?>(null) }
    var models by remember(id) { mutableStateOf<Int?>(null) }
    var busy by remember(id) { mutableStateOf(false) }
    var saving by remember(id) { mutableStateOf(false) }
    val trimmedKey = key.trim()
    val issue = ProviderCatalog.issue(id, trimmedKey)
    LaunchedEffect(key) {
        busy = false
        state = null; models = null
        val candidate = key.trim()
        if (candidate.isBlank() || ProviderCatalog.issue(id, candidate) != null) return@LaunchedEffect
        kotlinx.coroutines.delay(400)
        busy = true
        try {
            val (s, n) = a.checkProviderKey(id, candidate)
            state = s; models = n
        } finally {
            busy = false
        }
    }
    val connected = stringResource(R.string.st_pv_added, spec.name)
    val failed = stringResource(R.string.st_pv_add_failed)
    FsView {
        Text(leadOf(id), style = body(14.5.sp, 21.75.sp), color = c.t2, modifier = Modifier.padding(start = 4.dp, end = 4.dp, top = 2.dp, bottom = 16.dp))
        ObField(
            stringResource(R.string.st_key_field), key, { key = it }, spec.placeholder, mono = true, icon = DshGlyphs.Key, secret = !shown,
            keyboard = KeyboardType.Password,
            verdict = when { issue != null || state == KeyState.Bad -> false; state == KeyState.Ok -> true; else -> null },
        ) {
            val label = stringResource(if (shown) R.string.st_key_hide else R.string.st_key_show)
            Box(
                Modifier.size(40.dp).clip(RoundedCornerShape(12.dp)).clickable(role = Role.Button) { shown = !shown }.semantics { contentDescription = label },
                contentAlignment = Alignment.Center,
            ) { Icon(DshGlyphs.Eye, null, tint = if (shown) c.accent else c.t3, modifier = Modifier.size(18.dp)) }
            KBtn(stringResource(R.string.st_key_paste), {
                clipboard.getText()?.text?.trim()?.takeIf { it.isNotEmpty() }?.let { key = it; clipboard.setText(AnnotatedString("")) }
            }, height = 40.dp, radius = 12.dp, fontSize = 14.sp, horizontal = 14.dp, ink = c.accent)
        }
        // `#pvState`: состояние ключа; ошибка формата и токен подписки — до обращения к провайдеру.
        val (msg, color) = when {
            issue == ProviderCatalog.Issue.SUBSCRIPTION -> subscriptionWhy(id) to c.danger
            issue == ProviderCatalog.Issue.FORMAT -> stringResource(R.string.st_pv_format, spec.name, spec.keyPrefixes.firstOrNull().orEmpty()) to c.danger
            busy -> stringResource(R.string.st_pv_checking, spec.by) to c.t3
            state == KeyState.Ok -> (models?.let { pluralStringResource(R.plurals.st_pv_works, it, it) } ?: stringResource(R.string.st_key_works)) to c.ok
            state == KeyState.Bad -> stringResource(R.string.st_key_rejected) to c.danger
            state == KeyState.Offline -> stringResource(R.string.st_key_noconn) to c.warn
            else -> stringResource(R.string.st_pv_safe_store) to c.t3
        }
        Row(
            Modifier.padding(start = 2.dp, end = 2.dp, top = 10.dp).semantics { liveRegion = LiveRegionMode.Polite },
            horizontalArrangement = Arrangement.spacedBy(7.dp),
        ) {
            Box(Modifier.padding(top = 2.dp)) {
                if (busy) Spinner(color, 13.dp)
                else Icon(
                    when { color == c.danger -> DshGlyphs.Alert; state == KeyState.Ok -> DshGlyphs.Check; else -> DshGlyphs.Lock },
                    null, tint = color, modifier = Modifier.size(15.dp),
                )
            }
            Text(msg, style = small(13.sp, 18.85.sp), color = color)
        }
        val allowOfflineSave = state == KeyState.Offline && issue == null && trimmedKey.isNotEmpty()
        if (allowOfflineSave) {
            Row(
                Modifier
                    .padding(top = 12.dp)
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(c.warnSoft)
                    .padding(horizontal = 12.dp, vertical = 10.dp)
                    .semantics { liveRegion = LiveRegionMode.Polite },
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.Top,
            ) {
                Icon(DshGlyphs.Alert, null, tint = c.warn, modifier = Modifier.padding(top = 2.dp).size(16.dp))
                Text(
                    stringResource(R.string.w6_st_pv_offline_warn, spec.name),
                    style = small(12.5.sp, 18.sp),
                    color = c.warn,
                )
            }
        }
        Gl(Modifier.padding(top = 16.dp)) {
            row { StRow(stringResource(R.string.st_pv_where), icon = DshGlyphs.Link, tile = Si.c6, sub = spec.site, chevron = true, onClick = { a.openProviderSite(id) }) }
        }
        KBtn(
            stringResource(R.string.st_pv_connect), {
                val candidate = key.trim()
                if (candidate.isBlank() || ProviderCatalog.issue(id, candidate) != null) return@KBtn
                saving = true
                scope.launch {
                    val ok = try {
                        a.addCatalogProvider(id, candidate)
                    } finally {
                        saving = false
                    }
                    if (ok) { key = ""; toast.show(connected); onDone() } else toast.show(failed)
                }
            },
            Modifier.padding(top = 16.dp).fillMaxWidth(), kind = BtnKind.Primary, height = 52.dp, radius = 16.dp, fontSize = 16.sp,
            enabled = issue == null && trimmedKey.isNotEmpty() && (state == KeyState.Ok || state == KeyState.Offline) && !busy && !saving, busy = saving,
        )
    }
}

/** Лист подключённого провайдера (`#sheet-prov`): ключ «••••» и 4 символа, модели, оплата; «Удалить ключ» — со второго нажатия. */
@Composable
internal fun ColumnScope.ProviderSheet(row: ProviderRow, a: SettingsActions, toast: ToastState, onReplace: (() -> Unit)?, close: () -> Unit) {
    val c = Dsh.colors
    val scope = rememberCoroutineScope()
    var armed by remember(row.id) { mutableStateOf(false) }
    var busy by remember(row.id) { mutableStateOf(false) }
    val spec = if (isCustomProviderId(row.id)) null else ProviderCatalog.spec(row.id)
    val isCatalog = spec != null
    val isKeylessCustom = !isCatalog && row.last4 == null
    val removed = stringResource(if (isKeylessCustom) R.string.st_pv_provider_removed else R.string.st_pv_removed, row.name)
    val failed = stringResource(R.string.st_pv_remove_failed)
    SheetTitle(row.name)
    Column(Modifier.padding(bottom = 12.dp).fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(c.s2).padding(horizontal = 14.dp, vertical = 2.dp)) {
        KvRow(stringResource(R.string.st_pv_key), row.last4?.let { "••••$it" } ?: stringResource(R.string.st_key_none))
        row.models?.let { Line(); KvRow(stringResource(R.string.st_pv_models), "$it") }
        Line()
        KvRow(stringResource(if (isCatalog) R.string.st_pv_billing else R.string.st_pv_address), spec?.site ?: row.sub)
    }
    val deleteLabel = stringResource(
        when {
            armed -> R.string.st_pv_delete_confirm
            isKeylessCustom -> R.string.st_pv_remove_provider
            else -> R.string.st_pv_delete
        },
    )
    val secondaryLabel = stringResource(if (onReplace != null) R.string.st_pv_replace else R.string.st_done)
    AdaptiveButtonPair(
        firstLabel = deleteLabel,
        secondLabel = secondaryLabel,
        firstWeight = 1f,
        secondWeight = 1.2f,
        fontSize = 15.sp,
        horizontalPadding = 10.dp,
        first = { mod ->
            KBtn(
                deleteLabel,
                {
                    if (!armed) { armed = true; return@KBtn }
                    busy = true
                    scope.launch {
                        val ok = try {
                            a.removeProvider(row.id)
                        } finally {
                            busy = false
                        }
                        if (ok) { close(); toast.show(removed) } else toast.show(failed)
                    }
                },
                mod, kind = BtnKind.Ghost, ink = c.danger, height = 52.dp, radius = 16.dp, fontSize = 15.sp, horizontal = 10.dp, enabled = !busy, busy = busy,
            )
        },
        second = { mod ->
            KBtn(
                secondaryLabel,
                onReplace ?: close,
                mod, kind = BtnKind.Primary, height = 52.dp, radius = 16.dp, fontSize = 15.sp, horizontal = 10.dp, enabled = !busy,
            )
        },
    )
}

/** Строка подключённого провайдера на «Моделях и ключах». */
@Composable
internal fun ProviderListRow(p: ProviderRow, onClick: () -> Unit) {
    val c = Dsh.colors
    val isCatalog = isCatalogProviderRow(p)
    val sub = buildString {
        append(p.last4?.let { stringResource(R.string.st_pv_key_dots, it) } ?: p.sub)
        p.models?.let { append(" · "); append(pluralStringResource(R.plurals.st_pv_models_n, it, it)) }
    }
    StRow(
        p.name, sub = sub,
        leading = if (isCatalog) ({ ProviderTile(p.name, p.id) }) else null, icon = if (isCatalog) null else DshGlyphs.Server, tile = Si.c2,
        value = when (p.ok) { true -> stringResource(R.string.st_key_ok); false -> stringResource(R.string.st_key_bad); null -> null },
        valueColor = if (p.ok == false) c.danger else c.ok, chevron = true, onClick = onClick,
    )
}
