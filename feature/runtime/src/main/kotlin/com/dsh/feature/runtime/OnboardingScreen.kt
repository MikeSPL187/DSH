package com.dsh.feature.runtime

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import com.dsh.core.designsystem.Dsh
import com.dsh.core.designsystem.DshButton
import com.dsh.core.designsystem.DshFonts
import com.dsh.core.designsystem.DshGlyphs
import com.dsh.core.designsystem.DshMotion
import com.dsh.core.designsystem.DshSpinner
import com.dsh.core.designsystem.dshHideBehindOverlay
import com.dsh.core.designsystem.pressScale
import com.dsh.core.designsystem.rememberAnimationsReduced
import com.dsh.core.model.runSuspendCatching
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive

/** Чей API подключается на шаге «Подключите модель». */
enum class OnboardingProvider { DEEPSEEK, CUSTOM }

/** Итог проверки ключа. */
sealed interface KeyCheck {
    /** Ключ работает; [balance] — остаток DeepSeek, [models] — модели своего API. */
    data class Ok(val balance: String? = null, val models: List<String> = emptyList()) : KeyCheck
    data object Bad : KeyCheck
    data object Subscription : KeyCheck
    data object Offline : KeyCheck
}

/** Ключ, который нужно сохранить, когда Host будет готов. */
data class OnboardingKey(
    val provider: OnboardingProvider,
    val baseUrl: String,
    val key: String,
    val models: List<String>,
)

/**
 * Состояние установки Linux для шага 3.
 */
@Immutable
data class LinuxInstall(
    val progress: Float = 0f,
    val stage: Int = 0,
    val downloadPercent: Int = 0,
    val downloadedBytes: Long = 0,
    val totalBytes: Long = 0,
    val unpackPercent: Int = 0,
    val etaSeconds: Int? = null,
    val done: Boolean = false,
    val error: String? = null,
    val errorDetail: String? = null,
    val hostFailed: Boolean = false,
)

/** Языки интерфейса в переключателе сверху: тег и самоназвание. */
private val Languages = listOf("ru" to "Русский", "en" to "English")

/** Локальный адрес Ollama / LM Studio на loopback (`http://127.0.0.1...` / `http://localhost...`). */
fun isLocalOllamaBaseUrl(raw: String): Boolean {
    val clean = raw.trim()
    val valid = com.dsh.core.model.PublicNetGuard.validateRemoteHttpUrl(clean, allowLoopback = true) ?: return false
    val uri = runCatching { java.net.URI(valid) }.getOrNull() ?: return false
    val host = uri.host.orEmpty()
    return uri.scheme.equals("http", ignoreCase = true) &&
        uri.userInfo == null &&
        com.dsh.core.model.PublicNetGuard.isExplicitLoopbackHost(host)
}

/**
 * Локальный адрес модели на loopback или (при `allowLan == true`) в частной сети RFC 1918
 * (`192.168.*`, `10.*`, `172.16-31.*`), строго блокирующий `169.254.0.0/16`, `fe80::/10` и cloud metadata.
 */
fun isLocalOrLanModelBaseUrl(raw: String, allowLan: Boolean): Boolean {
    if (isLocalOllamaBaseUrl(raw)) return true
    if (!allowLan) return false
    val clean = raw.trim()
    val valid = com.dsh.core.model.PublicNetGuard.validateLanOrRemoteHttpUrl(
        url = clean,
        allowLoopback = true,
        allowLan = true,
    ) ?: return false
    val uri = runCatching { java.net.URI(valid) }.getOrNull() ?: return false
    val host = uri.host.orEmpty()
    return uri.scheme.equals("http", ignoreCase = true) &&
        uri.userInfo == null &&
        com.dsh.core.model.PublicNetGuard.isExplicitLanIpv4Host(host)
}

/**
 * Первый запуск DSH — точная копия экрана `#onboard` из прототипа:
 * приветствие → «Подключите модель» → «Где хранить проекты» → «Устанавливаю Linux».
 */
