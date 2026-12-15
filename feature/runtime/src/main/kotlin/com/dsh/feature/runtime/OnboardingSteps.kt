package com.dsh.feature.runtime

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dsh.core.designsystem.Dsh
import com.dsh.core.designsystem.DshFonts
import com.dsh.core.designsystem.DshGlyphs
import com.dsh.core.designsystem.DshMotion
import com.dsh.core.designsystem.ProtectedTextField
import com.dsh.core.designsystem.dshHideBehindOverlay
import com.dsh.core.designsystem.pressScale
import com.dsh.core.designsystem.rememberAnimationsReduced
import kotlinx.coroutines.delay

/** Шаг 0: знак, название, назначение и три возможности. */
@Composable
internal fun ColumnScope.Hero() {
    val c = Dsh.colors
    val density = LocalDensity.current
    val reduced = rememberAnimationsReduced()
    val mark = remember(reduced) { Animatable(if (reduced) 1f else 0f) }
    LaunchedEffect(reduced) {
        if (!reduced) {
            delay(40)
            mark.animateTo(1f, DshMotion.lively())
        }
    }
    @Composable
    fun Modifier.rise(k: Int): Modifier {
        if (reduced) return this
        val p = remember { Animatable(0f) }
        LaunchedEffect(Unit) { delay(80L + k * 45L); p.animateTo(1f, DshMotion.smooth()) }
        val dy = with(density) { 14.dp.toPx() }
        return graphicsLayer { alpha = p.value; translationY = (1f - p.value) * dy }
    }
    Spacer(Modifier.height(16.dp))
    Box(
        Modifier
            .align(Alignment.CenterHorizontally)
            .graphicsLayer {
                val v = mark.value
                alpha = v.coerceIn(0f, 1f)
                scaleX = 0.6f + 0.4f * v
                scaleY = 0.6f + 0.4f * v
                rotationZ = -12f * (1f - v)
            }
            .shadow(28.dp, RoundedCornerShape(26.dp), ambientColor = c.accent.copy(alpha = 0.4f), spotColor = c.accent.copy(alpha = 0.4f))
            .size(84.dp)
            .clip(RoundedCornerShape(26.dp))
            .background(Brush.linearGradient(listOf(c.accent2, c.accent), start = Offset(0f, 0f), end = Offset(Float.POSITIVE_INFINITY, Float.POSITIVE_INFINITY)))
            .border(1.dp, Brush.verticalGradient(listOf(Color.White.copy(alpha = 0.35f), Color.Transparent), endY = 6f), RoundedCornerShape(26.dp)),
        contentAlignment = Alignment.Center,
    ) {
        Icon(DshGlyphs.Dsh, contentDescription = null, tint = c.onAccent, modifier = Modifier.size(40.dp))
    }
    Spacer(Modifier.height(16.dp))
    Text(
        "DSH",
        style = H1,
        color = c.t1,
        textAlign = TextAlign.Center,
        modifier = Modifier.fillMaxWidth().semantics { heading() }.rise(0),
    )
    Spacer(Modifier.height(6.dp))
    Text(
        stringResource(R.string.ob_tagline),
        style = TextStyle(fontFamily = DshFonts.body, fontSize = 16.sp, lineHeight = 24.sp),
        color = c.t2,
        textAlign = TextAlign.Center,
        modifier = Modifier.align(Alignment.CenterHorizontally).widthIn(max = 280.dp).rise(1),
    )
    Spacer(Modifier.height(24.dp))
    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Feature(DshGlyphs.Term, R.string.ob_feat_linux, R.string.ob_feat_linux_sub, Modifier.rise(2))
        Feature(DshGlyphs.Spark, R.string.ob_feat_agent, R.string.ob_feat_agent_sub, Modifier.rise(3))
        Feature(DshGlyphs.Shield, R.string.ob_feat_control, R.string.ob_feat_control_sub, Modifier.rise(4))
    }
}

/** `.ob-feat`: плитка 38 и две строки. */
@Composable
private fun Feature(icon: ImageVector, title: Int, sub: Int, modifier: Modifier) {
    val c = Dsh.colors
    Row(modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        Box(Modifier.size(38.dp).clip(RoundedCornerShape(12.dp)).background(c.accentSoft), contentAlignment = Alignment.Center) {
            Icon(icon, contentDescription = null, tint = c.accent, modifier = Modifier.size(18.dp))
        }
        Column(Modifier.weight(1f)) {
            Text(stringResource(title), style = TextStyle(fontFamily = DshFonts.body, fontWeight = FontWeight.Medium, fontSize = 15.5.sp, lineHeight = 20.sp), color = c.t1)
            Spacer(Modifier.height(2.dp))
            Text(stringResource(sub), style = Small, color = c.t2)
        }
    }
}

