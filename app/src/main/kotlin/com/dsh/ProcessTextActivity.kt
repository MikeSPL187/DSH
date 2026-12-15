package com.dsh

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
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
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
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
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dsh.core.designsystem.Dsh
import com.dsh.core.designsystem.DshGlyphs
import com.dsh.core.designsystem.DshSpinner
import com.dsh.core.designsystem.DshTheme
import com.dsh.core.designsystem.kit.BtnKind
import com.dsh.core.designsystem.kit.DshFilterChip
import com.dsh.core.designsystem.kit.KBtn
import com.dsh.core.protocol.DirectChatClient
import com.dsh.core.protocol.DirectStreamEvent
import com.dsh.core.protocol.DirectTurnMessage
import com.dsh.feature.chat.MarkdownMessageText
import com.dsh.feature.chat.ckBody
import com.dsh.feature.settings.HostTheme
import com.dsh.feature.settings.logic.DshUserPrefs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * Системное меню выделенного текста `ACTION_PROCESS_TEXT` («Спросить DSH»).
 *
 * Поверх любого приложения Android открывает компактную полупрозрачную карточку
 * с 4 пресетами («Объяснить / Перевести / Кратко / Ответить») поверх 0ms [DirectChatClient] SSE.
 * Уважает [BiometricLock] и запрет перезаписи при `EXTRA_PROCESS_TEXT_READONLY`.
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
    val context = androidx.compose.ui.platform.LocalContext.current
    val scope = rememberCoroutineScope()
    val client = remember(okHttpClient) { DirectChatClient(okHttpClient) }

    var activeActionName by rememberSaveable(selectedText) { mutableStateOf(ProcessTextActivity.QuickAction.EXPLAIN.name) }
    val activeAction = ProcessTextActivity.QuickAction.entries.firstOrNull { it.name == activeActionName }
        ?: ProcessTextActivity.QuickAction.EXPLAIN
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

    LaunchedEffect(selectedText) {
        if (answer.isBlank() && errorText == null) {
            runAction(activeAction)
        }
    }

    val fontScale = LocalDensity.current.fontScale
    Box(
        Modifier.fillMaxSize(),
        contentAlignment = Alignment.BottomCenter,
    ) {
        Box(
            Modifier
                .fillMaxSize()
                .clearAndSetSemantics { }
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = onDismiss,
                ),
        )
        BoxWithConstraints(
            Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
                .padding(horizontal = 14.dp, vertical = 18.dp),
            contentAlignment = Alignment.BottomCenter,
        ) {
            val answerMaxHeight = minOf(260.dp, (maxHeight * 0.42f).coerceAtLeast(100.dp))
            Column(
                Modifier
                    .fillMaxWidth()
                    .widthIn(max = 560.dp)
                    .heightIn(max = maxHeight)
                    .pointerInput(Unit) { detectTapGestures { } }
                    .clip(RoundedCornerShape(24.dp))
                    .background(c.s1)
                    .border(1.dp, c.line, RoundedCornerShape(24.dp))
                    .verticalScroll(rememberScrollState())
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        Modifier.size(28.dp).clip(RoundedCornerShape(9.dp)).background(c.accentSoft),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(DshGlyphs.Spark, null, tint = c.accent, modifier = Modifier.size(16.dp))
                    }
                    Text(
                        text = stringResource(R.string.process_text_title),
                        style = ckBody(16.sp, 20.sp, FontWeight.SemiBold),
                        color = c.t1,
                        modifier = Modifier.weight(1f).padding(horizontal = 10.dp),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (streaming) DshSpinner(size = 18.dp)
                    Box(
                        Modifier.size(40.dp).clip(CircleShape).clickable(role = Role.Button, onClick = onDismiss),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(DshGlyphs.X, stringResource(R.string.action_back), tint = c.t2, modifier = Modifier.size(18.dp))
                    }
                }

                Text(
                    text = selectedText,
                    style = ckBody(12.5.sp, 17.sp),
                    color = c.t3,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(c.s2).padding(10.dp),
                )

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

                Box(
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = 72.dp, max = answerMaxHeight)
                        .clip(RoundedCornerShape(16.dp))
                        .background(c.bg)
                        .border(1.dp, c.line, RoundedCornerShape(16.dp))
                        .verticalScroll(rememberScrollState())
                        .padding(12.dp),
                ) {
                    when {
                        errorText != null -> Text(errorText!!, style = ckBody(14.sp, 20.sp), color = c.danger)
                        answer.isNotBlank() -> MarkdownMessageText(answer)
                        streaming -> Text(
                            stringResource(com.dsh.core.designsystem.R.string.ds_thinking),
                            style = ckBody(14.sp, 20.sp),
                            color = c.t3,
                        )
                    }
                }

                if (answer.isNotBlank() && !readOnly) {
                    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            KBtn(
                                text = stringResource(R.string.process_text_copy),
                                onClick = { onCopy(answer) },
                                kind = BtnKind.Ghost,
                                height = 44.dp,
                                radius = 14.dp,
                                fontSize = 13.5.sp,
                                horizontal = 8.dp,
                                modifier = Modifier.weight(1f),
                            )
                            KBtn(
                                text = stringResource(R.string.process_text_replace),
                                onClick = { onReplace(answer) },
                                kind = BtnKind.Ghost,
                                height = 44.dp,
                                radius = 14.dp,
                                fontSize = 13.5.sp,
                                horizontal = 8.dp,
                                modifier = Modifier.weight(1f),
                            )
                        }
                        KBtn(
                            text = stringResource(R.string.process_text_open_dsh),
                            onClick = { onOpenInDsh(answer) },
                            kind = BtnKind.Primary,
                            height = 44.dp,
                            radius = 14.dp,
                            fontSize = 14.sp,
                            horizontal = 12.dp,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                } else if (answer.isNotBlank() && fontScale >= 1.2f) {
                    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        KBtn(
                            text = stringResource(R.string.process_text_copy),
                            onClick = { onCopy(answer) },
                            kind = BtnKind.Ghost,
                            height = 44.dp,
                            radius = 14.dp,
                            fontSize = 14.sp,
                            horizontal = 10.dp,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        KBtn(
                            text = stringResource(R.string.process_text_open_dsh),
                            onClick = { onOpenInDsh(answer) },
                            kind = BtnKind.Primary,
                            height = 44.dp,
                            radius = 14.dp,
                            fontSize = 14.sp,
                            horizontal = 10.dp,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                } else {
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        if (answer.isNotBlank()) {
                            KBtn(
                                text = stringResource(R.string.process_text_copy),
                                onClick = { onCopy(answer) },
                                kind = BtnKind.Ghost,
                                height = 44.dp,
                                radius = 14.dp,
                                fontSize = 13.5.sp,
                                horizontal = 8.dp,
                                modifier = Modifier.weight(1f),
                            )
                        }
                        KBtn(
                            text = stringResource(R.string.process_text_open_dsh),
                            onClick = { onOpenInDsh(answer) },
                            kind = BtnKind.Primary,
                            height = 44.dp,
                            radius = 14.dp,
                            fontSize = 13.5.sp,
                            horizontal = 8.dp,
                            modifier = Modifier.weight(1.25f),
                        )
                    }
                }
            }
        }
    }
}
