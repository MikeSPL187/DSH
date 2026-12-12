package com.dsh.terminal

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.security.MessageDigest
import java.security.SecureRandom

/** Цвет отрезка вывода — классы `.blk-o .d/.g/.r/.y/.b` прототипа. */
enum class Tone { Plain, Dim, Ok, Err, Warn, Pr }

/**
 * Вывод одной команды: строки с цветом каждого символа.
 * Понимает то, что пишут обычные утилиты: перевод строки, возврат каретки
 * (полосы прогресса apt и gradle), стирание строки, сдвиги курсора, цвета SGR.
 * Полноэкранные программы (vim, top) показываются как есть, без раскладки экрана.
 */
class TermLines(private val maxLines: Int = 3000) {
    companion object {
        /**
         * Длиннее строка переносится. Без предела одна строка без перевода (`cat` минифицированного
         * JS) или курсор `ESC [ 2000000000 G` из вывода раздували строку до гигабайт — OutOfMemoryError.
         */
        const val MAX_COLS = 1024
    }

    private val text = ArrayList<StringBuilder>().apply { add(StringBuilder()) }
    private val tones = ArrayList<ArrayList<Tone>>().apply { add(ArrayList()) }
    private var row = 0
    private var col = 0
    var tone = Tone.Plain
    private var dim = false

    val lines: List<Pair<String, List<Tone>>>
        get() = text.indices.map { text[it].toString() to tones[it] }

    fun isBlank(): Boolean = text.all { it.isBlank() }

    val lineCount: Int get() = text.size

    /** Суммарное число символов во всех строках блока (для байтового бюджета вкладки). */
    val charCount: Int get() = text.sumOf { it.length + 1 }

    /** Последние [n] строк — без пересборки всего вывода на каждый кусок (H-3). */
    fun tail(n: Int): List<Pair<String, List<Tone>>> =
        (maxOf(0, text.size - n) until text.size).map { text[it].toString() to tones[it] }

    /** Последняя непустая строка: проход с конца, а не копия всех строк. */
    fun lastNonBlank(): String? = text.lastOrNull { it.isNotBlank() }?.toString()

    /** Текущая строка (где находится курсор), без завершающего перевода строки. */
    internal fun currentLine(): String = text.getOrNull(row)?.toString().orEmpty()

    fun plain(): String = text.joinToString("\n") { it.toString().trimEnd() }.trimEnd('\n', ' ')

    fun clear() {
        text.clear(); tones.clear(); text.add(StringBuilder()); tones.add(ArrayList()); row = 0; col = 0
    }

    fun put(ch: Char) {
        if (col >= MAX_COLS) { lf() }
        val line = text[row]
        val tl = tones[row]
        while (line.length < col) { line.append(' '); tl.add(Tone.Plain) }
        val t = if (dim && tone == Tone.Plain) Tone.Dim else tone
        if (col < line.length) { line.setCharAt(col, ch); tl[col] = t } else { line.append(ch); tl.add(t) }
        col++
    }

    fun cr() { col = 0 }

    fun lf() {
        row++
        if (row == text.size) { text.add(StringBuilder()); tones.add(ArrayList()) }
        col = 0
        while (text.size > maxLines) { text.removeAt(0); tones.removeAt(0); row-- }
    }

    fun backspace() { if (col > 0) col-- }

    fun tab() { col = minOf((col / 8 + 1) * 8, MAX_COLS) }

    /** `CSI n K`: 0 — до конца строки, 1 — от начала до курсора, 2 — всю строку. */
    fun eraseLine(mode: Int) {
        val line = text[row]
        val tl = tones[row]
        when (mode) {
            0 -> if (col < line.length) { line.setLength(col); while (tl.size > col) tl.removeAt(tl.lastIndex) }
            1 -> for (i in 0 until minOf(col + 1, line.length)) { line.setCharAt(i, ' '); tl[i] = Tone.Plain }
            else -> { line.setLength(0); tl.clear() }
        }
    }

    /** `CSI n J`: 2 и 3 очищают всё (команда `clear`), 0 — от курсора до конца. */
    fun eraseDisplay(mode: Int) {
        if (mode >= 2) { clear(); return }
        if (mode == 0) {
            eraseLine(0)
            while (text.size > row + 1) { text.removeAt(text.lastIndex); tones.removeAt(tones.lastIndex) }
        }
    }

    fun moveRow(d: Int) { row = (row + d).coerceIn(0, text.lastIndex) }
    fun moveCol(d: Int) { col = (col.toLong() + d).coerceIn(0, MAX_COLS.toLong()).toInt() }
    fun setCol(c: Int) { col = c.coerceIn(0, MAX_COLS) }