@Composable
fun OnboardingScreen(
    install: LinuxInstall,
    sharedAccessGranted: Boolean,
    checkKey: suspend (OnboardingProvider, String, String) -> KeyCheck,
    onWhereKey: () -> Unit,
    onChoosePrivate: () -> Unit,
    onRequestShared: () -> Unit,
    onRetryInstall: () -> Unit,
    notify: Boolean,
    onNotifyChange: (Boolean) -> Unit,
    language: String,
    onLanguage: (String) -> Unit,
    onFinish: (OnboardingKey?) -> Unit,
    modifier: Modifier = Modifier,
    onRestoreBackup: (() -> Unit)? = null,
    onCopyReport: (() -> Unit)? = null,
    onSkipLinux: ((OnboardingKey?) -> Unit)? = null,
    onEnterLinuxStep: (() -> Unit)? = null,
    onChooseShared: (() -> Unit)? = null,
) {
    val c = Dsh.colors
    var step by rememberSaveable { mutableStateOf(0) }
    var dir by remember { mutableStateOf(1) }
    val obContext = LocalContext.current
    var provider by rememberSaveable { mutableStateOf(OnboardingProvider.DEEPSEEK) }
    var baseUrl by rememberSaveable { mutableStateOf("") }
    var key by remember { mutableStateOf(OnboardingKeyDraft.get()) }
    DisposableEffect(Unit) {
        onDispose {
            val changingConfig = (obContext as? android.app.Activity)?.isChangingConfigurations == true
            if (!changingConfig) OnboardingKeyDraft.clear()
        }
    }
    var check by remember { mutableStateOf<KeyCheck?>(null) }
    var checking by remember { mutableStateOf(false) }
    var checkedInput by remember { mutableStateOf<Triple<OnboardingProvider, String, String>?>(null) }
    var shared by rememberSaveable { mutableStateOf(false) }
    var waitingShared by rememberSaveable { mutableStateOf(false) }

    val screenFocus = LocalFocusManager.current
    val screenKeyboard = LocalSoftwareKeyboardController.current
    LaunchedEffect(step) {
        if (step != 1) {
            screenFocus.clearFocus(force = true)
            screenKeyboard?.hide()
        }
        if (step == 3) {
            onEnterLinuxStep?.invoke()
        }
    }

    fun go(to: Int) {
        dir = if (to > step) 1 else -1
        step = to
    }

    val isOllamaUrl = provider == OnboardingProvider.CUSTOM && isLocalOllamaBaseUrl(baseUrl)
    val urlOk = provider == OnboardingProvider.DEEPSEEK || baseUrl.trim().startsWith("https://") || isOllamaUrl
    // Адрес своего API подтверждается потерей фокуса, клавишей «Готово» или выбором пресета:
    // пауза в наборе `https://openai.co…` не должна отправлять API-ключ на недонабранный чужой домен.
    // Автокоммит по таймеру разрешён только для локального loopback Ollama/LM Studio без секретного ключа.
    var committedUrl by rememberSaveable { mutableStateOf("") }

    LaunchedEffect(provider, baseUrl, key) {
        if (provider != OnboardingProvider.CUSTOM || key.isNotBlank()) return@LaunchedEffect
        val trimmed = baseUrl.trim()
        if (!isLocalOllamaBaseUrl(trimmed) || trimmed == committedUrl) return@LaunchedEffect
        delay(800)
        committedUrl = trimmed
    }

    val checkFn by rememberUpdatedState(checkKey)
    LaunchedEffect(provider, baseUrl, committedUrl, key) {
        check = null
        checkedInput = null
        checking = false
        if ((key.isBlank() && !isOllamaUrl) || !urlOk || (provider == OnboardingProvider.CUSTOM && baseUrl.isBlank())) return@LaunchedEffect
        if (provider == OnboardingProvider.CUSTOM && baseUrl.trim() != committedUrl) return@LaunchedEffect
        delay(400)
        checking = true
        val candidate = key.trim()
        val candidateInput = Triple(provider, baseUrl.trim(), candidate)
        val result = runSuspendCatching { checkFn(provider, baseUrl.trim(), candidate) }.getOrDefault(KeyCheck.Offline)
        currentCoroutineContext().ensureActive()
        checkedInput = candidateInput
        check = result
        checking = false
    }
    fun acceptsCurrentKey(): Boolean {
        val trimmedKey = key.trim()
        if (isOllamaUrl && urlOk && baseUrl.trim() == committedUrl) {
            return !checking && checkedInput == Triple(provider, baseUrl.trim(), trimmedKey) &&
                (check is KeyCheck.Ok || check == KeyCheck.Offline)
        }
        return checkedInput == Triple(provider, baseUrl.trim(), trimmedKey) &&
            !checking && (check is KeyCheck.Ok || (check == KeyCheck.Offline && trimmedKey.length >= 16))
    }
    val keyAccepted = acceptsCurrentKey()

    fun currentOnboardingKeyOrNull(): OnboardingKey? {
        if (!acceptsCurrentKey()) return null
        val trimmedKey = key.trim()
        if (trimmedKey.isEmpty() && !isOllamaUrl) return null
        return OnboardingKey(provider, baseUrl.trim(), trimmedKey, (check as? KeyCheck.Ok)?.models.orEmpty())
    }

    LaunchedEffect(sharedAccessGranted, waitingShared) {
        if (waitingShared && sharedAccessGranted && step == 2) {
            waitingShared = false
            onChooseShared?.invoke()
            go(3)
        }
    }

    BackHandler(enabled = step > 0) { go(step - 1) }

    val primaryText: String
    val primaryEnabled: Boolean
    val onPrimary: () -> Unit
    when (step) {
        0 -> { primaryText = stringResource(R.string.ob_start); primaryEnabled = true; onPrimary = { go(1) } }
        1 -> { primaryText = stringResource(R.string.ob_continue); primaryEnabled = keyAccepted; onPrimary = { if (acceptsCurrentKey()) go(2) } }
        2 -> {
            val ask = shared && !sharedAccessGranted
            primaryText = stringResource(if (ask) R.string.ob_allow else R.string.ob_continue)
            primaryEnabled = true
            onPrimary = {
                when {
                    !shared -> { onChoosePrivate(); go(3) }
                    sharedAccessGranted -> { onChooseShared?.invoke(); go(3) }
                    else -> { waitingShared = true; onRequestShared() }
                }
            }
        }
        else -> {
            primaryText = stringResource(
                when {
                    install.error != null -> R.string.ob_retry
                    install.done -> R.string.ob_begin
                    else -> R.string.ob_installing
                },
            )
            primaryEnabled = install.done || install.error != null
            onPrimary = {
                if (install.error != null) {
                    onRetryInstall()
                } else {
                    val saved = currentOnboardingKeyOrNull()
                    OnboardingKeyDraft.clear()
                    onFinish(saved)
                }
            }
        }
    }

    Column(modifier.fillMaxSize().background(c.bg).statusBarsPadding().imePadding()) {
        TopBar(step, language, onLanguage, onBack = { go(step - 1) })
        AnimatedContent(
            targetState = step,
            modifier = Modifier.weight(1f).fillMaxWidth(),
            transitionSpec = {
                val forward = dir > 0
                (slideInHorizontally(DshMotion.smooth()) { w -> if (forward) w else -w }) togetherWith
                    (slideOutHorizontally(DshMotion.smooth()) { w -> if (forward) -w * 3 / 10 else w * 3 / 10 } + fadeOut(DshMotion.smooth()))
            },
            label = "ob-step",
        ) { current ->
            StepPage(current) {
                when (current) {
                    0 -> Hero()
                    1 -> ModelStep(
                        provider = provider,
                        onProvider = { provider = it },
                        baseUrl = baseUrl,
                        onBaseUrl = { baseUrl = it },
                        onBaseUrlCommit = { committedUrl = baseUrl.trim() },
                        key = key,
                        onKey = { key = it; OnboardingKeyDraft.set(it) },
                        urlOk = urlOk,
                        checking = checking,
                        check = check,
                        onWhereKey = onWhereKey,
                        dir = dir,
                    )
                    2 -> WorkspaceStep(shared, { shared = it; waitingShared = false }, sharedAccessGranted, dir)
                    else -> LinuxStep(install, notify, onNotifyChange, dir, onCopyReport)
                }
            }
        }
        Bottom(
            primaryText = primaryText,
            primaryEnabled = primaryEnabled,
            onPrimary = onPrimary,
            altText = when {
                step == 0 -> if (onRestoreBackup != null) stringResource(R.string.ob_restore) else null
                step == 1 && keyAccepted && onSkipLinux != null -> stringResource(R.string.ob_skip_linux)
                step == 1 -> stringResource(R.string.ob_skip_key)
                (step == 2 || (step == 3 && !install.done)) && onSkipLinux != null -> stringResource(R.string.ob_skip_linux)
                else -> null
            },
            onAlt = {
                when {
                    step == 0 -> onRestoreBackup?.invoke()
                    step == 1 && keyAccepted && onSkipLinux != null -> {
                        val saved = currentOnboardingKeyOrNull()
                        OnboardingKeyDraft.clear()
                        onSkipLinux(saved)
                    }
                    step == 1 -> {
                        key = ""
                        OnboardingKeyDraft.clear()
                        go(2)
                    }
                    (step == 2 || (step == 3 && !install.done)) && onSkipLinux != null -> {
                        val saved = currentOnboardingKeyOrNull()
                        OnboardingKeyDraft.clear()
                        onSkipLinux(saved)
                    }
                }
            },
        )
    }
}

