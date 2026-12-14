package com.dsh.terminal

/** Цвет отрезка вывода — классы `.blk-o .d/.g/.r/.y/.b` прототипа. */
enum class Tone { Plain, Dim, Ok, Err, Warn, Pr }

/** Компактный растущий массив тонов символов строки на базе `ByteArray` (`OPT-12`, 1 байт/символ вместо `ArrayList<Tone>`). */
internal class ToneRow {
    private var bytes = ByteArray(16)
    var size: Int = 0
        private set

    operator fun get(index: Int): Tone = TONE_VALUES[bytes[index].toInt() and 0xFF]

    operator fun set(index: Int, tone: Tone) {
        bytes[index] = tone.ordinal.toByte()
    }

    fun add(tone: Tone) {
        if (size == bytes.size) {
            bytes = bytes.copyOf(bytes.size * 2)
        }
        bytes[size++] = tone.ordinal.toByte()
    }

    fun clear() {
        size = 0
    }

    fun truncate(newSize: Int) {
        if (newSize < size) size = newSize.coerceAtLeast(0)
    }

    fun toToneList(): List<Tone> {
        val count = size
        if (count == 0) return emptyList()
        val copy = bytes.copyOf(count)
        return object : AbstractList<Tone>() {
            override val size: Int get() = count
            override fun get(index: Int): Tone = TONE_VALUES[copy[index].toInt() and 0xFF]
        }
    }

    companion object {
        private val TONE_VALUES = Tone.entries.toTypedArray()
    }
}

/** Снимок одной строки терминала с её стабильным идентификатором и ревизией для кэша [AnnotatedString]. */
internal data class TermLineSnapshot(
    val id: Long,
    val revision: Int,
    val text: String,
    val tones: List<Tone>,
)

/**
 * Вывод одной команды: строки с цветом каждого символа.
 * Использует `ArrayDeque` (`O(1)` удаление старых строк) и компактный `ByteArray` тонов (`OPT-12`).
 */
class TermLines(private val maxLines: Int = 3000) {
    companion object {
        /**
         * Длиннее строка переносится. Без предела одна строка без перевода (`cat` минифицированного
         * JS) или курсор `ESC [ 2000000000 G` из вывода раздували строку до гигабайт — OutOfMemoryError.
         */
        const val MAX_COLS = 1024
    }

    private val lock = Any()
    private var nextLineId = 1L
    private val text = ArrayDeque<StringBuilder>().apply { addLast(StringBuilder()) }
    private val tones = ArrayDeque<ToneRow>().apply { addLast(ToneRow()) }
    private val ids = ArrayDeque<Long>().apply { addLast(nextLineId++) }
    private val revisions = ArrayDeque<Int>().apply { addLast(0) }
    private var row = 0
    private var col = 0
    private var _tone = Tone.Plain
    var tone: Tone
        get() = synchronized(lock) { _tone }
        set(value) = synchronized(lock) { _tone = value }
    private var dim = false

    val lines: List<Pair<String, List<Tone>>>
        get() = synchronized(lock) { text.indices.map { text[it].toString() to tones[it].toToneList() } }

    internal fun lineSnapshots(): List<TermLineSnapshot> = synchronized(lock) {
        text.indices.map { i -> TermLineSnapshot(ids[i], revisions[i], text[i].toString(), tones[i].toToneList()) }
    }

    fun isBlank(): Boolean = synchronized(lock) { text.all { it.isBlank() } }

    val lineCount: Int get() = synchronized(lock) { text.size }

    /** Суммарное число символов во всех строках блока (для байтового бюджета вкладки). */
    val charCount: Int get() = synchronized(lock) { text.sumOf { it.length + 1 } }

    /** Последние [n] строк — без пересборки всего вывода на каждый кусок (H-3). */
    fun tail(n: Int): List<Pair<String, List<Tone>>> = synchronized(lock) {
        (maxOf(0, text.size - n) until text.size).map { text[it].toString() to tones[it].toToneList() }
    }

