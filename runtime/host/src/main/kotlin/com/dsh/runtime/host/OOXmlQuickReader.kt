package com.dsh.runtime.host

import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import com.dsh.core.model.CsvTableParser
import com.dsh.core.model.DataTablePayload
import org.xml.sax.Attributes
import org.xml.sax.InputSource
import org.xml.sax.helpers.DefaultHandler
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.StringReader
import java.util.zip.ZipInputStream
import javax.xml.XMLConstants
import javax.xml.parsers.SAXParserFactory

data class PdfInspectionResult(
    val looksLikePdf: Boolean,
    val pageCount: Int = 0,
    val error: String? = null,
)

/**
 * Безопасный быстрый инспектор PDF на базе `PdfRenderer` с предпроверкой заголовка и хвоста файла
 * (защита от бага Android 8, где один повреждённый файл ломает `PdfRenderer` в процессе).
 */
object PdfQuickInspector {
    private val pdfLock = Any()

    fun looksLikePdf(file: File): Boolean = runCatching {
        if (!file.isFile) return@runCatching false
        java.io.RandomAccessFile(file, "r").use { f ->
            val len = f.length()
            if (len < 32L) return@use false
            val head = ByteArray(minOf(1024L, len).toInt()).also { f.readFully(it) }
            val tailSize = minOf(2048L, len).toInt()
            f.seek(len - tailSize)
            val tail = ByteArray(tailSize).also { f.readFully(it) }
            val latin = Charsets.ISO_8859_1
            String(head, latin).contains("%PDF-") && String(tail, latin).let { "startxref" in it && "%%EOF" in it }
        }
    }.getOrDefault(false)

    fun inspect(file: File): PdfInspectionResult {
        if (!looksLikePdf(file)) {
            return PdfInspectionResult(looksLikePdf = false, pageCount = 0, error = "Invalid or corrupted PDF")
        }
        return synchronized(pdfLock) {
            runCatching {
                ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
                    PdfRenderer(pfd).use { renderer ->
                        PdfInspectionResult(looksLikePdf = true, pageCount = renderer.pageCount)
                    }
                }
            }.getOrElse { err ->
                PdfInspectionResult(looksLikePdf = true, pageCount = 0, error = err.message)
            }
        }
    }
}

/**
 * Безопасный чистый Kotlin/JVM ридер `.xlsx` и `.docx` с защитой от Zip-Slip,
 * Zip-бомб (`maxEntries = 100`, `maxUncompressedBytes = 16 MiB`) и XXE-инъекций.
 */
object OOXmlQuickReader {
    const val MAX_ENTRIES = 100
    const val MAX_UNCOMPRESSED_BYTES: Long = 16L * 1024 * 1024
    const val MAX_XML_ENTRY_BYTES = 8 * 1024 * 1024
    const val MAX_DOCX_CHARS = 64 * 1024

    fun readXlsx(file: File): Result<DataTablePayload> = runCatching {
        if (!file.isFile) throw IOException("File does not exist: ${file.name}")
        file.inputStream().use { readXlsx(it, title = file.name) }
    }

    fun readXlsx(input: InputStream, title: String = "Workbook.xlsx"): DataTablePayload {
        val entries = readSafeZipEntries(input) { name ->
            name == "xl/sharedStrings.xml" || name.startsWith("xl/worksheets/sheet") && name.endsWith(".xml")
        }
        val sharedBytes = entries["xl/sharedStrings.xml"]
        val sheetEntry = entries.entries
            .filter { it.key.startsWith("xl/worksheets/sheet") && it.key.endsWith(".xml") }
            .sortedBy { it.key }
            .firstOrNull()
            ?: throw IOException("No worksheet found in .xlsx archive")

        val sharedStrings = if (sharedBytes != null) parseSharedStrings(sharedBytes) else emptyList()
        val rawRows = parseSheetRows(sheetEntry.value, sharedStrings)
        if (rawRows.isEmpty()) {
            return CsvTableParser.buildPayload(title = title, columns = emptyList(), rawRows = emptyList(), totalRows = 0)
        }
        val maxCols = rawRows.maxOf { it.size }.coerceIn(1, CsvTableParser.MAX_COLUMNS)
        val header = List(maxCols) { idx ->
            rawRows[0].getOrElse(idx) { "" }.trim().ifEmpty { "Col ${idx + 1}" }
        }
        val dataRows = rawRows.drop(1).take(CsvTableParser.MAX_ROWS)
        return CsvTableParser.buildPayload(
            title = title,
            columns = header,
            rawRows = dataRows,
            totalRows = (rawRows.size - 1).coerceAtLeast(0),
        )
    }

