package com.dsh.feature.chat

import android.graphics.BitmapFactory
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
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
import com.dsh.core.designsystem.DshSegmented
import com.dsh.core.designsystem.kit.DshStagePill
import com.dsh.core.model.DataTableChartSeries
import com.dsh.core.model.DataTablePayload
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.max

internal enum class TableSortDir { NONE, ASC, DESC }

private const val MAX_VISIBLE_TABLE_ROWS = 200

private data class SortKeyRow(
    val row: List<String>,
    val text: String,
    val number: Double?,
)

/**
 * Чистая функция фильтрации и сортировки строк таблицы (с предвычислением ключей `O(R)` до `sortedWith`, `OPT-21`).
 */
internal fun filterAndSortTableRows(
    rows: List<List<String>>,
    filterQuery: String,
    sortColumn: Int?,
    sortDir: TableSortDir,
): List<List<String>> {
    val needle = filterQuery.trim()
    val filtered = if (needle.isEmpty()) {
        rows
    } else {
        rows.filter { row -> row.any { cell -> cell.contains(needle, ignoreCase = true) } }
    }
    if (sortColumn == null || sortDir == TableSortDir.NONE) return filtered
    val keyed = ArrayList<SortKeyRow>(filtered.size)
    for (row in filtered) {
        val trimmed = row.getOrNull(sortColumn).orEmpty().trim()
        val num = if (trimmed.isNotEmpty()) trimmed.replace(',', '.').toDoubleOrNull() else null
        keyed += SortKeyRow(row = row, text = trimmed, number = num)
    }
    val asc = sortDir == TableSortDir.ASC
    keyed.sortWith { a, b ->
        val cmp = if (a.number != null && b.number != null) {
            a.number.compareTo(b.number)
        } else {
            a.text.compareTo(b.text, ignoreCase = true)
        }
        if (asc) cmp else -cmp
    }
    return keyed.map { it.row }
}

/**
 * Интерактивная карточка [DataTablePayload]: сортировка столбцов, фильтр, сводная статистика,
 * вкладка «График» (PNG или нативный Compose bar/line график) и подсказка Linux/Python.
 */