    internal fun tailSnapshots(n: Int): List<TermLineSnapshot> = synchronized(lock) {
        (maxOf(0, text.size - n) until text.size).map { i ->
            TermLineSnapshot(ids[i], revisions[i], text[i].toString(), tones[i].toToneList())
        }
    }

    /** Последняя непустая строка: проход с конца, а не копия всех строк. */
    fun lastNonBlank(): String? = synchronized(lock) { text.lastOrNull { it.isNotBlank() }?.toString() }

    /** Текущая строка (где находится курсор), без завершающего перевода строки. */
    internal fun currentLine(): String = synchronized(lock) { text.getOrNull(row)?.toString().orEmpty() }

    fun plain(): String = synchronized(lock) { text.joinToString("\n") { it.toString().trimEnd() }.trimEnd('\n', ' ') }

    fun clear() = synchronized(lock) {
        text.clear()
        tones.clear()
        ids.clear()
        revisions.clear()
        text.addLast(StringBuilder())
        tones.addLast(ToneRow())
        ids.addLast(nextLineId++)
        revisions.addLast(0)
        row = 0
        col = 0
    }

    private fun touchRow(r: Int) {
        revisions[r] = revisions[r] + 1
    }

    private fun clearBrokenSurrogateAt(line: StringBuilder, tl: ToneRow, pos: Int) {
        if (pos < 0 || pos >= line.length) return
        val ch = line[pos]
        if (Character.isHighSurrogate(ch) && pos + 1 < line.length && Character.isLowSurrogate(line[pos + 1])) {
            line.setCharAt(pos + 1, ' ')
            tl[pos + 1] = Tone.Plain
        } else if (Character.isLowSurrogate(ch) && pos > 0 && Character.isHighSurrogate(line[pos - 1])) {
            line.setCharAt(pos - 1, ' ')
            tl[pos - 1] = Tone.Plain
        }
    }

    private fun alignColOutOfSurrogate(line: StringBuilder, c: Int): Int {
        if (c > 0 && c < line.length && Character.isLowSurrogate(line[c]) && Character.isHighSurrogate(line[c - 1])) {
            return c - 1
        }
        return c
    }

    fun put(ch: Char) = synchronized(lock) {
        if (col >= MAX_COLS) { lf() }
        val line = text[row]
        val tl = tones[row]
        col = alignColOutOfSurrogate(line, col)
        while (line.length < col) { line.append(' '); tl.add(Tone.Plain) }
        val t = if (dim && _tone == Tone.Plain) Tone.Dim else _tone
        if (col < line.length) {
            clearBrokenSurrogateAt(line, tl, col)
            line.setCharAt(col, ch)
            tl[col] = t
        } else {
            line.append(ch)
            tl.add(t)
        }
        touchRow(row)
        col++
    }

    /** Записать суррогатную пару UTF-16 целиком без разрыва на границе [MAX_COLS] (DSH-194). */
    fun putCodePoint(high: Char, low: Char) = synchronized(lock) {
        if (col + 2 > MAX_COLS) { lf() }
        val line = text[row]
        val tl = tones[row]
        col = alignColOutOfSurrogate(line, col)
        while (line.length < col) { line.append(' '); tl.add(Tone.Plain) }
        val t = if (dim && _tone == Tone.Plain) Tone.Dim else _tone
        if (col < line.length) {
            clearBrokenSurrogateAt(line, tl, col)
            line.setCharAt(col, high)
            tl[col] = t
        } else {
            line.append(high)
            tl.add(t)
        }
        if (col + 1 < line.length) {
            clearBrokenSurrogateAt(line, tl, col + 1)
            line.setCharAt(col + 1, low)
            tl[col + 1] = t
        } else {
            line.append(low)
            tl.add(t)
        }
        touchRow(row)
        col += 2
    }

    fun cr() = synchronized(lock) { col = 0 }

    fun lf() = synchronized(lock) {
        row++
        if (row == text.size) {
            text.addLast(StringBuilder())
            tones.addLast(ToneRow())
            ids.addLast(nextLineId++)
            revisions.addLast(0)
        }
        col = 0
        while (text.size > maxLines) {
            text.removeFirst()
            tones.removeFirst()
            ids.removeFirst()
            revisions.removeFirst()
            row--
        }
    }

