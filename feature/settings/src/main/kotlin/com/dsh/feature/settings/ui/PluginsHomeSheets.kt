package com.dsh.feature.settings.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dsh.core.designsystem.Dsh
import com.dsh.core.designsystem.DshGlyphs
import com.dsh.core.designsystem.kit.*
import com.dsh.feature.settings.R
import kotlinx.coroutines.launch

@Composable
internal fun Kv(text: String, color: Color = Dsh.colors.t2) {
    Text(text, style = mono(12.5.sp, FontWeight.Normal), color = color, maxLines = 1, overflow = TextOverflow.Ellipsis)
}

/** Быстрое действие `.pd-quick button`: 58 dp, иконка акцентом над подписью. */
@Composable
internal fun Quick(icon: ImageVector, label: String, modifier: Modifier, onClick: () -> Unit) {
    val shape = RoundedCornerShape(16.dp)
    Column(
        modifier.height(58.dp).clip(shape).background(Dsh.colors.s1).border(1.dp, Dsh.colors.line, shape).rowClick(onClick = onClick),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterVertically),
    ) {
        Icon(icon, null, tint = Dsh.colors.accent, modifier = Modifier.size(18.dp))
        Text(label, style = small(12.5.sp, 16.sp, FontWeight.Medium), color = Dsh.colors.t1, maxLines = 1)
    }
}

/** Кнопка режима `.mode`: нажатие переключает «Сразу» → «Спросит» → «Выкл.». */
@Composable
internal fun ModeChip(t: PluginTool, enabled: Boolean, onMode: (ToolMode) -> Unit) {
    val c = Dsh.colors
    val (bg, fg, label) = when (t.mode) {
        ToolMode.Auto -> Triple(c.okSoft, c.ok, stringResource(R.string.pl_mode_auto))
        ToolMode.Ask -> Triple(c.warnSoft, c.warn, stringResource(R.string.pl_mode_ask))
        ToolMode.Off -> Triple(c.s2, c.t3, stringResource(R.string.pl_mode_off))
    }
    val scale = remember { androidx.compose.animation.core.Animatable(1f) }
    LaunchedEffect(t.mode) { scale.snapTo(0.88f); scale.animateTo(1f, com.dsh.core.designsystem.DshMotion.lively()) }
    val desc = stringResource(R.string.pl_mode_desc, t.name, label)
    Box(
        Modifier.widthIn(min = 88.dp).height(40.dp)
            .graphicsLayer { scaleX = scale.value; scaleY = scale.value }
            .clip(RoundedCornerShape(10.dp)).background(bg)
            .rowClick(enabled = enabled) { onMode(when (t.mode) { ToolMode.Auto -> ToolMode.Ask; ToolMode.Ask -> ToolMode.Off; ToolMode.Off -> ToolMode.Auto }) }
            .semantics { contentDescription = desc }
            .padding(horizontal = 12.dp),
        contentAlignment = Alignment.Center,
    ) { Text(label, style = small(13.sp, 16.sp, FontWeight.Medium), color = fg) }
}

// ---------- Журнал ----------