    fun sgr(params: List<Int>) {
        var i = 0
        val ps = params.ifEmpty { listOf(0) }
        while (i < ps.size) {
            when (val p = ps[i]) {
                0 -> { tone = Tone.Plain; dim = false }
                2 -> dim = true
                22 -> dim = false
                30, 90 -> tone = Tone.Dim
                31, 91 -> tone = Tone.Err
                32, 92 -> tone = Tone.Ok
                33, 93 -> tone = Tone.Warn
                34, 94, 35, 95, 36, 96 -> tone = Tone.Pr
                37, 97, 39 -> tone = Tone.Plain
                38 -> { i += if (ps.getOrNull(i + 1) == 5) 2 else 4; tone = Tone.Plain }
                48 -> i += if (ps.getOrNull(i + 1) == 5) 2 else 4
                else -> if (p in 40..49 || p in 100..107) Unit
            }
            i++
        }
    }
}

/** Состояние блока команды: `.blk.live / .ok / .err`; [Plain] — оболочка без меток, код неизвестен. */
enum class BlockState { Live, Ok, Err, Plain }

/** Объяснение ошибки моделью (`.explain`). */
@Stable
class Explain {
    var text by mutableStateOf("")
    var fix by mutableStateOf<String?>(null)
    var done by mutableStateOf(false)
    var error by mutableStateOf<String?>(null)
}

/** Один блок `.blk`: команда, её вывод, код выхода и время. */
@Stable
class TermBlock(val id: Long, val cmd: String, val startedAt: Long) {
    val out = TermLines()
    var state by mutableStateOf(BlockState.Live)
    var code by mutableStateOf<Int?>(null)
    var durationMs by mutableLongStateOf(0L)
    var folded by mutableStateOf(false)
    var explain by mutableStateOf<Explain?>(null)
    /** Растёт при каждом новом выводе — по нему перерисовывается текст. */
    var version by mutableIntStateOf(0)
        internal set
    /** Последний процент в выводе (`.prog`), если программа его пишет. */
    var progress by mutableStateOf<Int?>(null)
        internal set
    /** Во время выполнения блока вводились скрытые данные (пароль / `echo=false`): не передавать в `@terminal`. */
    var hadMaskedInput: Boolean = false
        internal set
}

/**
 * Модель одной вкладки терминала: превращает поток PTY в блоки команд.
 *
 * Метки конца команды ставит bash: один раз при открытии вкладки приложение
 * тихо задаёт `PROMPT_COMMAND`, который после каждой команды печатает
 * `ESC ] 133 ; D ; <код> ; <папка> BEL` (как shell integration в других терминалах).
 * Пока меток нет, всё, что печатает оболочка вне команды (приглашение, эхо ввода), не показывается.
 */