/** `.ob-top`: «Назад», индикатор шагов и язык. */
@Composable
private fun TopBar(step: Int, language: String, onLanguage: (String) -> Unit, onBack: () -> Unit) {
    val c = Dsh.colors
    val backAlpha by animateFloatAsState(if (step > 0) 1f else 0f, tween(250), label = "ob-back")
    val dotsAlpha by animateFloatAsState(if (step > 0) 1f else 0f, tween(300), label = "ob-dots")
    Row(
        Modifier.fillMaxWidth().padding(start = 8.dp, end = 8.dp, top = 8.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        val backInteraction = remember { MutableInteractionSource() }
        val backLabel = stringResource(R.string.ob_back)
        Box(
            Modifier
                .size(44.dp)
                .graphicsLayer { alpha = backAlpha }
                .dshHideBehindOverlay(step == 0)
                .pressScale(backInteraction, 0.9f)
                .clip(CircleShape)
                .clickable(backInteraction, ripple(), enabled = step > 0, role = Role.Button, onClick = onBack)
                .semantics { contentDescription = backLabel },
            contentAlignment = Alignment.Center,
        ) {
            Icon(DshGlyphs.Left, contentDescription = null, tint = c.t1, modifier = Modifier.size(22.dp))
        }
        Row(
            Modifier.weight(1f).graphicsLayer { alpha = dotsAlpha },
            horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
        ) {
            for (i in 0 until 3) {
                val on = i == step - 1
                val width by animateDpAsState(if (on) 34.dp else 22.dp, DshMotion.snappy(), label = "ob-dot")
                val color by animateColorAsState(
                    when {
                        on -> c.accent
                        i < step - 1 -> lerp(c.s3, c.accent, 0.45f)
                        else -> c.s3
                    },
                    tween(350),
                    label = "ob-dot-c",
                )
                Box(Modifier.size(width = width, height = 4.dp).clip(RoundedCornerShape(2.dp)).background(color))
            }
        }
        LanguagePill(language, onLanguage)
    }
}

/** `.ob-lang`: текущий язык, по нажатию — список. */
@Composable
private fun LanguagePill(language: String, onLanguage: (String) -> Unit) {
    val c = Dsh.colors
    var open by remember { mutableStateOf(false) }
    val name = Languages.firstOrNull { it.first == language }?.second ?: Languages.first().second
    val langDesc = stringResource(R.string.ob_lang_desc, name)
    Box(Modifier.padding(end = 6.dp)) {
        Row(
            Modifier
                .heightIn(min = 40.dp)
                .clip(CircleShape)
                .background(c.s2)
                .clickable(role = Role.Button) { open = true }
                .semantics { contentDescription = langDesc }
                .padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                name,
                style = TextStyle(fontFamily = DshFonts.body, fontSize = 13.5.sp),
                color = c.t2,
                maxLines = 1,
                softWrap = false,
            )
            Icon(DshGlyphs.xs("chev"), contentDescription = null, tint = c.t2, modifier = Modifier.size(15.dp))
        }
        DropdownMenu(
            expanded = open,
            onDismissRequest = { open = false },
            containerColor = c.s1,
            shape = RoundedCornerShape(16.dp),
        ) {
            Languages.forEach { (tag, label) ->
                DropdownMenuItem(
                    text = { Text(label, style = Dsh.type.body, color = c.t1) },
                    trailingIcon = if (tag == language) {
                        { Icon(DshGlyphs.Check, contentDescription = null, tint = c.accent, modifier = Modifier.size(18.dp)) }
                    } else null,
                    onClick = { open = false; if (tag != language) onLanguage(tag) },
                )
            }
        }
    }
}