@Composable
fun DataTableView(
    payload: DataTablePayload,
    modifier: Modifier = Modifier,
    needsLinuxPython: Boolean = false,
    onInstallLinux: (() -> Unit)? = null,
) {
    val c = Dsh.colors
    val shape = RoundedCornerShape(18.dp)
    var tab by remember(payload.title) { mutableIntStateOf(0) }
    var filterQuery by remember(payload.title) { mutableStateOf("") }
    var sortCol by remember(payload.title) { mutableStateOf<Int?>(null) }
    var sortDir by remember(payload.title) { mutableStateOf(TableSortDir.NONE) }
    val hasChart = !payload.chartImagePath.isNullOrBlank() || payload.chartSeries != null

    val visibleRows = remember(payload.rows, filterQuery, sortCol, sortDir) {
        filterAndSortTableRows(payload.rows, filterQuery, sortCol, sortDir).take(MAX_VISIBLE_TABLE_ROWS)
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = 6.dp)
            .clip(shape)
            .background(c.s1)
            .border(1.dp, c.line, shape)
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = payload.title.ifBlank { stringResource(R.string.w6_table_tab_table) },
                style = ckDisplay(16.sp, 21.sp),
                color = c.t1,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            DshStagePill(text = stringResource(R.string.w6_table_rows_count, payload.totalRows))
        }
        if (payload.summary.isNotBlank()) {
            Text(payload.summary, style = ckBody(13.sp, 18.sp), color = c.t2)
        }
        if (needsLinuxPython && onInstallLinux != null) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(c.warnSoft)
                    .padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(stringResource(R.string.w6_table_needs_linux), style = ckBody(13.sp, 18.sp), color = c.t1)
                DshButton(
                    text = stringResource(R.string.w6_table_install_linux),
                    onClick = onInstallLinux,
                    icon = DshGlyphs.Term,
                    kind = DshButtonKind.Primary,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
        if (hasChart) {
            DshSegmented(
                options = listOf(stringResource(R.string.w6_table_tab_table), stringResource(R.string.w6_table_tab_chart)),
                selected = tab,
                onSelect = { tab = it },
            )
        }

        if (tab == 0 || !hasChart) {
            val filterHint = stringResource(R.string.w6_table_filter)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 40.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(c.s2)
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(DshGlyphs.Search, null, tint = c.t3, modifier = Modifier.size(16.dp))
                Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                    if (filterQuery.isEmpty()) Text(filterHint, style = ckBody(13.5.sp), color = c.t3, maxLines = 1)
                    BasicTextField(
                        value = filterQuery,
                        onValueChange = { filterQuery = it },
                        singleLine = true,
                        textStyle = ckBody(13.5.sp).copy(color = c.t1),
                        cursorBrush = SolidColor(c.accent),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                if (filterQuery.isNotEmpty()) {
                    Box(
                        modifier = Modifier
                            .size(40.dp)
                            .clip(CircleShape)
                            .clickable(role = Role.Button) { filterQuery = "" },
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(DshGlyphs.X, null, tint = c.t3, modifier = Modifier.size(16.dp))
                    }
                }
            }
            if (payload.stats.isNotEmpty()) {
                Row(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    payload.stats.take(6).forEach { st ->
                        val statLabel = if (st.mean != null) {
                            "${st.column}: μ=${String.format(java.util.Locale.US, "%.2f", st.mean)}"
                        } else {
                            "${st.column}: ${st.distinctCount} uniq"
                        }
                        DshStagePill(text = statLabel)
                    }
                }
            }
            val hScroll = rememberScrollState()
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .border(1.dp, c.line, RoundedCornerShape(14.dp)),
            ) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .background(c.s2)
                        .horizontalScroll(hScroll),
                ) {
                    payload.columns.forEachIndexed { colIdx, colName ->
                        val marker = when {
                            sortCol != colIdx -> ""
                            sortDir == TableSortDir.ASC -> " ↑"
                            sortDir == TableSortDir.DESC -> " ↓"
                            else -> ""
                        }
                        Row(
                            modifier = Modifier
                                .width(124.dp)
                                .heightIn(min = 40.dp)
                                .clickable(role = Role.Button) {
                                    if (sortCol != colIdx) {
                                        sortCol = colIdx
                                        sortDir = TableSortDir.ASC
                                    } else {
                                        sortDir = when (sortDir) {
                                            TableSortDir.NONE -> TableSortDir.ASC
                                            TableSortDir.ASC -> TableSortDir.DESC
                                            TableSortDir.DESC -> TableSortDir.NONE
                                        }
                                        if (sortDir == TableSortDir.NONE) sortCol = null
                                    }
                                }
                                .padding(horizontal = 10.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = colName + marker,
                                style = ckBody(13.sp, 17.sp, FontWeight.SemiBold),
                                color = if (sortCol == colIdx) c.accent else c.t2,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 316.dp),
                ) {
                    itemsIndexed(
                        items = visibleRows,
                        key = { idx, _ -> idx },
                        contentType = { _, _ -> "table-row" },
                    ) { rowIdx, row ->
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .background(if (rowIdx % 2 == 1) c.s2.copy(alpha = 0.45f) else c.s1)
                                .horizontalScroll(hScroll),
                        ) {
                            payload.columns.indices.forEach { colIdx ->
                                Text(
                                    text = row.getOrElse(colIdx) { "" },
                                    style = ckBody(13.sp, 17.sp),
                                    color = c.t1,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier
                                        .width(124.dp)
                                        .padding(horizontal = 10.dp, vertical = 8.dp),
                                )
                            }
                        }
                    }
                }
            }
            if (payload.totalRows > visibleRows.size && filterQuery.isBlank()) {
                Text(
                    text = stringResource(R.string.w6_table_truncated, visibleRows.size, payload.totalRows),
                    style = ckBody(12.sp, 16.sp),
                    color = c.t3,
                )
            }
        } else {
            DataChartPanel(chartImagePath = payload.chartImagePath, chartSeries = payload.chartSeries)
        }
    }
}