@Stable
class TermModel(
    val id: String,
    private val clock: () -> Long = System::currentTimeMillis,
    internal val oscNonce: String = generateOscNonce(),
) {
    init {
        require(oscNonce.isNotEmpty() && oscNonce.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }) {
            "oscNonce must be a non-empty hexadecimal string"
        }
    }

    val blocks = mutableStateListOf<TermBlock>()
    var cwd by mutableStateOf<String?>(null)
    /** Метки работают: есть код выхода и время. */
    var integrated by mutableStateOf(false)
        private set
    var setupSent = false
        private set
    /** Флаг эха PTY (`termios.ECHO`), передаётся Host-фреймами `snapshot`/`state`. */
    var echoEnabled by mutableStateOf(true)
    /** Эвристический детектор незавершённого запроса пароля в живом блоке. */
    var passwordPrompt by mutableStateOf(false)
        private set
    private var discarding = false
    private var setupAt = 0L
    private var echoPending = false
    private val pendingEchoLines = ArrayDeque<String>()
    private val echoLineBuffer = StringBuilder()
    private var pending = ""
    private var nextId = 1L

    val live: TermBlock? get() = blocks.lastOrNull()?.takeIf { it.state == BlockState.Live }

    /** Нужно ли скрывать набираемый текст и отключать историю команд. */
    val maskInput: Boolean get() = !echoEnabled || (live != null && passwordPrompt)

    /** Строка настройки, которую приложение отправляет один раз (с пробелом в начале — мимо истории). */
    fun setupLine(): String {
        setupSent = true
        discarding = true
        setupAt = clock()
        return setupLineFor(oscNonce)
    }

    /** Сбросить эвристику запроса пароля после отправки строки на `stdin` работающей программе. */
    fun markStdinSubmitted() {
        if (maskInput) live?.hadMaskedInput = true
        passwordPrompt = false
    }

    /** Если метка после настройки так и не пришла (не bash) — работаем без неё. */
    fun checkSetupTimeout(now: Long = clock()) {
        if (discarding && !integrated && now - setupAt > SETUP_TIMEOUT_MS) discarding = false
    }

    /** Пользователь отправил команду: новый блок, эхо команды (включая многострочную вставку) пропускается. */
    fun submit(cmd: String): TermBlock {
        live?.let { finish(it, null) }
        passwordPrompt = false
        val normalized = TermPaste.normalizeNewlines(cmd).trimEnd('\n')
        val b = TermBlock(nextId++, normalized, clock())
        if (!echoEnabled) b.hadMaskedInput = true
        if (!integrated) b.state = BlockState.Plain
        blocks.add(b)
        // H-3: блоки вкладки не копятся без предела (каждый — до 3000 строк); самые старые уходят.
        if (blocks.size > MAX_BLOCKS) blocks.removeRange(0, blocks.size - MAX_BLOCKS)
        trimTabBudget()
        echoPending = true
        pendingEchoLines.clear()
        echoLineBuffer.setLength(0)
        if ('\n' in normalized) {
            normalized.split('\n').drop(1).forEach { pendingEchoLines.addLast(it) }
        }
        return b
    }

    /** Удерживаем суммарный объём вывода вкладки в пределах [MAX_TAB_CHARS], вытесняя старые завершённые блоки. */
    private fun trimTabBudget() {
        var total = 0
        for (idx in blocks.indices) {
            total += blocks[idx].cmd.length + blocks[idx].out.charCount
        }
        while (total > MAX_TAB_CHARS && blocks.size > 1) {
            val candidate = blocks[0]
            if (candidate.state == BlockState.Live) break
            total -= (candidate.cmd.length + candidate.out.charCount)
            blocks.removeAt(0)
        }
    }

    /** `clear`: блоки исчезают, а сама команда и её вывод не показываются. */
    fun clearLocal(sentToShell: Boolean) {
        blocks.clear()
        if (sentToShell && integrated) discarding = true
    }

    /** Куда идёт вывод: живой блок (с метками) или последний блок (без меток). */
    private fun sink(): TermBlock? = when {
        discarding || echoPending -> null
        integrated -> live
        else -> blocks.lastOrNull()
    }

    fun feed(data: String) {
        val s = pending + data
        pending = ""
        var i = 0
        var touched: TermBlock? = null
        var textOutputChanged = false
        while (i < s.length) {
            val ch = s[i]
            if (ch == '\u001b') {
                val end = escapeEnd(s, i)
                if (end < 0) {
                    if (s.length - i <= MAX_PENDING) { pending = s.substring(i); break }
                    // Незакрытая последовательность длиннее любой настоящей (`cat` бинарного файла, `printf '\e]'`):
                    // раньше весь дальнейший вывод копился в ней (тишина, рост памяти, квадратичное копирование).
                    i++
                    continue
                }
                val b = sink()
                if (handleEscape(s.substring(i, end), b?.out) && b != null) {
                    textOutputChanged = true
                }
                if (b != null) touched = b
                i = end
                continue
            }
            if (echoPending && !discarding) {
                if (ch == '\n') echoPending = false
                i++
                continue
            }
            if (pendingEchoLines.isNotEmpty() && !discarding) {
                val expected = pendingEchoLines.first()
                if (ch == '\r') {
                    i++
                    continue
                }
                if (ch == '\n') {
                    val line = echoLineBuffer.toString()
                    echoLineBuffer.setLength(0)
                    if (line == expected || line.endsWith(expected)) {
                        pendingEchoLines.removeFirst()
                        i++
                        continue
                    } else {
                        pendingEchoLines.clear()
                        val b = sink()
                        if (b != null) {
                            line.forEach { b.out.put(it) }
                            b.out.lf()
                            textOutputChanged = true
                            touched = b
                        }
                        i++
                        continue
                    }
                }
                if (echoLineBuffer.length <= expected.length + 64) {
                    echoLineBuffer.append(ch)
                    i++
                    continue
                } else {
                    val flushed = echoLineBuffer.toString()
                    echoLineBuffer.setLength(0)
                    pendingEchoLines.clear()
                    val b = sink()
                    if (b != null) {
                        flushed.forEach { b.out.put(it) }
                        textOutputChanged = true
                        touched = b
                    }
                }
            }
            val b = sink()
            if (b != null) {
                val out = b.out
                when {
                    ch == '\r' -> { out.cr(); textOutputChanged = true }
                    ch == '\n' -> { out.lf(); textOutputChanged = true }
                    ch == '\b' -> { out.backspace(); textOutputChanged = true }
                    ch == '\t' -> { out.tab(); textOutputChanged = true }
                    ch.code < 0x20 -> Unit
                    else -> { out.put(ch); textOutputChanged = true }
                }
                touched = b
            }
            i++
        }
        touched?.let { b ->
            b.version++
            b.progress = if (b.state == BlockState.Live) lastPercent(b.out) else null
            if (b.state == BlockState.Live && textOutputChanged) {
                passwordPrompt = PASSWORD_PROMPT_REGEX.containsMatchIn(b.out.currentLine())
                if (passwordPrompt || !echoEnabled) b.hadMaskedInput = true
            }
            if (textOutputChanged) trimTabBudget()
        }
    }

    /** Новая оболочка на месте закрытой: блоки остаются, метки настраиваются заново. */
    fun reset() {
        closed()
        setupSent = false; integrated = false; discarding = false; echoPending = false; pending = ""
        pendingEchoLines.clear(); echoLineBuffer.setLength(0)
        echoEnabled = true; passwordPrompt = false
    }

    /** Оболочка закрылась: живой блок завершается без кода. */
    fun closed() { live?.let { finish(it, null) } }

    private fun finish(b: TermBlock, code: Int?) {
        b.durationMs = clock() - b.startedAt
        b.code = code
        b.progress = null
        echoEnabled = true
        passwordPrompt = false
        b.state = when {
            code == null -> BlockState.Plain
            code == 0 -> BlockState.Ok
            else -> BlockState.Err
        }
        if (b.state == BlockState.Ok && b.out.isBlank()) b.folded = false
    }

    private fun handleEscape(seq: String, out: TermLines?): Boolean {
        if (seq.startsWith("\u001b]")) {
            val terminated = seq.endsWith("\u0007") || seq.endsWith("\u001b\\")
            if (!terminated) return false
            val body = seq.removePrefix("\u001b]")
                .let { if (it.endsWith("\u0007")) it.dropLast(1) else it.dropLast(2) }
            if (body.startsWith("133;D;")) {
                val parts = body.split(';', limit = 6)
                if (parts.size < 4) return false
                val token = parts[2]
                if (!MessageDigest.isEqual(
                        token.toByteArray(Charsets.UTF_8),
                        oscNonce.toByteArray(Charsets.UTF_8),
                    )
                ) {
                    return false
                }
                val code = parts.getOrNull(3)?.toIntOrNull()
                val home = parts.getOrNull(5).orEmpty()
                parts.getOrNull(4)?.takeIf { it.isNotBlank() }?.let { pwd ->
                    cwd = if (home.length > 1 && (pwd == home || pwd.startsWith("$home/"))) "~" + pwd.removePrefix(home) else pwd
                }
                integrated = true
                if (discarding) { discarding = false; echoPending = false; pendingEchoLines.clear(); echoLineBuffer.setLength(0); return false }
                live?.let { finish(it, code) }
                echoPending = false
                pendingEchoLines.clear()
                echoLineBuffer.setLength(0)
            }
            return false
        }
        if (out == null || !seq.startsWith("\u001b[")) return false
        val final = seq.last()
        val raw = seq.substring(2, seq.length - 1)
        if (raw.startsWith("?") || raw.startsWith(">")) return false
        val ps = raw.split(';').map { it.toIntOrNull() ?: 0 }.let { if (raw.isEmpty()) emptyList() else it }
        val n = ps.firstOrNull()?.takeIf { it > 0 } ?: 1
        return when (final) {
            'm' -> { out.sgr(ps); false }
            'K' -> { out.eraseLine(ps.firstOrNull() ?: 0); true }
            'J' -> { out.eraseDisplay(ps.firstOrNull() ?: 0); true }
            'A' -> { out.moveRow(-n); true }
            'B' -> { out.moveRow(n); true }
            'C' -> { out.moveCol(n); false }
            'D' -> { out.moveCol(-n); false }
            'G' -> { out.setCol(n - 1); false }
            else -> false
        }
    }

    companion object {
        const val SETUP_TIMEOUT_MS = 2_500L

        /** Самая длинная незаконченная escape-последовательность, которую ждём из следующего куска вывода. */
        internal const val MAX_PENDING = 8 * 1024
        /** Сколько блоков (команд) хранит вкладка. */
        internal const val MAX_BLOCKS = 200
        /** Суммарный бюджет символов на вкладку (~4 МиБ в UTF-16) против OOM от тяжёлых выводов. */
        internal const val MAX_TAB_CHARS = 2 * 1024 * 1024
        /** Пока команда идёт, рисуется хвост вывода: весь блок пересобирается только по её завершении. */
        const val LIVE_TAIL_LINES = 400
        private const val NONCE_BYTES = 12
        private val HEX = charArrayOf('0', '1', '2', '3', '4', '5', '6', '7', '8', '9', 'a', 'b', 'c', 'd', 'e', 'f')
        private val SECURE_RANDOM = SecureRandom()
        private val PASSWORD_PROMPT_REGEX = Regex(
            """(?i)(?:password|passphrase|pin|secret|token|passcode|пароль|кодовая фраза)[^\n]{0,60}:\s*$""",
        )

        internal fun generateOscNonce(): String {
            val bytes = ByteArray(NONCE_BYTES)
            SECURE_RANDOM.nextBytes(bytes)
            val chars = CharArray(NONCE_BYTES * 2)
            for (idx in bytes.indices) {
                val b = bytes[idx].toInt() and 0xFF
                chars[idx * 2] = HEX[b ushr 4]
                chars[idx * 2 + 1] = HEX[b and 0x0F]
            }
            return String(chars)
        }

        fun setupLineFor(nonce: String): String =
            " [ -n \"\$BASH_VERSION\" ] && [ -z \"\$DSH_BLK\" ] && DSH_BLK=1 && " +
                "PROMPT_COMMAND='printf \"\\033]133;D;$nonce;%s;%s;%s\\007\" \"\$?\" \"\$PWD\" \"\$HOME\"'" +
                "\"\${PROMPT_COMMAND:+;\$PROMPT_COMMAND}\"\r"

        /** Конец escape-последовательности, начатой в [i], или −1, если она не дошла целиком. */
        internal fun escapeEnd(s: String, i: Int): Int {
            if (i + 1 >= s.length) return -1
            return when (s[i + 1]) {
                '[' -> {
                    var j = i + 2
                    while (j < s.length && s[j].code in 0x20..0x3f) j++
                    if (j < s.length) j + 1 else -1
                }
                ']' -> {
                    var j = i + 2
                    while (j < s.length) {
                        when (s[j]) {
                            '\u0007' -> return j + 1
                            '\u001b' -> {
                                if (j + 1 >= s.length) return -1
                                return if (s[j + 1] == '\\') j + 2 else j
                            }
                        }
                        j++
                    }
                    -1
                }
                '(', ')', '#' -> if (i + 2 < s.length) i + 3 else -1
                else -> i + 2
            }
        }

        private val PERCENT = Regex("""(\d{1,3})\s?%""")

        internal fun lastPercent(out: TermLines): Int? {
            val last = out.lastNonBlank() ?: return null
            return PERCENT.findAll(last).lastOrNull()?.groupValues?.get(1)?.toIntOrNull()?.takeIf { it in 0..100 }
        }
    }
}

