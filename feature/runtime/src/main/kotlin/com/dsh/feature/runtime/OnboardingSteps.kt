package com.dsh.feature.runtime

import android.os.StatFs
import android.text.format.Formatter
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dsh.core.designsystem.Dsh
import com.dsh.core.designsystem.DshCobaltPanel
import com.dsh.core.designsystem.DshFlatRows
import com.dsh.core.designsystem.DshFonts
import com.dsh.core.designsystem.DshGlyphs
import com.dsh.core.designsystem.DshHeroHeading
import com.dsh.core.designsystem.DshIconButton
import com.dsh.core.designsystem.DshMotion
import com.dsh.core.designsystem.DshNote
import com.dsh.core.designsystem.DshNoteKind
import com.dsh.core.designsystem.DshRibbonArt
import com.dsh.core.designsystem.DshRow2
import com.dsh.core.designsystem.DshScreenTitle
import com.dsh.core.designsystem.DshSpace
import com.dsh.core.designsystem.ProtectedTextField
import com.dsh.core.designsystem.rememberAnimationsReduced
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private const val OPENAI_BASE_URL = "https://api.openai.com/v1"
private const val ANTHROPIC_BASE_URL = "https://api.anthropic.com/v1"

private enum class ModelChoiceKind { DEEPSEEK, OPENAI, ANTHROPIC, CUSTOM }

/** Шаг 0 (`02-1`): 3D-лента бренда DSH, editorial `.hero` Liberation Serif 45sp и краткое описание. */
@Composable
internal fun ColumnScope.Hero() {
    val c = Dsh.colors
    BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
        val artSize = if (maxWidth < 340.dp) 180.dp else 220.dp
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            DshRibbonArt(
                size = artSize,
                modifier = Modifier.align(Alignment.CenterHorizontally),
            )
            DshHeroHeading(
                primaryLine = stringResource(R.string.ob_hero_line1),
                italicLine = stringResource(R.string.ob_hero_line2),
            )
            Text(
                text = stringResource(R.string.ob_hero_lead),
                style = Dsh.type.body,
                color = c.soft,
            )
        }
    }
}

