package com.dsh

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.enableEdgeToEdge
import androidx.activity.compose.setContent
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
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
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.dsh.core.designsystem.Dsh
import com.dsh.core.designsystem.DshBox
import com.dsh.core.designsystem.DshButton
import com.dsh.core.designsystem.DshButtonKind
import com.dsh.core.designsystem.DshFlatRows
import com.dsh.core.designsystem.DshGlyphs
import com.dsh.core.designsystem.DshMotion
import com.dsh.core.designsystem.DshNote
import com.dsh.core.designsystem.DshNoteKind
import com.dsh.core.designsystem.DshRow2
import com.dsh.core.designsystem.DshSheetTitle
import com.dsh.core.designsystem.DshSpace
import com.dsh.core.designsystem.DshSpinner
import com.dsh.core.designsystem.DshTheme
import com.dsh.core.designsystem.kit.DshFilterChip
import com.dsh.core.designsystem.rememberAnimationsReduced
import com.dsh.core.protocol.DirectChatClient
import com.dsh.core.protocol.DirectStreamEvent
import com.dsh.core.protocol.DirectTurnMessage
import com.dsh.feature.chat.MarkdownMessageText
import com.dsh.feature.settings.HostTheme
import com.dsh.feature.settings.logic.DshUserPrefs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * Системное меню выделенного текста `ACTION_PROCESS_TEXT` («Спросить DSH`, макет `44-2`).
 *
 * Открывает bottom-docked лист 2.0 (`28dp`) со списком действий (без сетевого запроса до выбора)
 * поверх 0ms [DirectChatClient] SSE. Уважает [BiometricLock] и `EXTRA_PROCESS_TEXT_READONLY`.
 */
class ProcessTextActivity : ComponentActivity() {

    enum class QuickAction(val labelRes: Int, val instruction: String) {
        EXPLAIN(R.string.process_text_explain, "Explain clearly and concisely in the user's language:\n\n"),
        TRANSLATE(R.string.process_text_translate, "Translate accurately into the user's primary language (Russian if the source is foreign, English if Russian):\n\n"),
        SUMMARIZE(R.string.process_text_summarize, "Summarize the key points concisely as bullet points in the source language:\n\n"),
        REPLY(R.string.process_text_reply, "Draft a clear, natural, polite reply to this message in the same language:\n\n"),
        EXPLAIN_CODE(R.string.process_text_explain_code, "Explain what this code does step by step and highlight any potential bugs or edge cases, in the user's language:\n\n"),
    }

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(AppLanguage.wrap(newBase))
    }

    override fun onPause() {
        super.onPause()
        BiometricLock.onPause()
    }

    override fun onResume() {
        super.onResume()
        BiometricLock.onResume()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        AppLanguage.applySaved(this)
        applyRecentsProtection(this, DshUserPrefs.biometric)

        val selectedText = intent?.getCharSequenceExtra(Intent.EXTRA_PROCESS_TEXT)?.toString()?.trim()?.take(MAX_INPUT_CHARS).orEmpty()
        val readOnly = intent?.getBooleanExtra(Intent.EXTRA_PROCESS_TEXT_READONLY, true) ?: true
        if (selectedText.isEmpty()) {
            finish()
            return
        }

        setContent {
            val effectiveDark = when (HostTheme.preference) {
                "dark" -> true
                "light" -> false
                else -> isSystemInDarkTheme()
            }
            DshTheme(
                darkTheme = effectiveDark,
                highContrast = DshUserPrefs.highContrast,
                reducedMotion = DshUserPrefs.reducedMotion,
                textScalePercent = DshUserPrefs.textScalePercent,
            ) {
                androidx.compose.runtime.SideEffect {
                    androidx.core.view.WindowCompat.getInsetsController(window, window.decorView).apply {
                        isAppearanceLightStatusBars = !effectiveDark
                        isAppearanceLightNavigationBars = !effectiveDark
                    }
                }
                val app = applicationContext as DshApplication
                val locked = biometricGateActive()
                if (locked) {
                    BiometricGate(onBack = { finish() })
                } else {
                    ProcessTextCard(
                        okHttpClient = app.okHttpClient,
                        selectedText = selectedText,
                        readOnly = readOnly,
                        onCopy = { answer ->
                            val cm = getSystemService(ClipboardManager::class.java)
                            cm?.setPrimaryClip(ClipData.newPlainText("DSH", answer))
                            Toast.makeText(this, getString(R.string.process_text_copied), Toast.LENGTH_SHORT).show()
                        },
                        onReplace = { answer ->
                            if (!readOnly) {
                                setResult(
                                    Activity.RESULT_OK,
                                    Intent().putExtra(Intent.EXTRA_PROCESS_TEXT, answer),
                                )
                                finish()
                            }
                        },
                        onOpenInDsh = { answer ->
                            val combined = if (answer.isBlank()) {
                                selectedText
                            } else {
                                "> ${selectedText.take(300)}\n\n$answer"
                            }
                            IncomingShare.enqueue(
                                Incoming(
                                    target = Incoming.Target.NEW_CHAT,
                                    text = combined,
                                ),
                            )
                            startActivity(
                                Intent(this, MainActivity::class.java).apply {
                                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                                },
                            )
                            finish()
                        },
                        onDismiss = { finish() },
                    )
                }
            }
        }
    }

    private companion object {
        const val MAX_INPUT_CHARS = 16_000
    }
}

private fun quickActionIcon(action: ProcessTextActivity.QuickAction) = when (action) {
    ProcessTextActivity.QuickAction.EXPLAIN -> DshGlyphs.HelpCircle
    ProcessTextActivity.QuickAction.TRANSLATE -> DshGlyphs.Languages
    ProcessTextActivity.QuickAction.SUMMARIZE -> DshGlyphs.FileText
    ProcessTextActivity.QuickAction.REPLY -> DshGlyphs.Msg
    ProcessTextActivity.QuickAction.EXPLAIN_CODE -> DshGlyphs.Code
}

@Composable
private fun ProcessTextCard(
    okHttpClient: okhttp3.OkHttpClient,
    selectedText: String,
    readOnly: Boolean,
    onCopy: (String) -> Unit,
    onReplace: (String) -> Unit,
    onOpenInDsh: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val c = Dsh.colors
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val client = remember(okHttpClient) { DirectChatClient(okHttpClient) }
    val reduced = rememberAnimationsReduced()

    var activeActionName by rememberSaveable(selectedText) { mutableStateOf<String?>(null) }
    val activeAction = activeActionName?.let { name ->
        ProcessTextActivity.QuickAction.entries.firstOrNull { it.name == name }
    }
    var answer by rememberSaveable(selectedText) { mutableStateOf("") }
    var streaming by remember { mutableStateOf(false) }
    var errorText by rememberSaveable(selectedText) { mutableStateOf<String?>(null) }
    var runJob by remember { mutableStateOf<Job?>(null) }
    var runSerial by remember { mutableIntStateOf(0) }

    fun runAction(action: ProcessTextActivity.QuickAction) {
        activeActionName = action.name
        val mySerial = ++runSerial
        runJob?.cancel()
        answer = ""
        errorText = null
        val resolved = DirectProfileResolver.resolveProfile(
            preferredProviderId = DirectProfileResolver.currentActiveProviderId,
            preferredModelId = DirectProfileResolver.currentActiveModelId,
        )
        if (resolved == null) {
            streaming = false
            errorText = context.getString(R.string.process_text_no_key)
            return
        }
        val (profile, refs) = resolved
        streaming = true
        runJob = scope.launch {
            try {
                val prompt = action.instruction + selectedText
                val res = DirectProfileResolver.withFirstKey(refs) { key ->
                    val acc = StringBuilder()
                    client.streamChat(
                        profile = profile,
                        apiKey = key,
                        messages = listOf(DirectTurnMessage(role = "user", text = prompt)),
                        maxTokens = 1024,
                    ).collect { ev ->
                        if (mySerial != runSerial) return@collect
                        when (ev) {
                            is DirectStreamEvent.TextDelta -> {
                                acc.append(ev.text)
                                answer = acc.toString()
                            }
                            is DirectStreamEvent.ThinkingDelta -> Unit
                            is DirectStreamEvent.Completed -> streaming = false
                            is DirectStreamEvent.Failed -> {
                                streaming = false
                                errorText = com.dsh.core.model.SecretScrubber.scrub(ev.message)
                            }
                        }
                    }
                    true
                }
                if (mySerial != runSerial) return@launch
                if (res == null && profile.isLocalOllama) {
                    val acc = StringBuilder()
                    client.streamChat(
                        profile = profile,
                        apiKey = "",
                        messages = listOf(DirectTurnMessage(role = "user", text = prompt)),
                        maxTokens = 1024,
                    ).collect { ev ->
                        if (mySerial != runSerial) return@collect
                        when (ev) {
                            is DirectStreamEvent.TextDelta -> {
                                acc.append(ev.text)
                                answer = acc.toString()
                            }
                            is DirectStreamEvent.ThinkingDelta -> Unit
                            is DirectStreamEvent.Completed -> streaming = false
                            is DirectStreamEvent.Failed -> {
                                streaming = false
                                errorText = com.dsh.core.model.SecretScrubber.scrub(ev.message)
                            }
                        }
                    }
                } else if (res == null) {
                    streaming = false
                    errorText = context.getString(R.string.process_text_no_key)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                if (mySerial == runSerial) {
                    streaming = false
                    errorText = com.dsh.core.model.SecretScrubber.scrub(e.message ?: context.getString(R.string.direct_offline))
                }
            } finally {
                if (mySerial == runSerial) {
                    streaming = false
                }
            }
        }
    }

    val fontScale = LocalDensity.current.fontScale
    val sheetShape = RoundedCornerShape(topStart = DshSpace.sheetRadius, topEnd = DshSpace.sheetRadius)
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.BottomCenter) {
        Box(
            Modifier
                .fillMaxSize()
                .background(c.scrim)
                .clearAndSetSemantics { }
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = onDismiss,
                ),
        )
        BoxWithConstraints(
            Modifier.fillMaxSize().statusBarsPadding(),
            contentAlignment = Alignment.BottomCenter,
        ) {
            val answerMaxHeight = minOf(260.dp, (maxHeight * 0.42f).coerceAtLeast(100.dp))
            Column(
                Modifier
                    .widthIn(max = 560.dp)
                    .fillMaxWidth()
                    .heightIn(max = maxHeight * 0.92f)
                    .pointerInput(Unit) { detectTapGestures { } }
                    .clip(sheetShape)
                    .background(c.bg)
                    .navigationBarsPadding()
                    .imePadding()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = DshSpace.screenMargin, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Box(Modifier.fillMaxWidth().padding(bottom = 2.dp), contentAlignment = Alignment.Center) {
                    Box(Modifier.size(width = 40.dp, height = 4.dp).clip(CircleShape).background(c.line))
                }
                DshSheetTitle(
                    text = stringResource(R.string.process_text_sheet_title),
                    onClose = onDismiss,
                    closeDescription = stringResource(R.string.action_close),
                )
                DshBox(padding = 14.dp) {
                    Text(
                        text = selectedText,
                        style = Dsh.type.code,
                        color = c.ink,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis,
                    )
                }

                AnimatedContent(
                    targetState = activeAction != null,
                    transitionSpec = {
                        fadeIn(DshMotion.swapSpec(reduced)) togetherWith fadeOut(DshMotion.swapSpec(reduced))
                    },
                    label = "process-text-stage",
                ) { started ->
                    if (!started) {
                        DshFlatRows {
                            ProcessTextActivity.QuickAction.entries.forEach { action ->
                                row {
                                    DshRow2(
                                        title = stringResource(action.labelRes),
                                        icon = quickActionIcon(action),
                                        chevron = true,
                                        onClick = { runAction(action) },
                                    )
                                }
                            }
                            row {
                                DshRow2(
                                    title = stringResource(R.string.process_text_custom),
                                    subtitle = stringResource(R.string.process_text_open_dsh),
                                    icon = DshGlyphs.Spark,
                                    chevron = true,
                                    onClick = { onOpenInDsh("") },
                                )
                            }
                        }
                    } else {
                        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            Row(
                                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                ProcessTextActivity.QuickAction.entries.forEach { action ->
                                    DshFilterChip(
                                        label = stringResource(action.labelRes),
                                        selected = activeAction == action,
                                        onClick = { runAction(action) },
                                    )
                                }
                            }
                            if (errorText != null) {
                                DshNote(text = errorText!!, kind = DshNoteKind.Danger)
                            } else {
                                Box(
                                    Modifier
                                        .fillMaxWidth()
                                        .heightIn(min = 76.dp, max = answerMaxHeight)
                                        .clip(RoundedCornerShape(DshSpace.cardRadius))
                                        .background(c.bg)
                                        .border(1.dp, c.line, RoundedCornerShape(DshSpace.cardRadius))
                                        .verticalScroll(rememberScrollState())
                                        .padding(14.dp),
                                ) {
                                    when {
                                        answer.isNotBlank() -> MarkdownMessageText(answer)
                                        streaming -> Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                                        ) {
                                            DshSpinner(size = 16.dp)
                                            Text(
                                                stringResource(com.dsh.core.designsystem.R.string.ds_thinking),
                                                style = Dsh.type.body,
                                                color = c.muted,
                                            )
                                        }
                                    }
                                }
                            }
                            ProcessTextResultActions(
                                answer = answer,
                                readOnly = readOnly,
                                stackButtons = fontScale >= 1.2f,
                                onCopy = { onCopy(answer) },
                                onReplace = { onReplace(answer) },
                                onOpenInDsh = { onOpenInDsh(answer) },
                            )
                        }
                    }
                }
                Spacer(Modifier.height(4.dp))
            }
        }
    }
}

@Composable
private fun ProcessTextResultActions(
    answer: String,
    readOnly: Boolean,
    stackButtons: Boolean,
    onCopy: () -> Unit,
    onReplace: () -> Unit,
    onOpenInDsh: () -> Unit,
) {
    val copyLabel = stringResource(R.string.process_text_copy)
    val replaceLabel = stringResource(R.string.process_text_replace)
    val openLabel = stringResource(R.string.process_text_open_dsh)
    if (answer.isNotBlank() && !readOnly) {
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            com.dsh.core.designsystem.DshAdaptiveButtonPair(
                firstLabel = copyLabel,
                secondLabel = replaceLabel,
                first = { mod -> DshButton(copyLabel, onCopy, mod, DshButtonKind.Ghost) },
                second = { mod -> DshButton(replaceLabel, onReplace, mod, DshButtonKind.Ghost) },
            )
            DshButton(openLabel, onOpenInDsh, Modifier.fillMaxWidth(), DshButtonKind.Primary)
        }
    } else if (answer.isNotBlank()) {
        if (stackButtons) {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                DshButton(copyLabel, onCopy, Modifier.fillMaxWidth(), DshButtonKind.Ghost)
                DshButton(openLabel, onOpenInDsh, Modifier.fillMaxWidth(), DshButtonKind.Primary)
            }
        } else {
            com.dsh.core.designsystem.DshAdaptiveButtonPair(
                firstLabel = copyLabel,
                secondLabel = openLabel,
                firstWeight = 1f,
                secondWeight = 1.25f,
                first = { mod -> DshButton(copyLabel, onCopy, mod, DshButtonKind.Ghost) },
                second = { mod -> DshButton(openLabel, onOpenInDsh, mod, DshButtonKind.Primary) },
            )
        }
    } else {
        DshButton(openLabel, onOpenInDsh, Modifier.fillMaxWidth(), DshButtonKind.Primary)
    }
}