@Composable
private fun DataChartPanel(chartImagePath: String?, chartSeries: DataTableChartSeries?) {
    val c = Dsh.colors
    var bmp by remember(chartImagePath) { mutableStateOf<ImageBitmap?>(null) }
    LaunchedEffect(chartImagePath) {
        if (chartImagePath.isNullOrBlank()) return@LaunchedEffect
        bmp = withContext(Dispatchers.IO) {
            runCatching { BitmapFactory.decodeFile(chartImagePath)?.asImageBitmap() }.getOrNull()
        }
    }
    val img = bmp
    if (img != null) {
        Image(
            bitmap = img,
            contentDescription = chartSeries?.title,
            contentScale = ContentScale.Fit,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 180.dp, max = 300.dp)
                .clip(RoundedCornerShape(14.dp))
                .background(c.s2),
        )
    } else if (chartSeries != null && chartSeries.values.isNotEmpty()) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(14.dp))
                .background(c.s2)
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (chartSeries.title.isNotBlank()) {
                Text(chartSeries.title, style = ckBody(13.5.sp, 17.sp, FontWeight.SemiBold), color = c.t1)
            }
            val vals = chartSeries.values.take(24)
            val maxVal = vals.maxOf { kotlin.math.abs(it) }.coerceAtLeast(1e-6)
            Canvas(Modifier.fillMaxWidth().height(160.dp)) {
                val n = vals.size.coerceAtLeast(1)
                val stepW = size.width / n
                drawLine(c.line, Offset(0f, size.height - 2f), Offset(size.width, size.height - 2f), strokeWidth = 2f)
                if (chartSeries.kind.equals("line", ignoreCase = true) && vals.size >= 2) {
                    val path = Path()
                    vals.forEachIndexed { idx, v ->
                        val x = idx * stepW + stepW / 2f
                        val y = size.height - 8f - ((v / maxVal).toFloat().coerceIn(0f, 1f) * (size.height - 16f))
                        if (idx == 0) path.moveTo(x, y) else path.lineTo(x, y)
                        drawCircle(c.accent, radius = 5f, center = Offset(x, y))
                    }
                    drawPath(path, c.accent, style = Stroke(width = 4f))
                } else {
                    vals.forEachIndexed { idx, v ->
                        val barH = ((max(0.0, v) / maxVal).toFloat().coerceIn(0f, 1f) * (size.height - 12f))
                        val barW = (stepW * 0.65f).coerceAtLeast(6f)
                        val x = idx * stepW + (stepW - barW) / 2f
                        drawRect(c.accent, topLeft = Offset(x, size.height - 2f - barH), size = Size(barW, barH))
                    }
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                chartSeries.labels.take(12).forEachIndexed { idx, label ->
                    val v = chartSeries.values.getOrNull(idx)
                    Text(
                        text = if (v != null) "$label: ${String.format(java.util.Locale.US, "%.1f", v)}" else label,
                        style = ckBody(11.5.sp, 15.sp),
                        color = c.t2,
                    )
                }
            }
        }
    } else {
        Text(stringResource(R.string.w6_table_no_chart), style = ckBody(13.sp), color = c.t3)
    }
}

/** Компактная карточка-приглашение установить или запустить Linux для анализа PDF/Python без таблицы. */
@Composable
fun LinuxDataInterpreterBanner(
    onInstallLinux: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val c = Dsh.colors
    val shape = RoundedCornerShape(16.dp)
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = 8.dp)
            .clip(shape)
            .background(c.s1)
            .border(1.dp, c.line, shape)
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(
            text = stringResource(R.string.w6_table_needs_linux),
            style = ckBody(13.5.sp, 19.sp),
            color = c.t2,
        )
        DshButton(
            text = stringResource(R.string.w6_table_install_linux),
            onClick = onInstallLinux,
            kind = DshButtonKind.Primary,
            icon = DshGlyphs.Term,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}
