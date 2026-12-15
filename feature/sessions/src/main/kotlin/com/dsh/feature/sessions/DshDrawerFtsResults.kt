package com.dsh.feature.sessions

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import com.dsh.core.designsystem.Dsh
import com.dsh.core.designsystem.DshButton
import com.dsh.core.designsystem.DshButtonKind
import com.dsh.core.designsystem.DshCircleBadge
import com.dsh.core.designsystem.DshGlyphs
import com.dsh.core.designsystem.DshSpace
import com.dsh.core.designsystem.DshTag
import com.dsh.core.model.FtsSearchHit

internal const val FTS_HIGHLIGHT_OPEN: Char = '\uE000'
internal const val FTS_HIGHLIGHT_CLOSE: Char = '\uE001'

/**
 * Разбирает сниппет SQLite FTS4 с маркерами PUA (`\uE000...\uE001`) — либо, для обратной
 * совместимости со старым SQL-запросом, с маркерами `«...»` — на сегменты `(текст, подсвечен ли)`.
 */
internal fun parseFtsHighlightSegments(snippet: String): List<Pair<String, Boolean>> {
    if (snippet.isEmpty()) return emptyList()
    val usePua = snippet.indexOf(FTS_HIGHLIGHT_OPEN) >= 0
    val openChar = if (usePua) FTS_HIGHLIGHT_OPEN else '«'
    val closeChar = if (usePua) FTS_HIGHLIGHT_CLOSE else '»'
    val result = ArrayList<Pair<String, Boolean>>()
    var idx = 0
    while (idx < snippet.length) {
        val open = snippet.indexOf(openChar, idx)
        if (open < 0) {
            result += snippet.substring(idx) to false
            break
        }
        if (open > idx) {
            result += snippet.substring(idx, open) to false
        }
        val close = snippet.indexOf(closeChar, open + 1)
        if (close < 0) {
            result += snippet.substring(open) to false
            break
        }
        // Защита от ««слово»» в режиме «...»: внешнюю « оставляем обычным текстом.
        if (!usePua && open + 1 < close && snippet[open + 1] == openChar) {
            result += openChar.toString() to false
            idx = open + 1
            continue
        }
        val inner = snippet.substring(open + 1, close)
        if (inner.isNotEmpty()) result += inner to true
        idx = close + 1
    }
    return result
}

internal fun buildFtsSnippetAnnotated(
    snippet: String,
    accentSoft: Color,
    accentInk: Color,
): AnnotatedString = buildAnnotatedString {
    parseFtsHighlightSegments(snippet).forEach { (part, highlighted) ->
        if (highlighted) {
            withStyle(SpanStyle(background = accentSoft, color = accentInk, fontWeight = FontWeight.SemiBold)) {
                append(part)
            }
        } else {
            append(part)
        }
    }
}

/**
 * Мгновенные оффлайн-результаты FTS4-поиска по переписке с подсветкой совпадений (`04-3`).
 */
@Composable
fun DshDrawerFtsResults(
    hits: List<FtsSearchHit>,
    onOpenHit: (FtsSearchHit) -> Unit,
    modifier: Modifier = Modifier,
    sessionTitles: Map<String, String> = emptyMap(),
) {
    if (hits.isEmpty()) return
    val c = Dsh.colors
    Column(modifier = modifier.fillMaxWidth()) {
        hits.forEachIndexed { idx, hit ->
            if (idx > 0) Box(Modifier.fillMaxWidth().height(1.dp).background(c.line))
            FtsHitRow(
                hit = hit,
                onOpenHit = onOpenHit,
                sessionTitle = sessionTitles[hit.sessionId],
            )
        }
    }
}

@Composable
internal fun FtsHitRow(
    hit: FtsSearchHit,
    onOpenHit: (FtsSearchHit) -> Unit,
    sessionTitle: String? = null,
    surfaceColor: Color = Color.Transparent,
) {
    val c = Dsh.colors
    val roleLabel = stringResource(
        if (hit.role.equals("USER", ignoreCase = true)) R.string.w6_dw_role_you else R.string.w6_dw_role_ai,
    )
    val annotated = remember(hit.snippet, c.blueSoft, c.accent) {
        buildFtsSnippetAnnotated(hit.snippet, c.blueSoft, c.accent)
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = DshSpace.rowMin)
            .then(if (surfaceColor != Color.Transparent) Modifier.background(surfaceColor) else Modifier)
            .clickable(role = Role.Button) { onOpenHit(hit) }
            .padding(vertical = 12.dp),
        verticalAlignment = Alignment.Top,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Icon(
            imageVector = DshGlyphs.MsgSquare,
            contentDescription = null,
            tint = c.soft,
            modifier = Modifier.padding(top = 2.dp).size(20.dp),
        )
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (!sessionTitle.isNullOrBlank()) {
                    Text(
                        text = sessionTitle,
                        style = Dsh.type.rowTitle,
                        color = c.ink,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                }
                DshTag(text = roleLabel, bg = c.low, ink = c.soft)
            }
            Text(
                text = annotated,
                style = Dsh.type.footnote,
                color = c.muted,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/**
 * Единое пустое состояние поиска «Ничего не найдено» (`75-4` Дизайн-системы 2.0):
 * круглый кобальтовый значок `42dp`, заголовок, подсказка и Ghost-кнопка «Очистить поиск».
 */
@Composable
fun DshNoMatchesView(
    onClear: () -> Unit,
    modifier: Modifier = Modifier,
    title: String = stringResource(R.string.dw2_no_matches_title),
    subtitle: String = stringResource(R.string.dw2_no_matches_body),
    clearLabel: String = stringResource(R.string.dw2_no_matches_clear),
) {
    val c = Dsh.colors
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 28.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        DshCircleBadge(size = 42.dp, bg = c.blueSoft, ink = c.accent) {
            Icon(
                imageVector = DshGlyphs.Search,
                contentDescription = null,
                tint = c.accent,
                modifier = Modifier.size(20.dp),
            )
        }
        Spacer(Modifier.height(2.dp))
        Text(
            text = title,
            style = Dsh.type.title,
            color = c.ink,
            textAlign = TextAlign.Center,
        )
        Text(
            text = subtitle,
            style = Dsh.type.body,
            color = c.muted,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(6.dp))
        DshButton(
            text = clearLabel,
            onClick = onClear,
            kind = DshButtonKind.Ghost,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}