    fun backspace() = synchronized(lock) {
        if (col <= 0) return@synchronized
        val line = text[row]
        col--
        if (col > 0 && col < line.length && Character.isLowSurrogate(line[col]) && Character.isHighSurrogate(line[col - 1])) {
            col--
        }
    }

    fun tab() = synchronized(lock) { col = minOf((col / 8 + 1) * 8, MAX_COLS) }

    /** `CSI n K`: 0 — до конца строки, 1 — от начала до курсора, 2 — всю строку. */
    fun eraseLine(mode: Int) = synchronized(lock) {
        val line = text[row]
        val tl = tones[row]
        when (mode) {
            0 -> {
                val cut = alignColOutOfSurrogate(line, col)
                if (cut < line.length) { line.setLength(cut); tl.truncate(cut); touchRow(row) }
            }
            1 -> {
                var end = minOf(col + 1, line.length)
                if (end < line.length && end > 0 && Character.isLowSurrogate(line[end]) && Character.isHighSurrogate(line[end - 1])) {
                    end++
                }
                for (i in 0 until end) { line.setCharAt(i, ' '); tl[i] = Tone.Plain }
                if (end > 0) touchRow(row)
            }
            else -> { line.setLength(0); tl.clear(); touchRow(row) }
        }
    }

    /** `CSI n J`: 2 и 3 очищают всё (команда `clear`), 0 — от курсора до конца, 1 — от начала до курсора (DSH-193). */
    fun eraseDisplay(mode: Int) = synchronized(lock) {
        when {
            mode >= 2 -> clear()
            mode == 0 -> {
                eraseLine(0)
                while (text.size > row + 1) {
                    text.removeLast()
                    tones.removeLast()
                    ids.removeLast()
                    revisions.removeLast()
                }
            }
            mode == 1 -> {
                for (r in 0 until row) {
                    text[r].setLength(0)
                    tones[r].clear()
                    touchRow(r)
                }
                eraseLine(1)
            }
        }
    }

    fun moveRow(d: Int) = synchronized(lock) { row = (row + d).coerceIn(0, text.lastIndex) }

    /** Перемещение курсора на [d] кодовых точек (не разрывает суррогатные пары UTF-16) (DSH-194). */
    fun moveCol(d: Int) = synchronized(lock) {
        val line = text[row]
        if (d < 0) {
            var steps = -d
            while (steps > 0 && col > 0) {
                col--
                if (col > 0 && col < line.length && Character.isLowSurrogate(line[col]) && Character.isHighSurrogate(line[col - 1])) {
                    col--
                }
                steps--
            }
        } else if (d > 0) {
            var steps = d
            while (steps > 0 && col < MAX_COLS) {
                if (col + 1 < line.length && Character.isHighSurrogate(line[col]) && Character.isLowSurrogate(line[col + 1])) {
                    col = minOf(col + 2, MAX_COLS)
                } else {
                    col++
                }
                steps--
            }
        }
    }

    fun setCol(c: Int) = synchronized(lock) {
        val target = c.coerceIn(0, MAX_COLS)
        col = alignColOutOfSurrogate(text[row], target)
    }

    fun sgr(params: List<Int>) = synchronized(lock) {
        var i = 0
        val ps = params.ifEmpty { listOf(0) }
        while (i < ps.size) {
            when (val p = ps[i]) {
                0 -> { _tone = Tone.Plain; dim = false }
                2 -> dim = true
                22 -> dim = false
                30, 90 -> _tone = Tone.Dim
                31, 91 -> _tone = Tone.Err
                32, 92 -> _tone = Tone.Ok
                33, 93 -> _tone = Tone.Warn
                34, 94, 35, 95, 36, 96 -> _tone = Tone.Pr
                37, 97, 39 -> _tone = Tone.Plain
                38 -> { i += if (ps.getOrNull(i + 1) == 5) 2 else 4; _tone = Tone.Plain }
                48 -> i += if (ps.getOrNull(i + 1) == 5) 2 else 4
                else -> if (p in 40..49 || p in 100..107) Unit
            }
            i++
        }
    }
}
