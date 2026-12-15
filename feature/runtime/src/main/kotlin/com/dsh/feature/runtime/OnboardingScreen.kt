package com.dsh.feature.runtime

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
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
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import com.dsh.core.designsystem.Dsh
import com.dsh.core.designsystem.DshButton
import com.dsh.core.designsystem.DshButtonKind
import com.dsh.core.designsystem.DshDialog
import com.dsh.core.designsystem.DshFlatRows
import com.dsh.core.designsystem.DshFonts
import com.dsh.core.designsystem.DshGlyphs
import com.dsh.core.designsystem.DshIconButton
import com.dsh.core.designsystem.DshLogoWordmark
import com.dsh.core.designsystem.DshMotion
import com.dsh.core.designsystem.DshProgressBar
import com.dsh.core.designsystem.DshRow2
import com.dsh.core.designsystem.DshSpace
import com.dsh.core.designsystem.DshSpinner
import com.dsh.core.designsystem.DshTag
import com.dsh.core.designsystem.DshTopBar2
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

/** Состояние установки Linux для шага 3 (`02-4`, `44-4`, `03-2`, `03-3`). */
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

/** Языки интерфейса в переключателе сверху (`64-1`): тег и самоназвание. */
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
 * Первый запуск DSH 2.0 (`02-1..02-4`, `44-4`, `64-1`):
 * знакомство → «Подключите модель» → «Где хранить проекты» → «Устанавливаю Linux» → «Всё готово».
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
    val reduced = rememberAnimationsReduced()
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
    val primaryIcon: ImageVector?
    val onPrimary: () -> Unit
    when (step) {
        0 -> {
            primaryText = stringResource(R.string.ob_start)
            primaryEnabled = true
            primaryIcon = DshGlyphs.Arrow
            onPrimary = { go(1) }
        }
        1 -> {
            primaryText = stringResource(R.string.ob_continue)
            primaryEnabled = keyAccepted
            primaryIcon = DshGlyphs.Arrow
            onPrimary = { if (acceptsCurrentKey()) go(2) }
        }
        2 -> {
            val ask = shared && !sharedAccessGranted
            primaryText = stringResource(if (ask) R.string.ob_allow else R.string.ob_continue)
            primaryEnabled = true
            primaryIcon = DshGlyphs.Arrow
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
            primaryIcon = when {
                install.error != null -> DshGlyphs.Refresh
                install.done -> DshGlyphs.Arrow
                else -> null
            }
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

    Column(modifier.fillMaxSize().background(c.bg).imePadding()) {
        TopBar(
            step = step,
            readyScreen = step == 3 && install.done && install.error == null,
            language = language,
            onLanguage = onLanguage,
            onBack = { go(step - 1) },
        )
        AnimatedContent(
            targetState = step,
            modifier = Modifier.weight(1f).fillMaxWidth(),
            transitionSpec = {
                val forward = dir > 0
                val spec = DshMotion.swapSpec<androidx.compose.ui.unit.IntOffset>(reduced)
                val fadeSpec = DshMotion.swapSpec<Float>(reduced)
                (slideInHorizontally(spec) { w -> if (forward) w / 10 else -w / 10 } + fadeIn(fadeSpec)) togetherWith
                    (slideOutHorizontally(spec) { w -> if (forward) -w / 10 else w / 10 } + fadeOut(fadeSpec))
            },
            label = "ob-step",
        ) { current ->
            StepPage {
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
            primaryIcon = primaryIcon,
            altText = when {
                step == 0 -> if (onRestoreBackup != null) stringResource(R.string.ob_restore) else null
                step == 1 && keyAccepted && onSkipLinux != null -> stringResource(R.string.ob_skip_linux)
                step == 1 -> stringResource(R.string.ob_skip_key)
                (step == 2 || (step == 3 && !install.done)) && onSkipLinux != null -> stringResource(R.string.ob_skip_linux)
                else -> null
            },
            altIcon = if (step == 0 && onRestoreBackup != null) DshGlyphs.History else null,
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

/** Верхняя панель онбординга 2.0 (`02-1..02-4`, `44-4`, `64-1`). */
@Composable
private fun TopBar(
    step: Int,
    readyScreen: Boolean,
    language: String,
    onLanguage: (String) -> Unit,
    onBack: () -> Unit,
) {
    Column(modifier = Modifier.fillMaxWidth()) {
        when {
            step == 0 -> DshTopBar2(
                leading = { DshLogoWordmark() },
                actions = { LanguageChip(language, onLanguage) },
            )
            readyScreen -> DshTopBar2(
                leading = { DshLogoWordmark() },
            )
            else -> {
                DshTopBar2(
                    leading = {
                        DshIconButton(
                            icon = DshGlyphs.Left,
                            contentDescription = stringResource(R.string.ob_back),
                            onClick = onBack,
                        )
                    },
                    actions = {
                        DshTag(text = stringResource(R.string.ob_step_counter, step + 1, 4))
                    },
                )
                DshProgressBar(
                    progress = (step + 1) / 4f,
                    modifier = Modifier.padding(horizontal = DshSpace.screenMargin, vertical = 4.dp),
                )
            }
        }
    }
}

/** Чип выбора языка (`02-1`) + bottom-docked лист `64-1` («Язык приложения») вместо DropdownMenu. */
@Composable
private fun LanguageChip(language: String, onLanguage: (String) -> Unit) {
    val c = Dsh.colors
    var open by remember { mutableStateOf(false) }
    val name = Languages.firstOrNull { it.first == language }?.second ?: Languages.first().second
    val langDesc = stringResource(R.string.ob_lang_desc, name)
    Row(
        modifier = Modifier
            .heightIn(min = DshSpace.touch)
            .clip(RoundedCornerShape(DshSpace.chipRadius))
            .clickable(role = Role.Button) { open = true }
            .semantics { contentDescription = langDesc }
            .padding(horizontal = 4.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            modifier = Modifier
                .clip(RoundedCornerShape(DshSpace.chipRadius))
                .background(c.low)
                .border(1.dp, c.line, RoundedCornerShape(DshSpace.chipRadius))
                .padding(horizontal = 10.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Icon(DshGlyphs.Languages, contentDescription = null, tint = c.soft, modifier = Modifier.size(16.dp))
            Text(
                text = name,
                style = Dsh.type.footnote.copy(fontWeight = FontWeight.Medium),
                color = c.ink,
                maxLines = 1,
                softWrap = false,
            )
        }
    }
    if (open) {
        DshDialog(
            onDismiss = { open = false },
            title = stringResource(R.string.ob_lang_sheet_title),
            closeLabel = stringResource(com.dsh.core.designsystem.R.string.ds_close),
            content = {
                DshFlatRows {
                    Languages.forEach { (tag, label) ->
                        val selected = tag == language
                        row {
                            DshRow2(
                                title = label,
                                icon = DshGlyphs.Languages,
                                selected = selected,
                                trailing = if (selected) {
                                    {
                                        Icon(
                                            DshGlyphs.Check,
                                            contentDescription = null,
                                            tint = c.accent,
                                            modifier = Modifier.size(19.dp),
                                        )
                                    }
                                } else null,
                                onClick = {
                                    open = false
                                    if (tag != language) onLanguage(tag)
                                },
                            )
                        }
                    }
                }
            },
        )
    }
}

/** Нижний блок кнопок 2.0: главная `52dp` Primary + опциональная текстовая кнопка `48dp`. */
@Composable
internal fun Bottom(
    primaryText: String,
    primaryEnabled: Boolean,
    onPrimary: () -> Unit,
    altText: String?,
    onAlt: () -> Unit,
    primaryIcon: ImageVector? = null,
    altIcon: ImageVector? = null,
) {
    val focus = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = DshSpace.screenMargin, end = DshSpace.screenMargin, top = 10.dp)
            .navigationBarsPadding()
            .padding(bottom = 14.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        DshButton(
            text = primaryText,
            onClick = {
                focus.clearFocus(force = true)
                keyboard?.hide()
                onPrimary()
            },
            modifier = Modifier.fillMaxWidth(),
            kind = DshButtonKind.Primary,
            enabled = primaryEnabled,
            icon = primaryIcon,
        )
        if (altText != null) {
            DshButton(
                text = altText,
                onClick = {
                    focus.clearFocus(force = true)
                    keyboard?.hide()
                    onAlt()
                },
                modifier = Modifier.fillMaxWidth(),
                kind = DshButtonKind.Text,
                icon = altIcon,
            )
        } else {
            Spacer(Modifier.height(4.dp))
        }
    }
}

@Composable
private fun StepPage(content: @Composable ColumnScope.() -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = DshSpace.screenMargin, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
        content = content,
    )
}

@Composable
internal fun Modifier.enter(@Suppress("UNUSED_PARAMETER") order: Int, @Suppress("UNUSED_PARAMETER") dir: Int): Modifier = this

internal val H1 = TextStyle(fontFamily = DshFonts.display, fontWeight = FontWeight.SemiBold, fontSize = 32.sp, lineHeight = 36.sp, letterSpacing = (-0.03).em)
internal val H2 = TextStyle(fontFamily = DshFonts.display, fontWeight = FontWeight.SemiBold, fontSize = 32.sp, lineHeight = 36.sp, letterSpacing = (-0.03).em)
internal val Lead = TextStyle(fontFamily = DshFonts.body, fontSize = 15.sp, lineHeight = 22.8.sp)
internal val Small = TextStyle(fontFamily = DshFonts.body, fontSize = 13.sp, lineHeight = 18.6.sp)

internal fun Modifier.outerRing(color: Color, radius: Dp, width: Dp = 3.dp): Modifier = drawBehind {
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

@Composable
internal fun Spinner(size: Dp, stroke: Dp, color: Color) {
    DshSpinner(color, size, stroke, round = false)
}