/** `.ob-bottom`: главная кнопка и вторая строкой под ней (место держится всегда). */
@Composable
internal fun Bottom(primaryText: String, primaryEnabled: Boolean, onPrimary: () -> Unit, altText: String?, onAlt: () -> Unit) {
    val c = Dsh.colors
    val focus = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    var lastAlt by remember { mutableStateOf(altText.orEmpty()) }
    if (altText != null) lastAlt = altText
    val altAlpha by animateFloatAsState(if (altText != null) 1f else 0f, tween(250), label = "ob-alt")
    val pulse = remember { Animatable(1f) }
    LaunchedEffect(primaryEnabled) {
        if (primaryEnabled) {
            pulse.snapTo(0.97f)
            pulse.animateTo(1f, DshMotion.lively())
        }
    }
    Column(Modifier.fillMaxWidth().padding(start = 22.dp, end = 22.dp, top = 10.dp).navigationBarsPadding().padding(bottom = 16.dp)) {
        DshButton(
            primaryText,
            { focus.clearFocus(force = true); keyboard?.hide(); onPrimary() },
            Modifier.fillMaxWidth().graphicsLayer { scaleX = pulse.value; scaleY = pulse.value },
            enabled = primaryEnabled,
            big = true,
        )
        Box(
            Modifier
                .padding(top = 4.dp)
                .fillMaxWidth()
                .heightIn(min = 44.dp)
                .graphicsLayer { alpha = altAlpha }
                .dshHideBehindOverlay(altText == null)
                .clip(RoundedCornerShape(12.dp))
                .clickable(enabled = altText != null, role = Role.Button) {
                    focus.clearFocus(force = true)
                    keyboard?.hide()
                    onAlt()
                }
                .padding(horizontal = 8.dp, vertical = 6.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                lastAlt,
                style = TextStyle(fontFamily = DshFonts.body, fontWeight = FontWeight.Medium, fontSize = 14.5.sp),
                color = c.t2,
                textAlign = TextAlign.Center,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/** `.ob-step`: прокрутка, поля 18/22/20. */
@Composable
private fun StepPage(step: Int, content: @Composable ColumnScope.() -> Unit) {
    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(start = 22.dp, end = 22.dp, top = 18.dp, bottom = 20.dp),
        content = content,
    )
}

/** Появление элемента шага: сдвиг на 24 dp по направлению и проявление, по очереди (60 + 35·k мс). */
@Composable
internal fun Modifier.enter(order: Int, dir: Int): Modifier {
    if (rememberAnimationsReduced()) return this
    val p = remember { Animatable(0f) }
    LaunchedEffect(Unit) {
        delay(order * 28L)
        p.animateTo(1f, DshMotion.smooth())
    }
    val shift = with(LocalDensity.current) { 24.dp.toPx() } * dir
    return graphicsLayer { alpha = p.value; translationX = (1f - p.value) * shift }
}

internal val H1 = TextStyle(fontFamily = DshFonts.display, fontWeight = FontWeight.SemiBold, fontSize = 38.sp, lineHeight = 44.sp, letterSpacing = (-0.03).em)
internal val H2 = TextStyle(fontFamily = DshFonts.display, fontWeight = FontWeight.SemiBold, fontSize = 27.sp, lineHeight = 31.sp, letterSpacing = (-0.02).em)
internal val Lead = TextStyle(fontFamily = DshFonts.body, fontSize = 15.sp, lineHeight = 22.5.sp)
internal val Small = TextStyle(fontFamily = DshFonts.body, fontSize = 13.5.sp, lineHeight = 19.6.sp)

/** Кольцо 4 dp снаружи элемента, как `box-shadow: 0 0 0 4px` — места не занимает. */
internal fun Modifier.outerRing(color: Color, radius: Dp, width: Dp = 4.dp): Modifier = drawBehind {
    if (color.alpha == 0f) return@drawBehind
    val w = width.toPx()
    val r = radius.toPx() + w / 2
    drawRoundRect(
        color = color,
        topLeft = Offset(-w / 2, -w / 2),
        size = androidx.compose.ui.geometry.Size(size.width + w, size.height + w),
        cornerRadius = androidx.compose.ui.geometry.CornerRadius(r, r),
        style = Stroke(width = w),
    )
}

/** `.spin-w`: кольцо с прорезью, оборот за 0,8 с. */
@Composable
internal fun Spinner(size: Dp, stroke: Dp, color: Color) {
    DshSpinner(color, size, stroke, round = false)
}