/** Шаг 1 (`02-2`): плоские строки провайдеров, защищённый ввод API-ключа и живая проверка. */
@Composable
internal fun ModelStep(
    provider: OnboardingProvider,
    onProvider: (OnboardingProvider) -> Unit,
    baseUrl: String,
    onBaseUrl: (String) -> Unit,
    onBaseUrlCommit: () -> Unit,
    key: String,
    onKey: (String) -> Unit,
    urlOk: Boolean,
    checking: Boolean,
    check: KeyCheck?,
    onWhereKey: () -> Unit,
    @Suppress("UNUSED_PARAMETER") dir: Int,
) {
    val c = Dsh.colors
    val clipboard = LocalClipboardManager.current
    var choice by rememberSaveable {
        mutableStateOf(
            when {
                provider == OnboardingProvider.DEEPSEEK -> ModelChoiceKind.DEEPSEEK
                baseUrl.trim().equals(OPENAI_BASE_URL, ignoreCase = true) -> ModelChoiceKind.OPENAI
                baseUrl.trim().equals(ANTHROPIC_BASE_URL, ignoreCase = true) -> ModelChoiceKind.ANTHROPIC
                else -> ModelChoiceKind.CUSTOM
            },
        )
    }

    DshScreenTitle(
        title = stringResource(R.string.ob_model_title),
        subtitle = stringResource(R.string.ob_model_lead),
    )

    DshFlatRows(modifier = Modifier.selectableGroup()) {
        val choices = listOf(
            Triple(ModelChoiceKind.DEEPSEEK, "DeepSeek", stringResource(R.string.ob_prov_deepseek_sub) to DshGlyphs.Spark),
            Triple(ModelChoiceKind.OPENAI, "OpenAI", stringResource(R.string.ob_prov_openai_sub) to DshGlyphs.Cpu),
            Triple(ModelChoiceKind.ANTHROPIC, "Anthropic", stringResource(R.string.ob_prov_anthropic_sub) to DshGlyphs.Bot),
            Triple(ModelChoiceKind.CUSTOM, stringResource(R.string.ob_prov_custom), stringResource(R.string.ob_prov_custom_sub) to DshGlyphs.Globe),
        )
        choices.forEach { (kind, title, subAndIcon) ->
            val selected = choice == kind
            row {
                DshRow2(
                    title = title,
                    subtitle = subAndIcon.first,
                    icon = subAndIcon.second,
                    selected = selected,
                    dense = true,
                    trailing = if (selected) {
                        { Icon(DshGlyphs.Check, contentDescription = null, tint = c.accent, modifier = Modifier.size(19.dp)) }
                    } else null,
                    modifier = Modifier.selectable(selected = selected, role = Role.RadioButton) {
                        val switchingProvider = choice != kind
                        choice = kind
                        if (switchingProvider && key.isNotBlank()) {
                            onKey("")
                        }
                        when (kind) {
                            ModelChoiceKind.DEEPSEEK -> onProvider(OnboardingProvider.DEEPSEEK)
                            ModelChoiceKind.OPENAI -> {
                                onProvider(OnboardingProvider.CUSTOM)
                                onBaseUrl(OPENAI_BASE_URL)
                                onBaseUrlCommit()
                            }
                            ModelChoiceKind.ANTHROPIC -> {
                                onProvider(OnboardingProvider.CUSTOM)
                                onBaseUrl(ANTHROPIC_BASE_URL)
                                onBaseUrlCommit()
                            }
                            ModelChoiceKind.CUSTOM -> {
                                onProvider(OnboardingProvider.CUSTOM)
                                if (baseUrl.trim().equals(OPENAI_BASE_URL, ignoreCase = true) ||
                                    baseUrl.trim().equals(ANTHROPIC_BASE_URL, ignoreCase = true)
                                ) {
                                    onBaseUrl("")
                                }
                            }
                        }
                    },
                )
            }
        }
    }

    val showUrlField = choice == ModelChoiceKind.CUSTOM
    val custom = provider == OnboardingProvider.CUSTOM
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            text = stringResource(if (showUrlField) R.string.ob_key_label_custom else R.string.ob_key_label).uppercase(),
            style = Dsh.type.sectionLabel,
            color = c.muted,
        )
        if (showUrlField) {
            Field(
                value = baseUrl,
                onValue = onBaseUrl,
                placeholder = stringResource(R.string.ob_url_ph),
                icon = DshGlyphs.Globe,
                secret = false,
                ok = false,
                keyboard = KeyboardType.Uri,
                onCommit = onBaseUrlCommit,
            )
        }
        Field(
            value = key,
            onValue = onKey,
            placeholder = if (showUrlField) stringResource(R.string.ob_key_ph_custom) else "sk-…",
            icon = DshGlyphs.Key,
            secret = true,
            ok = check is KeyCheck.Ok,
            keyboard = KeyboardType.Password,
            onPaste = {
                clipboard.getText()?.text
                    ?.replace("\n", "")
                    ?.replace("\r", "")
                    ?.replace(" ", "")
                    ?.takeIf { it.isNotEmpty() }
                    ?.let {
                        onKey(it)
                        clipboard.setText(AnnotatedString(""))
                    }
            },
        )
        if (showUrlField && !isLocalOllamaBaseUrl(baseUrl)) {
            Row(
                modifier = Modifier
                    .heightIn(min = DshSpace.touch)
                    .clip(RoundedCornerShape(DshSpace.chipRadius))
                    .clickable(role = Role.Button) {
                        onBaseUrl("http://127.0.0.1:11434/v1")
                        onBaseUrlCommit()
                    }
                    .padding(horizontal = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(DshGlyphs.Server, contentDescription = null, tint = c.accent, modifier = Modifier.size(17.dp))
                Text(
                    text = stringResource(R.string.ob_ollama_preset),
                    style = Dsh.type.callout.copy(fontWeight = FontWeight.Medium),
                    color = c.accent,
                )
            }
        }
    }

    val bad = check == KeyCheck.Bad || check == KeyCheck.Subscription || (custom && baseUrl.isNotBlank() && !urlOk)
    val stateColor = when {
        bad -> c.danger
        check is KeyCheck.Ok -> c.ok
        checking -> c.soft
        else -> c.muted
    }
    Row(
        modifier = Modifier.heightIn(min = 24.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        when {
            checking -> Spinner(15.dp, 1.75.dp, stateColor)
            bad -> Icon(DshGlyphs.CircleAlert, contentDescription = null, tint = stateColor, modifier = Modifier.size(16.dp))
            check is KeyCheck.Ok -> Icon(DshGlyphs.CircleCheck, contentDescription = null, tint = stateColor, modifier = Modifier.size(16.dp))
            else -> Icon(DshGlyphs.Lock, contentDescription = null, tint = stateColor, modifier = Modifier.size(16.dp))
        }
        val statusText = when {
            custom && baseUrl.isNotBlank() && !urlOk -> stringResource(R.string.ob_url_bad)
            checking -> stringResource(R.string.ob_key_busy)
            check == KeyCheck.Subscription -> stringResource(R.string.ob_key_subscription)
            check == KeyCheck.Bad -> stringResource(R.string.ob_key_bad)
            check == KeyCheck.Offline -> stringResource(R.string.ob_key_offline)
            check is KeyCheck.Ok && check.balance != null -> stringResource(R.string.ob_key_ok_balance, check.balance)
            check is KeyCheck.Ok && check.models.isNotEmpty() -> stringResource(R.string.ob_key_ok_models, check.models.size)
            check is KeyCheck.Ok -> stringResource(R.string.ob_key_ok)
            else -> stringResource(R.string.ob_key_idle)
        }
        Text(statusText, style = Dsh.type.footnote, color = stateColor)
    }

    if (choice == ModelChoiceKind.DEEPSEEK) {
        Row(
            modifier = Modifier
                .heightIn(min = DshSpace.touch)
                .clip(RoundedCornerShape(DshSpace.chipRadius))
                .clickable(role = Role.Button, onClick = onWhereKey)
                .padding(horizontal = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                text = stringResource(R.string.ob_where),
                style = Dsh.type.bodyMedium,
                color = c.accent,
            )
            Icon(DshGlyphs.Right, contentDescription = null, tint = c.accent, modifier = Modifier.size(16.dp))
        }
    }
}

