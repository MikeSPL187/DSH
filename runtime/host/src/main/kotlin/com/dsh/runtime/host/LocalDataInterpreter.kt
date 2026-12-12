package com.dsh.runtime.host

import com.dsh.core.model.ChameleonPolicy
import com.dsh.core.model.CsvTableParser
import com.dsh.core.model.DataTableChartSeries
import com.dsh.core.model.DataTableColumnStat
import com.dsh.core.model.DataTablePayload
import com.dsh.core.model.Tr
import com.dsh.core.model.parseBoundedJson
import com.dsh.core.model.runSuspendCatching
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.UUID
import java.util.concurrent.TimeUnit

sealed interface DataInterpreterResult {
    data class TableReady(val payload: DataTablePayload, val usedPython: Boolean) : DataInterpreterResult
    data class DocumentText(val title: String, val text: String, val pageCount: Int = 0) : DataInterpreterResult
    data class NeedsLinuxPython(val partialTable: DataTablePayload?, val message: String) : DataInterpreterResult
    data class Failed(val message: String) : DataInterpreterResult
}

/**
 * Приватный локальный анализатор таблиц и документов:
 * - мгновенный чистый Kotlin fast-path для `.csv`/`.tsv`/`.xlsx`/`.docx`;
 * - оффлайн-запуск фиксированного Python-скрипта внутри `proot` (без сети/прокси) при наличии rootfs + `python3`;
 * - честный [DataInterpreterResult.NeedsLinuxPython] для PDF и расширенной Python-аналитики без Linux.
 */
object LocalDataInterpreter {
    private const val MAX_INPUT_BYTES: Long = 32L * 1024 * 1024
    private const val MAX_TEXT_READ_BYTES = 16 * 1024 * 1024
    private const val MAX_STDOUT_BYTES = 1024 * 1024
    private const val PYTHON_TIMEOUT_SECONDS = 30L

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    fun isCodingProjectDir(dir: File): Boolean {
        if (!dir.isDirectory) return false
        return ChameleonPolicy.CODING_MARKERS.any { marker -> File(dir, marker).exists() }
    }

    fun hasProotPython(layout: RuntimeLayout): Boolean =
        layout.prootBinary.isFile && File(layout.rootfsDir, "usr/bin/python3").exists()

    suspend fun analyze(
        file: File,
        layout: RuntimeLayout,
        attachmentsDir: File? = null,
        allowDiskExecution: Boolean = true,
    ): DataInterpreterResult = withContext(Dispatchers.IO) {
        runSuspendCatching {
            if (!file.isFile || !file.canRead()) {
                return@runSuspendCatching DataInterpreterResult.Failed(
                    Tr.t("Cannot read file: ${file.name}", "Не удалось прочитать файл: ${file.name}"),
                )
            }
            if (file.length() > MAX_INPUT_BYTES) {
                return@runSuspendCatching DataInterpreterResult.Failed(
                    Tr.t("File exceeds 32 MiB limit", "Файл превышает ограничение 32 МиБ"),
                )
            }

            val ext = file.extension.lowercase()
            val pythonAvailable = allowDiskExecution && hasProotPython(layout)

            when (ext) {
                "csv", "tsv" -> analyzeDelimited(file, ext, layout, attachmentsDir, pythonAvailable)
                "xlsx" -> analyzeXlsx(file, layout, attachmentsDir, pythonAvailable)
                "docx" -> analyzeDocx(file)
                "pdf" -> analyzePdf(file, layout, attachmentsDir, pythonAvailable)
                else -> DataInterpreterResult.Failed(
                    Tr.t("Unsupported file format: .$ext", "Неподдерживаемый формат файла: .$ext"),
                )
            }
        }.getOrElse { err ->
            DataInterpreterResult.Failed(
                SecretScrubber.scrub(err.message ?: Tr.t("Analysis failed", "Ошибка анализа файла")),
            )
        }
    }

    private fun analyzeDelimited(
        file: File,
        ext: String,
        layout: RuntimeLayout,
        attachmentsDir: File?,
        pythonAvailable: Boolean,
    ): DataInterpreterResult {
        val text = readBoundedUtf8(file, MAX_TEXT_READ_BYTES)
        val kotlinPayload = CsvTableParser.parse(
            text = text,
            title = file.name,
            preferredDelimiter = if (ext == "tsv") '\t' else null,
        )
        if (pythonAvailable && attachmentsDir != null) {
            val pyResult = runProotPython(file, layout, attachmentsDir)
            if (pyResult is DataInterpreterResult.TableReady) {
                return pyResult
            }
        }
        return DataInterpreterResult.TableReady(kotlinPayload, usedPython = false)
    }