/** «Шаг N из 3», заголовок и вводный абзац. */
@Composable
internal fun StepHead(n: Int, title: String, lead: String, dir: Int) {
    val c = Dsh.colors
    Text(
        stringResource(R.string.ob_step, n, 3),
        style = TextStyle(fontFamily = DshFonts.body, fontWeight = FontWeight.Medium, fontSize = 12.5.sp, lineHeight = 16.sp),
        color = c.accent,
        modifier = Modifier.padding(top = 6.dp).enter(0, dir),
    )
    Spacer(Modifier.height(6.dp))
    Text(title, style = H2, color = c.t1, modifier = Modifier.semantics { heading() }.enter(1, dir))
    Spacer(Modifier.height(8.dp))
    Text(lead, style = Lead, color = c.t2, modifier = Modifier.enter(2, dir))
    Spacer(Modifier.height(22.dp))
}

/** Шаг 1: провайдер, ключ скрыт точками, «Показать» и «Вставить», проверка ключа. */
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
    dir: Int,
) {
    val c = Dsh.colors
    val clipboard = LocalClipboardManager.current
    StepHead(1, stringResource(R.string.ob_model_title), stringResource(R.string.ob_model_lead), dir)
    Row(
        Modifier
            .enter(3, dir)
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(c.s2)
            .padding(3.dp)
            .selectableGroup(),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        listOf(OnboardingProvider.DEEPSEEK to "DeepSeek", OnboardingProvider.CUSTOM to stringResource(R.string.ob_prov_custom)).forEach { (p, label) ->
            val on = p == provider
            val bg by animateColorAsState(if (on) c.s1 else Color.Transparent, tween(250), label = "ob-prov")
            val ink by animateColorAsState(if (on) c.t1 else c.t2, tween(250), label = "ob-prov-t")
            Box(
                Modifier
                    .weight(1f)
                    .heightIn(min = 40.dp)
                    .then(if (on) Modifier.shadow(2.dp, RoundedCornerShape(11.dp), ambientColor = Color.Black.copy(alpha = 0.1f), spotColor = Color.Black.copy(alpha = 0.1f)) else Modifier)
                    .clip(RoundedCornerShape(11.dp))
                    .background(bg)
                    .selectable(on, role = Role.RadioButton) { onProvider(p) }
                    .padding(horizontal = 8.dp, vertical = 6.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    label,
                    style = TextStyle(fontFamily = DshFonts.body, fontSize = 14.sp, fontWeight = if (on) FontWeight.Medium else FontWeight.Normal),
                    color = ink,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
    Spacer(Modifier.height(14.dp))
    val custom = provider == OnboardingProvider.CUSTOM
    Column(Modifier.enter(4, dir)) {
        Text(
            stringResource(if (custom) R.string.ob_key_label_custom else R.string.ob_key_label),
            style = TextStyle(fontFamily = DshFonts.body, fontSize = 13.sp, lineHeight = 17.sp),
            color = c.t2,
            modifier = Modifier.padding(start = 2.dp, end = 2.dp, bottom = 6.dp),
        )
        if (custom) {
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
            Spacer(Modifier.height(8.dp))
        }
        Field(
            value = key,
            onValue = onKey,
            placeholder = if (custom) stringResource(R.string.ob_key_ph_custom) else "sk-…",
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
        if (custom && !isLocalOllamaBaseUrl(baseUrl)) {
            Row(
                Modifier
                    .padding(top = 8.dp)
                    .heightIn(min = 40.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .clickable(role = Role.Button) {
                        onBaseUrl("http://127.0.0.1:11434/v1")
                        onBaseUrlCommit()
                    }
                    .padding(horizontal = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Icon(DshGlyphs.Server, null, tint = c.accent, modifier = Modifier.size(16.dp))
                Text(stringResource(R.string.ob_ollama_preset), style = TextStyle(fontFamily = DshFonts.body, fontWeight = FontWeight.Medium, fontSize = 13.5.sp), color = c.accent)
            }
        }
    }
    val bad = check == KeyCheck.Bad || check == KeyCheck.Subscription || (custom && baseUrl.isNotBlank() && !urlOk)
    val stateColor = when {
        bad -> c.danger
        check is KeyCheck.Ok -> c.ok
        checking -> c.t2
        else -> c.t3
    }
    Row(
        Modifier.padding(start = 2.dp, end = 2.dp, top = 10.dp).heightIn(min = 20.dp).enter(5, dir),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(7.dp),
    ) {
        when {
            checking -> Spinner(13.dp, 1.75.dp, stateColor)
            bad -> Icon(DshGlyphs.xs("alert"), null, tint = stateColor, modifier = Modifier.size(15.dp))
            check is KeyCheck.Ok -> Icon(DshGlyphs.xs("check"), null, tint = stateColor, modifier = Modifier.size(15.dp))
            else -> Icon(DshGlyphs.xs("lock"), null, tint = stateColor, modifier = Modifier.size(15.dp))
        }
        val text = when {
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
        Text(text, style = TextStyle(fontFamily = DshFonts.body, fontSize = 13.sp, lineHeight = 17.sp), color = stateColor)
    }
    if (!custom) {
        Row(
            Modifier
                .padding(top = 12.dp)
                .enter(6, dir)
                .heightIn(min = 40.dp)
                .clip(RoundedCornerShape(10.dp))
                .clickable(role = Role.Button, onClick = onWhereKey)
                .padding(horizontal = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(stringResource(R.string.ob_where), style = TextStyle(fontFamily = DshFonts.body, fontWeight = FontWeight.Medium, fontSize = 14.5.sp), color = c.accent)
            Icon(DshGlyphs.xs("right"), null, tint = c.accent, modifier = Modifier.size(15.dp))
        }
    }
}

/** `.ob-in`: поле 54 dp; секрет скрыт точками, есть «Показать» и «Вставить». */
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
    var focused by remember { mutableStateOf(false) }
    var shown by remember { mutableStateOf(false) }
    val edge by animateColorAsState(
        when {
            focused -> c.accent
            ok -> lerp(c.line, c.ok, 0.6f)
            else -> c.line
        },
        tween(250),
        label = "ob-in-edge",
    )
    val ring by animateColorAsState(if (focused) c.accentSoft else Color.Transparent, tween(250), label = "ob-in-ring")
    val shape = RoundedCornerShape(16.dp)
    Box(Modifier.fillMaxWidth().outerRing(ring, 16.dp)) {
        Row(
            Modifier
                .fillMaxWidth()
                .heightIn(min = 54.dp)
                .clip(shape)
                .background(c.s1)
                .border(1.5.dp, edge, shape)
                .padding(start = 14.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Icon(icon, null, tint = c.t3, modifier = Modifier.size(18.dp))
            Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                val style = TextStyle(fontFamily = DshFonts.mono, fontSize = 15.sp, color = c.t1)
                if (value.isEmpty()) Text(placeholder, style = style.copy(color = c.t3), maxLines = 1, overflow = TextOverflow.Ellipsis)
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
                val label = stringResource(if (shown) R.string.ob_hide_key else R.string.ob_show_key)
                Box(
                    Modifier
                        .size(40.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .clickable(role = Role.Button) { shown = !shown }
                        .semantics { contentDescription = label },
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(DshGlyphs.Eye, null, tint = if (shown) c.accent else c.t3, modifier = Modifier.size(18.dp))
                }
            }
            if (onPaste != null) {
                val interaction = remember { MutableInteractionSource() }
                Box(
                    Modifier
                        .heightIn(min = 40.dp)
                        .pressScale(interaction)
                        .clip(RoundedCornerShape(12.dp))
                        .background(c.accentSoft)
                        .clickable(interaction, ripple(), role = Role.Button, onClick = onPaste)
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        stringResource(R.string.ob_paste),
                        style = TextStyle(fontFamily = DshFonts.body, fontWeight = FontWeight.Medium, fontSize = 14.sp),
                        color = c.accent,
                        maxLines = 1,
                        softWrap = false,
                    )
                }
            }
        }
    }
}

/** Шаг 2: приватная папка или общая память телефона. */
@Composable
internal fun WorkspaceStep(shared: Boolean, onShared: (Boolean) -> Unit, granted: Boolean, dir: Int) {
    StepHead(2, stringResource(R.string.ob_ws_title), stringResource(R.string.ob_ws_lead), dir)
    WorkspaceOptions(shared, onShared, granted, dir)
}

/** Два варианта папки и предупреждение о разрешении. */
@Composable
internal fun WorkspaceOptions(shared: Boolean, onShared: (Boolean) -> Unit, granted: Boolean, dir: Int) {
    val c = Dsh.colors
    Column(Modifier.selectableGroup(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Option(
            title = stringResource(R.string.ob_ws_private),
            badge = stringResource(R.string.ob_recommended),
            sub = stringResource(R.string.ob_ws_private_sub),
            icon = DshGlyphs.Lock,
            selected = !shared,
            onClick = { onShared(false) },
            modifier = Modifier.enter(3, dir),
        )
        Option(
            title = stringResource(R.string.ob_ws_shared),
            badge = null,
            sub = stringResource(R.string.ob_ws_shared_sub),
            icon = DshGlyphs.Folder,
            selected = shared,
            onClick = { onShared(true) },
            modifier = Modifier.enter(4, dir),
        )
    }
    val showNote = shared && !granted
    val noteAlpha by animateFloatAsState(if (showNote) 1f else 0f, tween(250), label = "ob-note")
    Row(
        Modifier
            .padding(top = 14.dp)
            .fillMaxWidth()
            .graphicsLayer { alpha = noteAlpha }
            .dshHideBehindOverlay(!showNote)
            .clip(RoundedCornerShape(14.dp))
            .background(c.warnSoft)
            .padding(horizontal = 13.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Icon(DshGlyphs.xs("shield"), null, tint = c.warn, modifier = Modifier.size(15.dp))
        Text(stringResource(R.string.ob_ws_note), style = Small, color = c.warn)
    }
}

/** `.ob-opt`: радиокнопка, заголовок с плашкой, описание и плитка. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Option(
    title: String,
    badge: String?,
    sub: String,
    icon: ImageVector,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val c = Dsh.colors
    val edge by animateColorAsState(if (selected) c.accent else c.line, tween(250), label = "ob-opt-edge")
    val ring by animateColorAsState(if (selected) c.accentSoft else Color.Transparent, tween(250), label = "ob-opt-ring")
    val interaction = remember { MutableInteractionSource() }
    Box(modifier.fillMaxWidth().pressScale(interaction, 0.98f).outerRing(ring, 20.dp)) {
        Row(
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(20.dp))
                .background(c.s1)
                .border(1.5.dp, edge, RoundedCornerShape(20.dp))
                .selectable(selected, interaction, ripple(), role = Role.RadioButton, onClick = onClick)
                .padding(16.dp),
            horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Radio(selected)
            Column(Modifier.weight(1f)) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(title, style = TextStyle(fontFamily = DshFonts.body, fontWeight = FontWeight.Medium, fontSize = 16.sp, lineHeight = 22.sp), color = c.t1)
                    if (badge != null) {
                        Text(
                            badge,
                            style = TextStyle(fontFamily = DshFonts.body, fontWeight = FontWeight.SemiBold, fontSize = 11.5.sp, lineHeight = 15.sp),
                            color = c.accent,
                            modifier = Modifier.align(Alignment.CenterVertically).clip(CircleShape).background(c.accentSoft).padding(horizontal = 8.dp, vertical = 2.dp),
                        )
                    }
                }
                Spacer(Modifier.height(4.dp))
                Text(sub, style = Small, color = c.t2)
            }
            Box(Modifier.size(30.dp).clip(RoundedCornerShape(9.dp)).background(c.s2), contentAlignment = Alignment.Center) {
                Icon(icon, null, tint = c.t2, modifier = Modifier.size(18.dp))
            }
        }
    }
}

@Composable
private fun Radio(selected: Boolean) {
    val c = Dsh.colors
    val edge by animateColorAsState(if (selected) c.accent else c.t3, tween(200), label = "ob-radio")
    val dot by animateFloatAsState(if (selected) 1f else 0f, DshMotion.lively(), label = "ob-radio-dot")
    Box(
        Modifier.padding(top = 1.dp).size(22.dp).clip(CircleShape).border(1.75.dp, edge, CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        Box(Modifier.size(11.dp).graphicsLayer { scaleX = dot; scaleY = dot; alpha = dot.coerceIn(0f, 1f) }.clip(CircleShape).background(c.accent))
    }
}