    fun readDocx(file: File): Result<String> = runCatching {
        if (!file.isFile) throw IOException("File does not exist: ${file.name}")
        file.inputStream().use { readDocx(it) }
    }

    fun readDocx(input: InputStream): String {
        val entries = readSafeZipEntries(input) { name -> name == "word/document.xml" }
        val docBytes = entries["word/document.xml"]
            ?: throw IOException("word/document.xml not found in .docx archive")
        val sb = StringBuilder()
        parseXmlSafe(docBytes, object : DefaultHandler() {
            private var inText = false

            override fun startElement(uri: String?, localName: String?, qName: String, attributes: Attributes?) {
                val tag = qName.substringAfter(':')
                when (tag) {
                    "t" -> inText = true
                    "tab" -> if (sb.length < MAX_DOCX_CHARS) sb.append('\t')
                    "br", "cr" -> if (sb.length < MAX_DOCX_CHARS) sb.append('\n')
                }
            }

            override fun characters(ch: CharArray, start: Int, length: Int) {
                if (!inText || sb.length >= MAX_DOCX_CHARS) return
                val remaining = MAX_DOCX_CHARS - sb.length
                sb.append(ch, start, minOf(length, remaining))
            }

            override fun endElement(uri: String?, localName: String?, qName: String) {
                val tag = qName.substringAfter(':')
                when (tag) {
                    "t" -> inText = false
                    "p" -> if (sb.isNotEmpty() && sb.last() != '\n' && sb.length < MAX_DOCX_CHARS) {
                        sb.append('\n')
                    }
                }
            }
        })
        return sb.toString().trim()
    }