@Composable
internal fun PluginLog(p: PluginUi, a: PluginsActions) {
    val c = Dsh.colors
    FsView {
        if (p.log.isEmpty()) {
            FsEmpty(stringResource(R.string.pl_log_empty))
            return@FsView
        }
        FsSec(stringResource(R.string.pl_log_recent), count = p.log.size.toString())
        Gl {
            p.log.forEach { e ->
                row {
                    val (ic, tone) = when (e.status) { "err" -> DshGlyphs.X to Tone.Red; "ask" -> DshGlyphs.Shield to Tone.Warn; else -> DshGlyphs.Check to Tone.Ok }
                    Gr(
                        leading = { Gic(ic, tone) },
                        center = {
                            Text(e.tool, style = mono(13.5.sp), color = c.t1, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(e.result, style = small(), color = if (e.status == "err") c.danger else c.t3, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        },
                    ) {
                        Column(horizontalAlignment = Alignment.End) {
                            Text(e.time, style = body(14.5.sp, 19.sp), color = c.t2)
                            Text(e.duration, style = small(11.5.sp, 15.sp), color = c.t3)
                        }
                    }
                }
            }
        }
        if (p.errors > 0 || p.log.any { it.status == "err" }) {
            KBtn(stringResource(R.string.pl_fix), { a.fixWithAgent(p.id, p.log.firstOrNull { it.status == "err" }) }, Modifier.fillMaxWidth().padding(top = 12.dp), icon = DshGlyphs.Spark, height = 46.dp)
        }
    }
}

// ---------- Листы ----------

@Composable
internal fun AddSheet(onFile: () -> Unit, onLink: () -> Unit, onCreate: () -> Unit) {
    SheetTitle(stringResource(R.string.pl_install))
    SheetList {
        row { SheetItem(DshGlyphs.File, stringResource(R.string.pl_from_file), stringResource(R.string.pl_from_file_sub), onClick = onFile) }
        row { SheetItem(DshGlyphs.Link, stringResource(R.string.pl_from_link), stringResource(R.string.pl_from_link_sub), onClick = onLink) }
        row { SheetItem(DshGlyphs.Spark, stringResource(R.string.pl_create_agent), stringResource(R.string.pl_create_agent_sub), iconTint = Dsh.colors.accent, onClick = onCreate) }
    }
}

@Composable
internal fun LinkSheet(a: PluginsActions, toast: ToastState, close: () -> Unit) {
    val scope = rememberCoroutineScope()
    var link by rememberSaveable { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    val linkTitle = stringResource(R.string.pl_from_link)
    val done = stringResource(R.string.pl_link_done)
    val failed = stringResource(R.string.pl_link_failed)
    SheetTitle(linkTitle)
    Text(stringResource(R.string.pl_link_lead), style = body(14.5.sp, 21.sp), color = Dsh.colors.t2, modifier = Modifier.padding(start = 4.dp, end = 4.dp, bottom = 14.dp))
    Row(
        Modifier.fillMaxWidth().height(52.dp).clip(RoundedCornerShape(16.dp)).background(Dsh.colors.s2).padding(horizontal = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
            if (link.isEmpty()) Text(stringResource(R.string.pl_link_ph), style = body(15.sp), color = Dsh.colors.t3, maxLines = 1, overflow = TextOverflow.Ellipsis)
            BasicTextField(
                link, { if (!busy) link = it }, singleLine = true, readOnly = busy, textStyle = mono(14.sp, FontWeight.Normal).copy(color = Dsh.colors.t1),
                cursorBrush = SolidColor(Dsh.colors.accent), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, autoCorrectEnabled = false),
                modifier = Modifier.fillMaxWidth().semantics { contentDescription = linkTitle },
            )
        }
    }
    Row(Modifier.fillMaxWidth().padding(top = 14.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        KBtn(stringResource(R.string.st_cancel), close, Modifier.weight(1f), enabled = !busy)
        KBtn(
            stringResource(R.string.pl_install_short), {
                if (busy) return@KBtn
                busy = true
                scope.launch {
                    val ok = try {
                        a.installFromLink(link.trim())
                    } finally {
                        busy = false
                    }
                    if (ok) { toast.show(done); close() } else toast.show(a.installFailure() ?: failed)
                }
            },
            Modifier.weight(1f), kind = BtnKind.Primary, enabled = link.isNotBlank() && !busy, busy = busy,
        )
    }
}

@Composable
fun PluginTrustSheet(t: TrustCandidate, onCancel: () -> Unit, onTrust: () -> Unit) {
    val c = Dsh.colors
    Row(Modifier.padding(start = 4.dp, end = 4.dp, top = 2.dp, bottom = 12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        PlIc(t.letter, t.hue, big = true)
        Column {
            Text(t.name, style = display(19.sp, 24.sp), color = c.t1)
            Text(stringResource(R.string.pl_kind_native_full) + " · " + t.version, style = small(13.sp, 17.sp), color = c.t3)
        }
    }
    if (t.changed) {
        Text(stringResource(R.string.pl_trust_changed), style = body(14.sp, 21.sp, FontWeight.Medium), color = c.danger, modifier = Modifier.padding(start = 4.dp, end = 4.dp, bottom = 8.dp))
    }
    Text(stringResource(R.string.pl_trust_lead), style = body(14.sp, 21.sp), color = c.t2, modifier = Modifier.padding(start = 4.dp, end = 4.dp, bottom = 14.dp))
    Gl {
        row { Gr(stringResource(R.string.pl_package), value = t.pkg) }
        // Отпечаток целиком, по 8 байт в строке: сверить с тем, что опубликовал автор плагина.
        row {
            Column {
                Gr(stringResource(R.string.pl_cert_sha256), sub = stringResource(R.string.pl_cert_unverified))
                Text(
                    t.cert.split(':').chunked(8).joinToString("\n") { it.joinToString(":") },
                    style = mono(12.5.sp, FontWeight.Normal).copy(lineHeight = 18.sp),
                    color = c.t2,
                    modifier = Modifier.padding(start = 14.dp, end = 14.dp, bottom = 12.dp),
                )
            }
        }
    }
    if (t.perms.isNotEmpty()) {
        GLabel(stringResource(R.string.pl_requests), top = 14.dp)
        Gl {
            t.perms.forEach { perm -> row { Gr(perm.name, sub = perm.note, leading = { Gic(DshGlyphs.get(perm.icon), if (perm.icon == "globe") Tone.Warn else Tone.Plain) }) } }
        }
    }
    IconNote(DshGlyphs.Shield, stringResource(R.string.pl_trust_note), Modifier.padding(start = 4.dp, end = 4.dp, top = 12.dp))
    Row(Modifier.fillMaxWidth().padding(top = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        KBtn(stringResource(R.string.st_cancel), onCancel, Modifier.weight(1f))
        KBtn(stringResource(R.string.pl_trust), onTrust, Modifier.weight(1f), kind = BtnKind.Primary)
    }
}
