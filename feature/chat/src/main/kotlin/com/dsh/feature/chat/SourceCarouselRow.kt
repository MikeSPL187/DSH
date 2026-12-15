package com.dsh.feature.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dsh.core.designsystem.Dsh
import com.dsh.core.designsystem.DshButton
import com.dsh.core.designsystem.DshButtonKind
import com.dsh.core.designsystem.DshGlyphs
import com.dsh.core.designsystem.DshSheetTitle
import com.dsh.core.designsystem.kit.DshCitationBadge
import com.dsh.core.designsystem.pressScale
import com.dsh.core.model.CitationSource

/**
 * Горизонтальная карусель карточек источников (210 dp, домен, заголовок, сниппет, тап >= 40 dp).
 */
@Composable
fun SourceCarouselRow(
    sources: List<CitationSource>,
    onOpenSourceUrl: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (sources.isEmpty()) return
    val c = Dsh.colors
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(top = 8.dp, bottom = 4.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Icon(DshGlyphs.Globe, contentDescription = null, tint = c.muted, modifier = Modifier.size(14.dp))
            Text(
                text = stringResource(R.string.w6_sources_title),
                style = ckBody(12.5.sp, 16.sp, FontWeight.Medium),
                color = c.muted,
            )
        }
        LazyRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            contentPadding = PaddingValues(end = 8.dp),
        ) {
            itemsIndexed(sources, key = { idx, source -> "${idx}_${source.index}_${source.url}" }) { _, source ->
                SourceCard(source = source, onClick = {
                    if (source.url.isNotBlank()) onOpenSourceUrl(source.url)
                })
            }
        }
    }
}

@Composable
private fun SourceCard(
    source: CitationSource,
    onClick: () -> Unit,
) {
    val c = Dsh.colors
    val hasUrl = source.url.isNotBlank()
    val ia = remember { MutableInteractionSource() }
    val shape = RoundedCornerShape(16.dp)
    Column(
        modifier = Modifier
            .width(210.dp)
            .heightIn(min = 96.dp)
            .then(if (hasUrl) Modifier.pressScale(ia, 0.97f) else Modifier)
            .clip(shape)
            .background(c.bg)
            .border(1.dp, c.line, shape)
            .clickable(ia, ripple(), enabled = hasUrl, role = Role.Button, onClick = onClick)
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            DshCitationBadge(index = source.index)
            Text(
                text = source.domain.ifBlank { source.url },
                style = ckBody(12.sp, 15.sp, FontWeight.Medium),
                color = c.muted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            if (!source.fetchedOk) {
                Box(
                    Modifier
                        .size(6.dp)
                        .clip(CircleShape)
                        .background(c.warn),
                )
            }
        }
        Text(
            text = source.title.ifBlank { source.domain.ifBlank { source.url } },
            style = ckBody(13.5.sp, 18.sp, FontWeight.Medium),
            color = c.ink,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        if (source.snippet.isNotBlank()) {
            Text(
                text = source.snippet,
                style = ckBody(12.sp, 16.sp),
                color = c.soft,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/**
 * Компактный лист превью источника при нажатии на сноску `[1]` в ответе.
 */
@Composable
fun ColumnScope.SourceDetailSheetBody(
    source: CitationSource,
    onOpenUrl: (String) -> Unit,
    onClose: () -> Unit,
) {
    val c = Dsh.colors
    DshSheetTitle(source.title.ifBlank { source.domain.ifBlank { "[${source.index}]" } })
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        DshCitationBadge(index = source.index)
        Text(
            text = source.domain.ifBlank { source.url },
            style = ckBody(13.sp, 18.sp, FontWeight.Medium),
            color = c.soft,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
    }
    if (source.snippet.isNotBlank()) {
        Spacer(Modifier.height(10.dp))
        Text(
            text = source.snippet,
            style = ckBody(14.sp, 20.sp),
            color = c.ink,
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(14.dp))
                .background(c.low)
                .padding(12.dp),
        )
    } else if (!source.fetchedOk) {
        Spacer(Modifier.height(8.dp))
        Text(
            text = stringResource(R.string.w6_source_fetch_failed),
            style = ckBody(13.sp, 18.sp),
            color = c.warn,
            modifier = Modifier.padding(horizontal = 4.dp),
        )
    }
    if (source.url.isNotBlank()) {
        Spacer(Modifier.height(10.dp))
        Text(
            text = source.url,
            style = ckMono(12.sp, 16.sp),
            color = c.muted,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 4.dp),
        )
        Spacer(Modifier.height(14.dp))
        DshButton(
            text = stringResource(R.string.w6_source_open_browser),
            onClick = { onClose(); onOpenUrl(source.url) },
            icon = DshGlyphs.Globe,
            kind = DshButtonKind.Primary,
            modifier = Modifier.fillMaxWidth(),
            big = true,
        )
    }
}