    private fun readSafeZipEntries(
        input: InputStream,
        keep: (String) -> Boolean,
    ): Map<String, ByteArray> {
        val out = LinkedHashMap<String, ByteArray>()
        val buffer = ByteArray(8192)
        var entryCount = 0
        var totalUncompressed = 0L

        ZipInputStream(input).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                entryCount++
                if (entryCount > MAX_ENTRIES) {
                    throw IOException("Archive exceeds $MAX_ENTRIES entries")
                }
                val name = validateZipEntryName(entry.name)
                if (entry.size > MAX_UNCOMPRESSED_BYTES) {
                    throw IOException("Archive entry exceeds 16 MiB limit: $name")
                }
                if (entry.isDirectory) continue

                val shouldKeep = keep(name)
                val collector = if (shouldKeep) ByteArrayOutputStream() else null
                var entryBytes = 0L
                while (true) {
                    val read = zip.read(buffer)
                    if (read <= 0) break
                    entryBytes += read
                    totalUncompressed += read
                    if (totalUncompressed > MAX_UNCOMPRESSED_BYTES) {
                        throw IOException("Uncompressed archive size exceeds 16 MiB")
                    }
                    if (collector != null) {
                        if (entryBytes > MAX_XML_ENTRY_BYTES) {
                            throw IOException("XML entry exceeds 8 MiB: $name")
                        }
                        collector.write(buffer, 0, read)
                    }
                }
                if (collector != null) {
                    out[name] = collector.toByteArray()
                }
            }
        }
        return out
    }

    private fun validateZipEntryName(rawName: String): String {
        if (rawName.isEmpty() || rawName.startsWith("/") || rawName.startsWith("\\") || '\\' in rawName) {
            throw IOException("Unsafe zip entry path: $rawName")
        }
        if (rawName.any { it.isISOControl() }) {
            throw IOException("Control character in zip entry path")
        }
        val clean = rawName.trimEnd('/')
        if (clean.split('/').any { it == ".." || it == "." }) {
            throw IOException("Zip-Slip path traversal rejected: $rawName")
        }
        return rawName
    }

    private fun parseSharedStrings(xmlBytes: ByteArray): List<String> {
        val list = ArrayList<String>(128)
        parseXmlSafe(xmlBytes, object : DefaultHandler() {
            private var inSi = false
            private var inT = false
            private val current = StringBuilder()

            override fun startElement(uri: String?, localName: String?, qName: String, attributes: Attributes?) {
                when (qName.substringAfter(':')) {
                    "si" -> {
                        inSi = true
                        current.setLength(0)
                    }
                    "t" -> if (inSi) inT = true
                }
            }

            override fun characters(ch: CharArray, start: Int, length: Int) {
                if (inSi && inT && current.length < 32_768) {
                    current.append(ch, start, length)
                }
            }

            override fun endElement(uri: String?, localName: String?, qName: String) {
                when (qName.substringAfter(':')) {
                    "t" -> inT = false
                    "si" -> {
                        inSi = false
                        if (list.size < 100_000) {
                            list.add(current.toString())
                        }
                        current.setLength(0)
                    }
                }
            }
        })
        return list
    }

    private fun parseSheetRows(xmlBytes: ByteArray, sharedStrings: List<String>): List<List<String>> {
        val rows = ArrayList<List<String>>(64)
        parseXmlSafe(xmlBytes, object : DefaultHandler() {
            private var currentRow: MutableList<String>? = null
            private var cellType: String? = null
            private var cellColIdx = -1
            private var inValue = false
            private var inInlineStr = false
            private var inInlineText = false
            private val valueBuf = StringBuilder()

            override fun startElement(uri: String?, localName: String?, qName: String, attributes: Attributes?) {
                when (qName.substringAfter(':')) {
                    "row" -> {
                        if (rows.size <= CsvTableParser.MAX_ROWS) {
                            currentRow = ArrayList(16)
                        }
                    }
                    "c" -> if (currentRow != null) {
                        cellType = attributes?.getValue("t")
                        val ref = attributes?.getValue("r")
                        cellColIdx = parseColumnIndex(ref) ?: currentRow!!.size
                        valueBuf.setLength(0)
                    }
                    "v" -> if (currentRow != null) {
                        inValue = true
                        valueBuf.setLength(0)
                    }
                    "is" -> if (currentRow != null) {
                        inInlineStr = true
                        valueBuf.setLength(0)
                    }
                    "t" -> if (inInlineStr) inInlineText = true
                }
            }

            override fun characters(ch: CharArray, start: Int, length: Int) {
                if ((inValue || inInlineText) && valueBuf.length < 32_768) {
                    valueBuf.append(ch, start, length)
                }
            }

            override fun endElement(uri: String?, localName: String?, qName: String) {
                when (qName.substringAfter(':')) {
                    "v" -> inValue = false
                    "t" -> inInlineText = false
                    "is" -> inInlineStr = false
                    "c" -> {
                        val row = currentRow ?: return
                        if (cellColIdx in 0 until CsvTableParser.MAX_COLUMNS) {
                            val raw = valueBuf.toString()
                            val resolved = when (cellType) {
                                "s" -> raw.trim().toIntOrNull()?.let { idx -> sharedStrings.getOrNull(idx) }.orEmpty()
                                "b" -> if (raw.trim() == "1") "TRUE" else "FALSE"
                                else -> raw
                            }
                            while (row.size <= cellColIdx) row.add("")
                            row[cellColIdx] = resolved
                        }
                        cellType = null
                        cellColIdx = -1
                        valueBuf.setLength(0)
                    }
                    "row" -> {
                        val row = currentRow
                        currentRow = null
                        if (row != null && row.any { it.isNotEmpty() } && rows.size <= CsvTableParser.MAX_ROWS) {
                            rows.add(row)
                        }
                    }
                }
            }
        })
        return rows
    }

    private fun parseColumnIndex(cellRef: String?): Int? {
        if (cellRef.isNullOrEmpty()) return null
        var col = 0
        var seenLetter = false
        for (ch in cellRef) {
            if (ch in 'A'..'Z') {
                col = col * 26 + (ch - 'A' + 1)
                seenLetter = true
            } else if (ch in 'a'..'z') {
                col = col * 26 + (ch - 'a' + 1)
                seenLetter = true
            } else {
                break
            }
        }
        return if (seenLetter) col - 1 else null
    }

    private fun parseXmlSafe(xmlBytes: ByteArray, handler: DefaultHandler) {
        val factory = SAXParserFactory.newInstance().apply {
            isNamespaceAware = false
            isValidating = false
            runCatching { setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true) }
            runCatching { setFeature("http://apache.org/xml/features/disallow-doctype-decl", true) }
            runCatching { setFeature("http://xml.org/sax/features/external-general-entities", false) }
            runCatching { setFeature("http://xml.org/sax/features/external-parameter-entities", false) }
            runCatching { setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false) }
            runCatching { isXIncludeAware = false }
        }
        val parser = factory.newSAXParser()
        val reader = parser.xmlReader
        reader.entityResolver = org.xml.sax.EntityResolver { _, _ -> InputSource(StringReader("")) }
        reader.contentHandler = handler
        reader.parse(InputSource(ByteArrayInputStream(xmlBytes)))
    }
}