/** Поле `.field` 2.0 (`minHeight = 51dp`, радиус `13dp`); секрет защищён через [ProtectedTextField]. */
@Composable
private fun Field(
    value: String,
    onValue: (String) -> Unit,
    placeholder: String,
    icon: ImageVector,
    secret: Boolean,
    ok: Boolean,
    keyboard: KeyboardType,
    onPaste: (() -> Unit)? = null,
    onCommit: (() -> Unit)? = null,
) {
    val c = Dsh.colors
    val reduced = rememberAnimationsReduced()
    var focused by remember { mutableStateOf(false) }
    var shown by remember { mutableStateOf(false) }
    val edge by animateColorAsState(
        targetValue = when {
            focused -> c.accent
            ok -> c.ok
            else -> c.line
        },
        animationSpec = DshMotion.swapSpec(reduced),
        label = "ob-in-edge",
    )
    val shape = RoundedCornerShape(DshSpace.inputRadius)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = DshSpace.inputHeight)
            .clip(shape)
            .background(c.low)
            .border(if (focused) 1.5.dp else 1.dp, edge, shape)
            .padding(start = 14.dp, end = 6.dp, top = 4.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Icon(icon, contentDescription = null, tint = c.muted, modifier = Modifier.size(18.dp))
        Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
            val style = TextStyle(fontFamily = DshFonts.mono, fontSize = 14.5.sp, color = c.ink)
            if (value.isEmpty()) {
                Text(placeholder, style = style.copy(color = c.muted), maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            ProtectedTextField(
                value = value,
                onValueChange = { onValue(it.replace("\n", "").replace("\r", "").replace(" ", "")) },
                singleLine = true,
                textStyle = style,
                cursorBrush = SolidColor(c.accent),
                secret = secret,
                revealed = shown,
                label = if (secret) stringResource(R.string.ob_key_label) else placeholder,
                keyboardOptions = KeyboardOptions(keyboardType = keyboard, autoCorrectEnabled = false, imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { onCommit?.invoke(); defaultKeyboardAction(ImeAction.Done) }),
                modifier = Modifier.fillMaxWidth().onFocusChanged {
                    if (focused && !it.isFocused) onCommit?.invoke()
                    focused = it.isFocused
                },
            )
        }
        if (secret) {
            DshIconButton(
                icon = if (shown) DshGlyphs.EyeOff else DshGlyphs.Eye,
                contentDescription = stringResource(if (shown) R.string.ob_hide_key else R.string.ob_show_key),
                tint = if (shown) c.accent else c.muted,
                onClick = { shown = !shown },
            )
        }
        if (onPaste != null) {
            Box(
                modifier = Modifier
                    .heightIn(min = DshSpace.touch)
                    .clip(RoundedCornerShape(DshSpace.chipRadius))
                    .clickable(role = Role.Button, onClick = onPaste)
                    .padding(horizontal = 4.dp),
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(DshSpace.chipRadius))
                        .background(c.blueSoft)
                        .padding(horizontal = 10.dp, vertical = 7.dp),
                ) {
                    Text(
                        text = stringResource(R.string.ob_paste),
                        style = Dsh.type.footnote.copy(fontWeight = FontWeight.SemiBold),
                        color = c.accent,
                        maxLines = 1,
                        softWrap = false,
                    )
                }
            }
        }
    }
}