    private fun analyzeXlsx(
        file: File,
        layout: RuntimeLayout,
        attachmentsDir: File?,
        pythonAvailable: Boolean,
    ): DataInterpreterResult {
        if (pythonAvailable) {
            val pyResult = runProotPython(file, layout, attachmentsDir)
            if (pyResult is DataInterpreterResult.TableReady) {
                return pyResult
            }
        }
        return OOXmlQuickReader.readXlsx(file).fold(
            onSuccess = { payload -> DataInterpreterResult.TableReady(payload, usedPython = false) },
            onFailure = { err ->
                DataInterpreterResult.Failed(
                    SecretScrubber.scrub(err.message ?: Tr.t("Failed to read .xlsx", "Не удалось прочитать .xlsx")),
                )
            },
        )
    }

    private fun analyzeDocx(file: File): DataInterpreterResult =
        OOXmlQuickReader.readDocx(file).fold(
            onSuccess = { text -> DataInterpreterResult.DocumentText(title = file.name, text = text) },
            onFailure = { err ->
                DataInterpreterResult.Failed(
                    SecretScrubber.scrub(err.message ?: Tr.t("Failed to read .docx", "Не удалось прочитать .docx")),
                )
            },
        )

    private fun analyzePdf(
        file: File,
        layout: RuntimeLayout,
        attachmentsDir: File?,
        pythonAvailable: Boolean,
    ): DataInterpreterResult {
        val inspection = PdfQuickInspector.inspect(file)
        if (!inspection.looksLikePdf) {
            return DataInterpreterResult.Failed(
                Tr.t("Invalid or corrupted PDF file", "Повреждённый или некорректный PDF-файл"),
            )
        }
        if (pythonAvailable) {
            val pyResult = runProotPython(file, layout, attachmentsDir, pageCountHint = inspection.pageCount)
            if (pyResult is DataInterpreterResult.DocumentText || pyResult is DataInterpreterResult.TableReady) {
                return pyResult
            }
        }
        val msg = Tr.t(
            "Install or start Linux runtime to extract full PDF text and run Python analytics (pages: ${inspection.pageCount}).",
            "Установите или запустите Linux-окружение для извлечения текста PDF и Python-аналитики (страниц: ${inspection.pageCount}).",
        )
        return DataInterpreterResult.NeedsLinuxPython(partialTable = null, message = msg)
    }

