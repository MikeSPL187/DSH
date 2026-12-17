package com.dsh.feature.settings.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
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
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dsh.core.designsystem.Dsh
import com.dsh.core.designsystem.DshBox
import com.dsh.core.designsystem.DshButton
import com.dsh.core.designsystem.DshButtonKind
import com.dsh.core.designsystem.DshCodeBlock
import com.dsh.core.designsystem.DshGlyphs
import com.dsh.core.designsystem.DshMotion
import com.dsh.core.designsystem.DshNote
import com.dsh.core.designsystem.DshNoteKind
import com.dsh.core.designsystem.DshSpace
import com.dsh.core.designsystem.DshTag
import com.dsh.core.designsystem.kit.BtnKind
import com.dsh.core.designsystem.kit.FsEmpty
import com.dsh.core.designsystem.kit.FsSec
import com.dsh.core.designsystem.kit.FsView
import com.dsh.core.designsystem.kit.GLabel
import com.dsh.core.designsystem.kit.Gic
import com.dsh.core.designsystem.kit.Gl
import com.dsh.core.designsystem.kit.Gr
import com.dsh.core.designsystem.kit.IconNote
import com.dsh.core.designsystem.kit.KBtn
import com.dsh.core.designsystem.kit.PlIc
import com.dsh.core.designsystem.kit.SheetItem
import com.dsh.core.designsystem.kit.SheetList
import com.dsh.core.designsystem.kit.SheetTitle
import com.dsh.core.designsystem.kit.ToastState
import com.dsh.core.designsystem.kit.Tone
import com.dsh.core.designsystem.kit.body
import com.dsh.core.designsystem.kit.display
import com.dsh.core.designsystem.kit.mono
import com.dsh.core.designsystem.kit.rowClick
import com.dsh.core.designsystem.kit.small
import com.dsh.feature.settings.R
import kotlinx.coroutines.launch

@Composable
internal fun Kv(text: String, color: Color = Dsh.colors.soft) {
    Text(text, style = mono(12.5.sp, FontWeight.Normal), color = color, maxLines = 1, overflow = TextOverflow.Ellipsis)
}

/** Быстрое действие `.pd-quick button`: 58 dp, иконка акцентом над подписью. */
@Composable
internal fun Quick(icon: ImageVector, label: String, modifier: Modifier, onClick: () -> Unit) {
    val shape = RoundedCornerShape(DshSpace.buttonRadius)
    Column(
        modifier
            .height(58.dp)
            .clip(shape)
            .background(Dsh.colors.low)
            .border(1.dp, Dsh.colors.line, shape)
            .rowClick(onClick = onClick),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterVertically),
    ) {
        Icon(icon, null, tint = Dsh.colors.accent, modifier = Modifier.size(18.dp))
        Text(label, style = small(12.5.sp, 16.sp, FontWeight.Medium), color = Dsh.colors.ink, maxLines = 1)
    }
}

/** Кнопка режима `.mode`: нажатие переключает «Сразу» → «Спросит» → «Выкл.». */
@Composable
internal fun ModeChip(t: PluginTool, enabled: Boolean, onMode: (ToolMode) -> Unit) {
    val c = Dsh.colors
    val (bg, fg, label) = when (t.mode) {
        ToolMode.Auto -> Triple(c.greenSoft, c.ok, stringResource(R.string.pl_mode_auto))
        ToolMode.Ask -> Triple(c.amberSoft, c.warn, stringResource(R.string.pl_mode_ask))
        ToolMode.Off -> Triple(c.low, c.muted, stringResource(R.string.pl_mode_off))
    }
    val scale = remember { Animatable(1f) }
    LaunchedEffect(t.mode) { scale.snapTo(0.88f); scale.animateTo(1f, DshMotion.lively()) }
    val desc = stringResource(R.string.pl_mode_desc, t.name, label)
    Box(
        Modifier
            .widthIn(min = 88.dp)
            .height(40.dp)
            .graphicsLayer { scaleX = scale.value; scaleY = scale.value }
            .clip(RoundedCornerShape(DshSpace.chipRadius))
            .background(bg)
            .rowClick(enabled = enabled) {
                onMode(
                    when (t.mode) {
                        ToolMode.Auto -> ToolMode.Ask
                        ToolMode.Ask -> ToolMode.Off
                        ToolMode.Off -> ToolMode.Auto
                    },
                )
            }
            .semantics { contentDescription = desc }
            .padding(horizontal = 12.dp),
        contentAlignment = Alignment.Center,
    ) { Text(label, style = small(13.sp, 16.sp, FontWeight.Medium), color = fg) }
}

