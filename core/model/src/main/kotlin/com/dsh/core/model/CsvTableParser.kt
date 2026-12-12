package com.dsh.core.model

import kotlin.math.abs

/**
 * Чистый Kotlin RFC-4180 парсер CSV/TSV с автодетектором разделителя (`,`, `;`, `\t`),
 * статистикой колонок и автоматическим подбором серии графика.
 */
object CsvTableParser {
    const val MAX_ROWS = 5_000
    const val MAX_COLUMNS = 64
    private const val MAX_SCANNED_ROWS = 100_000
    private const val MAX_CHART_POINTS = 20

    fun detectDelimiter(sample: String): Char {
        val clean = sample.removePrefix("\uFEFF").take(16_384)
        if (clean.isEmpty()) return ','

        val candidates = charArrayOf(',', ';', '\t')
        val counts = IntArray(candidates.size)
        var inQuotes = false
        var linesSeen = 0

        for (i in clean.indices) {
            val ch = clean[i]
            if (ch == '"') {
                if (inQuotes && i + 1 < clean.length && clean[i + 1] == '"') {
                    continue
                }
                inQuotes = !inQuotes
                continue
            }
            if (!inQuotes) {
                if (ch == '\n' || ch == '\r') {
                    linesSeen++
                    if (linesSeen >= 10) break
                } else {
                    for (c in candidates.indices) {
                        if (ch == candidates[c]) counts[c]++
                    }
                }
            }
        }

        var bestIdx = 0
        var bestScore = counts[0]
        for (i in 1 until candidates.size) {
            if (counts[i] > bestScore) {
                bestScore = counts[i]
                bestIdx = i
            }
        }
        return if (bestScore > 0) candidates[bestIdx] else ','
    }

    fun parse(
        text: String,
        title: String = "Table",
        preferredDelimiter: Char? = null,
        maxRows: Int = MAX_ROWS,
        maxColumns: Int = MAX_COLUMNS,
    ): DataTablePayload {
        val clean = text.removePrefix("\uFEFF")
        if (clean.isBlank()) {
            return DataTablePayload(
                title = title,
                columns = emptyList(),
                rows = emptyList(),
                totalRows = 0,
                summary = Tr.t("Empty table", "Пустая таблица"),
            )
        }

        val delimiter = preferredDelimiter ?: detectDelimiter(clean)
        val parsedRows = ArrayList<List<String>>(64)
        var totalDataRows = 0
        var header: List<String>? = null

        val rowBuffer = ArrayList<String>(16)
        val fieldBuffer = StringBuilder()
        var inQuotes = false
        var i = 0
        val len = clean.length

        fun commitField() {
            if (rowBuffer.size < maxColumns) {
                rowBuffer.add(fieldBuffer.toString())
            }
            fieldBuffer.setLength(0)
        }

        fun commitRow() {
            if (rowBuffer.size == 1 && rowBuffer[0].isBlank() && header != null && i >= len) {
                rowBuffer.clear()
                return
            }
            if (rowBuffer.all { it.isEmpty() } && rowBuffer.size <= 1) {
                rowBuffer.clear()
                return
            }
            if (header == null) {
                header = rowBuffer.mapIndexed { idx, cell ->
                    cell.trim().ifEmpty { "Col ${idx + 1}" }
                }
            } else {
                totalDataRows++
                if (parsedRows.size < maxRows) {
                    parsedRows.add(rowBuffer.toList())
                }
            }
            rowBuffer.clear()
        }

        while (i < len && totalDataRows < MAX_SCANNED_ROWS) {
            val ch = clean[i]
            if (inQuotes) {
                if (ch == '"') {
                    if (i + 1 < len && clean[i + 1] == '"') {
                        fieldBuffer.append('"')
                        i += 2
                        continue
                    } else {
                        inQuotes = false
                        i++
                        continue
                    }
                } else {
                    fieldBuffer.append(ch)
                    i++
                    continue
                }
            } else {
                when (ch) {
                    '"' -> {
                        if (fieldBuffer.isEmpty()) {
                            inQuotes = true
                        } else {
                            fieldBuffer.append(ch)
                        }
                        i++
                    }
                    delimiter -> {
                        commitField()
                        i++
                    }
                    '\r' -> {
                        commitField()
                        commitRow()
                        if (i + 1 < len && clean[i + 1] == '\n') i += 2 else i++
                    }
                    '\n' -> {
                        commitField()
                        commitRow()
                        i++
                    }
                    else -> {
                        fieldBuffer.append(ch)
                        i++
                    }
                }
            }
        }
        if (fieldBuffer.isNotEmpty() || rowBuffer.isNotEmpty()) {
            commitField()
            commitRow()
        }

        val cols = header.orEmpty()
        return buildPayload(
            title = title,
            columns = cols,
            rawRows = parsedRows,
            totalRows = totalDataRows,
        )
    }

