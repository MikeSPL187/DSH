package com.dsh.feature.sessions

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dsh.core.designsystem.Dsh
import com.dsh.core.designsystem.kit.DshStagePill
import com.dsh.core.designsystem.kit.small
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
 * Мгновенные оффлайн-результаты FTS4-поиска по переписке с подсветкой совпадений.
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
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        hits.forEach { hit ->
            FtsHitRow(
                hit = hit,
                onOpenHit = onOpenHit,
                sessionTitle = sessionTitles[hit.sessionId],
                surfaceColor = c.s1,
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
    val accentInk = lerp(c.t1, c.accent, 0.82f)
    val roleLabel = stringResource(
        if (hit.role.equals("USER", ignoreCase = true)) R.string.w6_dw_role_you else R.string.w6_dw_role_ai,
    )
    val annotated = remember(hit.snippet, c.accentSoft, accentInk) {
        buildFtsSnippetAnnotated(hit.snippet, c.accentSoft, accentInk)
    }
    val rowMod = Modifier
        .fillMaxWidth()
        .heightIn(min = 48.dp)
        .clip(RoundedCornerShape(13.dp))
        .then(if (surfaceColor != Color.Transparent) Modifier.background(surfaceColor) else Modifier)
        .clickable(role = Role.Button) { onOpenHit(hit) }
        .padding(horizontal = 10.dp, vertical = 8.dp)

    if (!sessionTitle.isNullOrBlank()) {
        Column(
            modifier = rowMod,
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                DshStagePill(text = roleLabel)
                Text(
                    text = sessionTitle,
                    style = small(12.5.sp, 16.sp, FontWeight.SemiBold),
                    color = c.t2,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
            }
            Text(
                text = annotated,
                style = small(13.sp, 17.sp),
                color = c.t1,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
            )
        }
    } else {
        Row(
            modifier = rowMod,
            verticalAlignment = Alignment.Top,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            DshStagePill(text = roleLabel)
            Text(
                text = annotated,
                style = small(13.sp, 17.sp),
                color = c.t1,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
        }
    }
}