    private fun runProotPython(
        sourceFile: File,
        layout: RuntimeLayout,
        attachmentsDir: File?,
        pageCountHint: Int = 0,
    ): DataInterpreterResult? {
        val runId = UUID.randomUUID().toString()
        val stageRel = "data-interp/$runId"
        val stageHostDir = File(layout.cacheDir, stageRel).apply { mkdirs() }
        try {
            val ext = sourceFile.extension.lowercase().filter { it.isLetterOrDigit() }.ifEmpty { "dat" }
            val stagedInput = File(stageHostDir, "input.$ext")
            sourceFile.copyTo(stagedInput, overwrite = true)
            stagedInput.setReadOnly()

            val scriptFile = File(stageHostDir, "analyze.py")
            scriptFile.writeText(ANALYZE_PY)

            val chartOutHost = File(stageHostDir, "chart.png")
            val exec = ProotCommandBuilder.buildExec(
                layout = layout,
                argv = listOf(
                    "/usr/bin/python3",
                    "/cache/$stageRel/analyze.py",
                    "/cache/$stageRel/input.$ext",
                    sourceFile.name,
                    "/cache/$stageRel/chart.png",
                ),
                customEnv = mapOf(
                    "PYTHONDONTWRITEBYTECODE" to "1",
                    "NO_PROXY" to "*",
                    "http_proxy" to "",
                    "https_proxy" to "",
                    "HTTP_PROXY" to "",
                    "HTTPS_PROXY" to "",
                ),
            )

            val pb = ProcessBuilder(exec.command)
                .directory(layout.baseDir)
                .redirectErrorStream(false)
            pb.environment().putAll(exec.environment)

            val proc = pb.start()
            var stdout = ""
            val outThread = Thread {
                stdout = runCatching { readBoundedStream(proc.inputStream, MAX_STDOUT_BYTES) }.getOrDefault("")
            }.apply { isDaemon = true; start() }
            val errThread = Thread {
                runCatching { readBoundedStream(proc.errorStream, 64 * 1024) }
            }.apply { isDaemon = true; start() }

            val finished = proc.waitFor(PYTHON_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            if (!finished) {
                proc.destroyForcibly()
                outThread.join(500)
                errThread.join(200)
                return null
            }
            outThread.join(1_000)
            errThread.join(200)
            if (proc.exitValue() != 0 || stdout.isBlank()) {
                return null
            }

            var chartDestPath: String? = null
            if (chartOutHost.isFile && chartOutHost.length() in 1L..(8L * 1024 * 1024) && attachmentsDir != null) {
                attachmentsDir.mkdirs()
                val dest = File(attachmentsDir, "chart_$runId.png")
                chartOutHost.copyTo(dest, overwrite = true)
                chartDestPath = dest.absolutePath
            }

            return parsePythonJsonResult(stdout, sourceFile.name, chartDestPath, pageCountHint)
        } catch (_: Throwable) {
            return null
        } finally {
            SafeFiles.deleteTree(stageHostDir)
        }
    }

    private fun parsePythonJsonResult(
        rawJson: String,
        fallbackTitle: String,
        chartPath: String?,
        pageCountHint: Int,
    ): DataInterpreterResult? {
        val root = runCatching { json.parseBoundedJson(rawJson) as? JsonObject }.getOrNull() ?: return null
        val kind = (root["kind"] as? JsonPrimitive)?.content ?: return null
        return when (kind) {
            "table" -> {
                val title = str(root, "title") ?: fallbackTitle
                val columns = (root["columns"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.content }.orEmpty()
                val rows = (root["rows"] as? JsonArray)?.map { rowEl ->
                    (rowEl as? JsonArray)?.map { cell -> (cell as? JsonPrimitive)?.content.orEmpty() }.orEmpty()
                }.orEmpty()
                val totalRows = (root["totalRows"] as? JsonPrimitive)?.intOrNull ?: rows.size
                val summary = str(root, "summary").orEmpty()
                val stats = (root["stats"] as? JsonArray)?.mapNotNull { el ->
                    val o = el as? JsonObject ?: return@mapNotNull null
                    DataTableColumnStat(
                        column = str(o, "column") ?: return@mapNotNull null,
                        nonNullCount = (o["nonNullCount"] as? JsonPrimitive)?.intOrNull ?: 0,
                        distinctCount = (o["distinctCount"] as? JsonPrimitive)?.intOrNull ?: 0,
                        min = (o["min"] as? JsonPrimitive)?.doubleOrNull,
                        max = (o["max"] as? JsonPrimitive)?.doubleOrNull,
                        mean = (o["mean"] as? JsonPrimitive)?.doubleOrNull,
                    )
                }.orEmpty()
                val chartSeries = (root["chartSeries"] as? JsonObject)?.let { cs ->
                    DataTableChartSeries(
                        title = str(cs, "title").orEmpty(),
                        labels = (cs["labels"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.content }.orEmpty(),
                        values = (cs["values"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.doubleOrNull }.orEmpty(),
                        kind = str(cs, "kind") ?: "bar",
                    )
                }
                DataInterpreterResult.TableReady(
                    payload = DataTablePayload(
                        title = title,
                        columns = columns,
                        rows = rows,
                        totalRows = totalRows,
                        stats = stats,
                        summary = summary,
                        chartImagePath = chartPath,
                        chartSeries = chartSeries,
                    ),
                    usedPython = true,
                )
            }
            "document" -> {
                val text = str(root, "text")?.takeIf { it.isNotBlank() } ?: return null
                val pages = (root["pageCount"] as? JsonPrimitive)?.intOrNull ?: pageCountHint
                DataInterpreterResult.DocumentText(
                    title = str(root, "title") ?: fallbackTitle,
                    text = text.take(OOXmlQuickReader.MAX_DOCX_CHARS),
                    pageCount = pages,
                )
            }
            else -> null
        }
    }

    private fun str(obj: JsonObject, key: String): String? =
        (obj[key] as? JsonPrimitive)?.takeIf { it.isString }?.content

    private fun readBoundedUtf8(file: File, maxBytes: Int): String {
        file.inputStream().use { stream ->
            val bytes = readBoundedBytes(stream, maxBytes)
            return String(bytes, Charsets.UTF_8)
        }
    }

    private fun readBoundedStream(stream: java.io.InputStream, maxBytes: Int): String =
        String(readBoundedBytes(stream, maxBytes), Charsets.UTF_8)

    private fun readBoundedBytes(stream: java.io.InputStream, maxBytes: Int): ByteArray {
        val out = ByteArrayOutputStream(minOf(16_384, maxBytes))
        val buf = ByteArray(8192)
        var total = 0
        while (total < maxBytes) {
            val read = stream.read(buf, 0, minOf(buf.size, maxBytes - total))
            if (read <= 0) break
            out.write(buf, 0, read)
            total += read
        }
        return out.toByteArray()
    }

    private val ANALYZE_PY = """
        import csv, json, math, os, shutil, subprocess, sys

        path = sys.argv[1]
        name = sys.argv[2]
        chart_path = sys.argv[3]
        ext = os.path.splitext(path)[1].lower()

        def try_num(v):
            try:
                x = float(v.replace(",", ".") if v.count(",") == 1 and "." not in v else v)
                return x if math.isfinite(x) else None
            except Exception:
                return None

        def build_table(cols, rows, total_rows):
            cols = cols[:64]
            rows = [r[:len(cols)] + [""] * max(0, len(cols) - len(r)) for r in rows[:5000]]
            stats = []
            for ci, cname in enumerate(cols):
                vals = [r[ci].strip() for r in rows if r[ci].strip()]
                nums = [n for n in (try_num(v) for v in vals) if n is not None]
                is_num = len(nums) > 0 and len(nums) * 5 >= len(vals) * 4
                stats.append({
                    "column": cname,
                    "nonNullCount": len(vals),
                    "distinctCount": len(set(vals)),
                    "min": min(nums) if is_num else None,
                    "max": max(nums) if is_num else None,
                    "mean": (sum(nums) / len(nums)) if is_num else None,
                })
            chart_series = None
            cat_i = next((i for i, s in enumerate(stats) if s["mean"] is None and s["nonNullCount"] > 0), -1)
            num_i = next((i for i, s in enumerate(stats) if s["mean"] is not None), -1)
            if cat_i >= 0 and num_i >= 0:
                agg = {}
                for r in rows:
                    k = r[cat_i].strip()
                    n = try_num(r[num_i].strip())
                    if k and n is not None:
                        if k in agg:
                            agg[k] += n
                        elif len(agg) < 20:
                            agg[k] = n
                if agg:
                    labels = list(agg.keys())
                    values = list(agg.values())
                    chart_series = {"title": f"{cols[num_i]} / {cols[cat_i]}", "labels": labels, "values": values, "kind": "bar"}
                    try:
                        import matplotlib
                        matplotlib.use("Agg")
                        import matplotlib.pyplot as plt
                        fig, ax = plt.subplots(figsize=(6, 3.6), dpi=150)
                        ax.bar(labels[:12], values[:12])
                        ax.set_title(chart_series["title"])
                        plt.xticks(rotation=30, ha="right")
                        plt.tight_layout()
                        fig.savefig(chart_path)
                        plt.close(fig)
                    except Exception:
                        pass
            return {
                "kind": "table",
                "title": name,
                "columns": cols,
                "rows": rows,
                "totalRows": total_rows,
                "stats": stats,
                "summary": f"{total_rows} rows x {len(cols)} columns",
                "chartSeries": chart_series,
            }

        if ext in (".csv", ".tsv"):
            with open(path, "r", encoding="utf-8-sig", errors="replace", newline="") as f:
                sample = f.read(8192)
                f.seek(0)
                delim = "\t" if ext == ".tsv" else (";" if sample.count(";") > sample.count(",") else ",")
                reader = list(csv.reader(f, delimiter=delim))
            if not reader:
                print(json.dumps(build_table([], [], 0)))
            else:
                print(json.dumps(build_table(reader[0], reader[1:], max(0, len(reader) - 1))))
        elif ext == ".xlsx":
            import openpyxl
            wb = openpyxl.load_workbook(path, read_only=True, data_only=True)
            ws = wb.active
            all_rows = []
            for r in ws.iter_rows(values_only=True):
                all_rows.append(["" if c is None else str(c) for c in r])
                if len(all_rows) > 5001:
                    break
            if not all_rows:
                print(json.dumps(build_table([], [], 0)))
            else:
                print(json.dumps(build_table(all_rows[0], all_rows[1:], max(0, len(all_rows) - 1))))
        elif ext == ".pdf":
            text = ""
            pages = 0
            if shutil.which("pdftotext"):
                res = subprocess.run(["pdftotext", path, "-"], capture_output=True, text=True, timeout=20)
                if res.returncode == 0:
                    text = res.stdout.strip()
            if not text:
                try:
                    from pypdf import PdfReader
                    r = PdfReader(path)
                    pages = len(r.pages)
                    text = "\n\n".join((p.extract_text() or "") for p in r.pages[:50]).strip()
                except Exception:
                    pass
            if text:
                print(json.dumps({"kind": "document", "title": name, "text": text[:65536], "pageCount": pages}))
            else:
                sys.exit(2)
        else:
            sys.exit(1)
    """.trimIndent()
}