    /** Построить [DataTablePayload] со статистикой колонок и графиком из готовых заголовков и строк. */
    fun buildPayload(
        title: String,
        columns: List<String>,
        rawRows: List<List<String>>,
        totalRows: Int = rawRows.size,
    ): DataTablePayload {
        if (columns.isEmpty()) {
            return DataTablePayload(
                title = title,
                columns = emptyList(),
                rows = emptyList(),
                totalRows = 0,
                summary = Tr.t("Empty table", "Пустая таблица"),
            )
        }
        val colCount = columns.size
        val normalizedRows = rawRows.map { row ->
            if (row.size == colCount) row
            else List(colCount) { idx -> row.getOrElse(idx) { "" } }
        }

        val stats = columns.mapIndexed { colIdx, colName ->
            computeColumnStat(colName, normalizedRows, colIdx)
        }

        val chartSeries = buildChartSeries(columns, normalizedRows, stats)
        val summary = Tr.t(
            "$totalRows rows × $colCount columns",
            "$totalRows строк × $colCount столбцов",
        )

        return DataTablePayload(
            title = title,
            columns = columns,
            rows = normalizedRows,
            totalRows = totalRows,
            stats = stats,
            summary = summary,
            chartSeries = chartSeries,
        )
    }

    private fun computeColumnStat(
        column: String,
        rows: List<List<String>>,
        colIdx: Int,
    ): DataTableColumnStat {
        var nonNull = 0
        val distinct = HashSet<String>()
        var numericCount = 0
        var minVal = Double.POSITIVE_INFINITY
        var maxVal = Double.NEGATIVE_INFINITY
        var sum = 0.0

        for (row in rows) {
            val raw = row[colIdx].trim()
            if (raw.isEmpty()) continue
            nonNull++
            distinct.add(raw)
            val num = parseNumber(raw)
            if (num != null && num.isFinite()) {
                numericCount++
                if (num < minVal) minVal = num
                if (num > maxVal) maxVal = num
                sum += num
            }
        }

        val isNumericColumn = numericCount > 0 && numericCount * 5 >= nonNull * 4
        return DataTableColumnStat(
            column = column,
            nonNullCount = nonNull,
            distinctCount = distinct.size,
            min = if (isNumericColumn) minVal else null,
            max = if (isNumericColumn) maxVal else null,
            mean = if (isNumericColumn) sum / numericCount else null,
        )
    }

    private fun buildChartSeries(
        columns: List<String>,
        rows: List<List<String>>,
        stats: List<DataTableColumnStat>,
    ): DataTableChartSeries? {
        if (rows.isEmpty()) return null
        val catIdx = stats.indexOfFirst { it.mean == null && it.nonNullCount > 0 }
        val numIdx = stats.indexOfFirst { it.mean != null }
        if (catIdx < 0 || numIdx < 0) return null

        val aggregated = LinkedHashMap<String, Double>()
        for (row in rows) {
            val label = row[catIdx].trim()
            if (label.isEmpty()) continue
            val value = parseNumber(row[numIdx].trim()) ?: continue
            if (!value.isFinite()) continue
            val prev = aggregated[label]
            if (prev == null) {
                if (aggregated.size >= MAX_CHART_POINTS) continue
                aggregated[label] = value
            } else {
                aggregated[label] = prev + value
            }
        }
        if (aggregated.isEmpty()) return null

        val labels = aggregated.keys.toList()
        val values = aggregated.values.toList()
        val kind = if (labels.size > 8 && values.any { abs(it) > 0.0 }) "line" else "bar"
        return DataTableChartSeries(
            title = "${columns[numIdx]} / ${columns[catIdx]}",
            labels = labels,
            values = values,
            kind = kind,
        )
    }

    internal fun parseNumber(raw: String): Double? {
        if (raw.isEmpty()) return null
        raw.toDoubleOrNull()?.let { return it }
        val commaCount = raw.count { it == ',' }
        val dotCount = raw.count { it == '.' }
        if (commaCount == 1 && dotCount == 0 && !raw.contains(' ')) {
            return raw.replace(',', '.').toDoubleOrNull()
        }
        return null
    }
}