/**
 * Ввод для оболочки без управляющих символов: вставленный текст с `ESC`, `^C` и т. п. уходил в PTY как есть.
 * Переводы строк (`\r\n`, `\r`, Unicode NEL/LS/PS) сводятся к `\n` и остаются — их показывает [TermPaste.lines].
 */
object TermPaste {
    internal fun normalizeNewlines(text: String): String = text
        .replace("\r\n", "\n")
        .replace('\r', '\n')
        .replace('\u0085', '\n')
        .replace('\u2028', '\n')
        .replace('\u2029', '\n')

    fun clean(text: String): String = normalizeNewlines(text)
        .filter { it == '\n' || it == '\t' || !(it.isISOControl() || it.code in 0x80..0x9f) }
        .trimEnd('\n')

    /**
     * Во вставке несколько строк: поле однострочное и видна только первая, а оболочка выполнит все
     * (подмена команды при копировании со страницы сайта). Такой ввод выполняется только после подтверждения.
     */
    fun needsConfirm(text: String): Boolean = '\n' in clean(text)

    fun lines(text: String): List<String> = clean(text).let { if (it.isEmpty()) emptyList() else it.split('\n') }

    /** Преобразовать очищенный (возможно многострочный) ввод в последовательность для записи в PTY. */
    fun toPtyPayload(text: String): String = clean(text).replace('\n', '\r') + "\r"
}