// ---------- Журнал ----------

@Composable
internal fun PluginLog(
    p: PluginUi,
    a: PluginsActions,
    onOpenCall: (PluginCall) -> Unit = {},
) {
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
                    val (ic, tone) = when (e.status) {
                        "err" -> DshGlyphs.X to Tone.Red
                        "ask" -> DshGlyphs.Shield to Tone.Warn
                        else -> DshGlyphs.Check to Tone.Ok
                    }
                    Gr(
                        leading = { Gic(ic, tone) },
                        onClick = { onOpenCall(e) },
                        center = {
                            Text(e.tool, style = mono(13.5.sp), color = c.ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(e.result, style = small(), color = if (e.status == "err") c.danger else c.muted, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        },
                    ) {
                        Column(horizontalAlignment = Alignment.End) {
                            Text(e.time, style = body(14.sp, 18.sp), color = c.soft)
                            Text(e.duration, style = small(11.5.sp, 15.sp), color = c.muted)
                        }
                    }
                }
            }
        }
        if (p.errors > 0 || p.log.any { it.status == "err" }) {
            KBtn(
                text = stringResource(R.string.pl_fix),
                onClick = { a.fixWithAgent(p.id, p.log.firstOrNull { it.status == "err" }) },
                modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
                icon = DshGlyphs.Spark,
            )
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
    Text(stringResource(R.string.pl_link_lead), style = Dsh.type.callout, color = Dsh.colors.soft, modifier = Modifier.padding(start = 2.dp, end = 2.dp, bottom = 14.dp))
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = DshSpace.inputHeight)
            .clip(RoundedCornerShape(DshSpace.inputRadius))
            .background(Dsh.colors.low)
            .border(1.dp, Dsh.colors.line, RoundedCornerShape(DshSpace.inputRadius))
            .padding(horizontal = 15.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
            if (link.isEmpty()) Text(stringResource(R.string.pl_link_ph), style = Dsh.type.body, color = Dsh.colors.muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
            BasicTextField(
                link,
                { if (!busy) link = it },
                singleLine = true,
                readOnly = busy,
                textStyle = mono(14.sp, FontWeight.Normal).copy(color = Dsh.colors.ink),
                cursorBrush = SolidColor(Dsh.colors.accent),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, autoCorrectEnabled = false),
                modifier = Modifier.fillMaxWidth().semantics { contentDescription = linkTitle },
            )
        }
    }
    Row(Modifier.fillMaxWidth().padding(top = 14.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        KBtn(stringResource(R.string.st_cancel), close, Modifier.weight(1f), enabled = !busy)
        KBtn(
            stringResource(R.string.pl_install_short),
            {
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
            Modifier.weight(1f),
            kind = BtnKind.Primary,
            enabled = link.isNotBlank() && !busy,
            busy = busy,
        )
    }
}

/** Лист подтверждения обновления плагина (`49-3`): разница версий, changelog и права. */
@Composable
internal fun PluginUpdateConfirmSheet(
    plugin: PluginUi,
    a: PluginsActions,
    toast: ToastState,
    onClose: () -> Unit,
) {
    val c = Dsh.colors
    val scope = rememberCoroutineScope()
    var updating by remember { mutableStateOf(false) }
    val nextVersion = plugin.update ?: plugin.version
    val updatedMsg = stringResource(R.string.pl_updated, plugin.name, nextVersion)
    val failedMsg = stringResource(R.string.pl_failed)

    SheetTitle(stringResource(R.string.pl_update_sheet_title))
    DshBox {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            PlIc(plugin.letter, plugin.hue, big = true)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(plugin.name, style = Dsh.type.itemTitle, color = c.ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(stringResource(R.string.pl_update_versions, plugin.version, nextVersion), style = mono(13.sp), color = c.accent)
            }
        }
        if (!plugin.changelog.isNullOrBlank()) {
            Text(plugin.changelog, style = Dsh.type.callout, color = c.soft)
        }
    }
    if (plugin.perms.isNotEmpty()) {
        GLabel(stringResource(R.string.pl_update_perms_title), top = 12.dp)
        Gl {
            plugin.perms.forEach { perm ->
                row {
                    Gr(perm.name, sub = perm.note, leading = { Gic(DshGlyphs.get(perm.icon)) }, value = perm.value)
                }
            }
        }
    }
    Row(Modifier.fillMaxWidth().padding(top = 16.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        KBtn(stringResource(R.string.st_cancel), onClose, Modifier.weight(1f), enabled = !updating)
        KBtn(
            text = stringResource(R.string.pl_update),
            onClick = {
                if (updating) return@KBtn
                updating = true
                scope.launch {
                    val ok = try {
                        a.update(plugin.id)
                    } finally {
                        updating = false
                    }
                    toast.show(if (ok) updatedMsg else failedMsg)
                    if (ok) onClose()
                }
            },
            modifier = Modifier.weight(1f),
            kind = BtnKind.Primary,
            enabled = !updating,
            busy = updating,
        )
    }
}

/** Лист подробностей вызова плагина (`27-3`): `DshCodeBlock` с результатом и кнопкой исправления. */
@Composable
internal fun PluginCallDetailSheet(
    pluginName: String,
    pluginId: String,
    call: PluginCall,
    a: PluginsActions,
    onClose: () -> Unit,
) {
    val c = Dsh.colors
    val isErr = call.status == "err"
    SheetTitle(stringResource(R.string.pl_call_detail_title))
    DshBox {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(call.tool, style = mono(14.sp, FontWeight.SemiBold), color = c.ink, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            DshTag(
                text = call.status.uppercase(),
                bg = when (call.status) {
                    "err" -> c.redSoft
                    "ask" -> c.amberSoft
                    else -> c.greenSoft
                },
                ink = when (call.status) {
                    "err" -> c.danger
                    "ask" -> c.warn
                    else -> c.ok
                },
            )
        }
        Text("$pluginName · ${call.time} · ${call.duration}", style = Dsh.type.footnote, color = c.muted)
    }
    Spacer(Modifier.height(10.dp))
    DshCodeBlock(
        code = call.result.ifBlank { "{}" },
        title = stringResource(R.string.pl_call_output_label),
        language = "json",
    )
    if (isErr) {
        val fixLabel = stringResource(R.string.pl_fix)
        val doneLabel = stringResource(R.string.st_done)
        AdaptiveButtonPair(
            firstLabel = fixLabel,
            secondLabel = doneLabel,
            modifier = Modifier.padding(top = 16.dp),
            firstHasIcon = true,
            spacing = 10.dp,
            first = { mod -> KBtn(fixLabel, { a.fixWithAgent(pluginId, call); onClose() }, mod, kind = BtnKind.Primary, icon = DshGlyphs.Spark) },
            second = { mod -> KBtn(doneLabel, onClose, mod, kind = BtnKind.Surface) },
        )
    } else {
        KBtn(stringResource(R.string.st_done), onClose, Modifier.fillMaxWidth().padding(top = 16.dp), kind = BtnKind.Primary)
    }
}

/** Лист заблокированного / несовместимого плагина (`27-4`). */
@Composable
internal fun PluginBlockedSheet(
    plugin: PluginUi,
    onUninstall: () -> Unit,
    onReinstall: () -> Unit,
    onClose: () -> Unit,
) {
    SheetTitle(stringResource(R.string.pl_blocked_sheet_title))
    DshNote(
        text = if (!plugin.compatible) {
            plugin.compat ?: stringResource(R.string.pl_blocked_incompat)
        } else {
            stringResource(R.string.pl_sig_changed_text, plugin.trustedAt ?: "—")
        },
        kind = DshNoteKind.Danger,
    )
    Row(Modifier.fillMaxWidth().padding(top = 16.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        DshButton(stringResource(R.string.pl_delete_short), { onUninstall(); onClose() }, Modifier.weight(1f), kind = DshButtonKind.Danger)
        KBtn(stringResource(R.string.pl_reinstall), onReinstall, Modifier.weight(1f), kind = BtnKind.Surface)
    }
}

@Composable
fun PluginTrustSheet(t: TrustCandidate, onCancel: () -> Unit, onTrust: () -> Unit) {
    val c = Dsh.colors
    Row(Modifier.padding(start = 2.dp, end = 2.dp, top = 2.dp, bottom = 12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        PlIc(t.letter, t.hue, big = true)
        Column {
            Text(t.name, style = display(19.sp, 24.sp), color = c.ink)
            Text(stringResource(R.string.pl_kind_native_full) + " · " + t.version, style = small(13.sp, 17.sp), color = c.muted)
        }
    }
    if (t.changed) {
        DshNote(text = stringResource(R.string.pl_trust_changed), kind = DshNoteKind.Danger, modifier = Modifier.padding(bottom = 10.dp))
    }
    Text(stringResource(R.string.pl_trust_lead), style = Dsh.type.callout, color = c.soft, modifier = Modifier.padding(start = 2.dp, end = 2.dp, bottom = 14.dp))
    Gl {
        row { Gr(stringResource(R.string.pl_package), value = t.pkg) }
        row {
            Column {
                Gr(stringResource(R.string.pl_cert_sha256), sub = stringResource(R.string.pl_cert_unverified))
                Text(
                    t.cert.split(':').chunked(8).joinToString("\n") { it.joinToString(":") },
                    style = mono(12.5.sp, FontWeight.Normal).copy(lineHeight = 18.sp),
                    color = c.soft,
                    modifier = Modifier.padding(bottom = 12.dp),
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
    IconNote(DshGlyphs.Shield, stringResource(R.string.pl_trust_note), Modifier.padding(top = 12.dp))
    Row(Modifier.fillMaxWidth().padding(top = 14.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        KBtn(stringResource(R.string.st_cancel), onCancel, Modifier.weight(1f))
        KBtn(stringResource(R.string.pl_trust), onTrust, Modifier.weight(1f), kind = BtnKind.Primary)
    }
}

@Composable
internal fun EmptyInstalled(onAdd: () -> Unit) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 28.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.size(56.dp).clip(RoundedCornerShape(DshSpace.cardRadius)).background(Dsh.colors.low), contentAlignment = Alignment.Center) {
            Icon(DshGlyphs.Puzzle, null, tint = Dsh.colors.muted, modifier = Modifier.size(26.dp))
        }
        Text(stringResource(R.string.pl_empty), style = Dsh.type.itemTitle, color = Dsh.colors.ink, modifier = Modifier.padding(top = 12.dp))
        Text(stringResource(R.string.pl_empty_sub), style = Dsh.type.footnote, color = Dsh.colors.muted, textAlign = TextAlign.Center, modifier = Modifier.padding(top = 4.dp))
        KBtn(stringResource(R.string.pl_install), onAdd, Modifier.padding(top = 14.dp), kind = BtnKind.Ghost, icon = DshGlyphs.Plus, height = 40.dp, radius = 12.dp, fontSize = 14.sp, ink = Dsh.colors.accent)
    }
}

@Composable
internal fun CatalogRow(item: CatalogUi, a: PluginsActions, toast: ToastState, onInstalled: (String) -> Unit) {
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    val done = stringResource(R.string.pl_installed_toast, item.name)
    val failed = stringResource(R.string.pl_install_failed, item.name)
    Row(
        modifier = Modifier.fillMaxWidth().heightIn(min = 64.dp).padding(vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        PlIc(item.letter, item.hue)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(item.name, style = Dsh.type.rowTitle, color = Dsh.colors.ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(item.description, style = Dsh.type.footnote, color = Dsh.colors.muted, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        KBtn(
            text = if (busy) "" else stringResource(R.string.pl_install_short),
            onClick = {
                if (busy) return@KBtn
                busy = true
                scope.launch {
                    val ok = try {
                        a.install(item.id)
                    } finally {
                        busy = false
                    }
                    if (ok) { onInstalled(item.id); toast.show(done) } else toast.show(a.installFailure() ?: failed)
                }
            },
            height = 40.dp,
            radius = 10.dp,
            fontSize = 13.5.sp,
            horizontal = 12.dp,
            ink = Dsh.colors.accent,
            busy = busy,
        )
    }
}