/** Шаг 2 (`02-3`): кобальтовая hero-панель хранилища, плоские строки выбора и `.note`. */
@Composable
internal fun WorkspaceStep(shared: Boolean, onShared: (Boolean) -> Unit, granted: Boolean, dir: Int) {
    DshScreenTitle(
        title = stringResource(R.string.ob_ws_title),
        subtitle = stringResource(R.string.ob_ws_lead),
    )
    WorkspaceOptions(shared, onShared, granted, dir)
}

@Composable
internal fun WorkspaceOptions(
    shared: Boolean,
    onShared: (Boolean) -> Unit,
    granted: Boolean,
    @Suppress("UNUSED_PARAMETER") dir: Int,
) {
    val c = Dsh.colors
    val context = LocalContext.current
    val availableBytes by produceState<Long?>(null, context) {
        value = withContext(Dispatchers.IO) {
            runCatching { StatFs(context.filesDir.absolutePath).availableBytes }.getOrNull()
        }
    }
    val freeSpaceLabel = availableBytes?.let { bytes ->
        stringResource(R.string.ob_ws_free_space, Formatter.formatShortFileSize(context, bytes))
    }

    DshCobaltPanel {
        Icon(
            imageVector = if (shared) DshGlyphs.Phone else DshGlyphs.HardDrive,
            contentDescription = null,
            tint = Color.White,
            modifier = Modifier.size(22.dp),
        )
        Spacer(Modifier.height(10.dp))
        Text(
            text = stringResource(if (shared) R.string.ob_ws_shared else R.string.ob_ws_private),
            style = Dsh.type.title,
            color = Color.White,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (freeSpaceLabel != null) {
            Text(
                text = freeSpaceLabel,
                style = Dsh.type.footnote,
                color = Color(0xFFDEE7FF),
            )
        }
    }

    DshFlatRows(modifier = Modifier.selectableGroup()) {
        row {
            DshRow2(
                title = stringResource(R.string.ob_ws_private),
                subtitle = stringResource(R.string.ob_ws_private_sub),
                icon = DshGlyphs.Lock,
                selected = !shared,
                trailing = if (!shared) {
                    { Icon(DshGlyphs.Check, contentDescription = null, tint = c.accent, modifier = Modifier.size(19.dp)) }
                } else null,
                modifier = Modifier.selectable(selected = !shared, role = Role.RadioButton) { onShared(false) },
            )
        }
        row {
            DshRow2(
                title = stringResource(R.string.ob_ws_shared),
                subtitle = stringResource(R.string.ob_ws_shared_sub),
                icon = DshGlyphs.Folder,
                selected = shared,
                trailing = if (shared) {
                    { Icon(DshGlyphs.Check, contentDescription = null, tint = c.accent, modifier = Modifier.size(19.dp)) }
                } else null,
                modifier = Modifier.selectable(selected = shared, role = Role.RadioButton) { onShared(true) },
            )
        }
    }

    if (shared && !granted) {
        DshNote(
            text = stringResource(R.string.ob_ws_note),
            kind = DshNoteKind.Warn,
            icon = DshGlyphs.Shield,
        )
    } else {
        DshNote(
            text = stringResource(R.string.ob_ws_private_backup_note),
            kind = DshNoteKind.Neutral,
            icon = DshGlyphs.Info,
        )
    }
}
