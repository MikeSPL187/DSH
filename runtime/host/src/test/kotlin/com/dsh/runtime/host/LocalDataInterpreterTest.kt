package com.dsh.runtime.host

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class LocalDataInterpreterTest {
    @Test
    fun `detects coding project markers accurately`() {
        val dir = Files.createTempDirectory("dsh-code-detect").toFile()
        try {
            val docs = File(dir, "docs").apply { mkdirs() }
            assertFalse(LocalDataInterpreter.isCodingProjectDir(docs))

            val gradleProj = File(dir, "app-proj").apply { mkdirs() }
            File(gradleProj, "build.gradle.kts").writeText("// gradle")
            assertTrue(LocalDataInterpreter.isCodingProjectDir(gradleProj))

            val gitProj = File(dir, "git-proj").apply { mkdirs() }
            File(gitProj, ".git").mkdirs()
            assertTrue(LocalDataInterpreter.isCodingProjectDir(gitProj))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `analyzes CSV, XLSX, DOCX in pure Kotlin when proot absent and returns NeedsLinuxPython for PDF`() = runBlocking {
        val root = Files.createTempDirectory("dsh-interp-test").toFile()
        try {
            val layout = RuntimeLayout(baseDir = root, nativeLibraryDir = File(root, "lib"))

            // 1. CSV
            val csvFile = File(root, "sales.csv").apply {
                writeText("Month,Amount\nJan,100\nFeb,250\n")
            }
            val csvRes = LocalDataInterpreter.analyze(csvFile, layout)
            assertTrue(csvRes is DataInterpreterResult.TableReady)
            val tableRes = csvRes as DataInterpreterResult.TableReady
            assertFalse(tableRes.usedPython)
            assertEquals(listOf("Month", "Amount"), tableRes.payload.columns)
            assertEquals(2, tableRes.payload.totalRows)

            // 2. XLSX
            val xlsxFile = File(root, "book.xlsx")
            val baos = ByteArrayOutputStream()
            ZipOutputStream(baos).use { zos ->
                zos.putNextEntry(ZipEntry("xl/worksheets/sheet1.xml"))
                zos.write(
                    """<worksheet><sheetData><row r="1"><c r="A1" t="inlineStr"><is><t>Item</t></is></c><c r="B1" t="inlineStr"><is><t>Qty</t></is></c></row><row r="2"><c r="A2" t="inlineStr"><is><t>Pen</t></is></c><c r="B2"><v>7</v></c></row></sheetData></worksheet>""".toByteArray(),
                )
                zos.closeEntry()
            }
            xlsxFile.writeBytes(baos.toByteArray())
            val xlsxRes = LocalDataInterpreter.analyze(xlsxFile, layout)
            assertTrue(xlsxRes is DataInterpreterResult.TableReady)
            assertFalse((xlsxRes as DataInterpreterResult.TableReady).usedPython)
            assertEquals(listOf("Item", "Qty"), xlsxRes.payload.columns)

            // 3. DOCX
            val docxFile = File(root, "notes.docx")
            val docxBytes = ByteArrayOutputStream()
            ZipOutputStream(docxBytes).use { zos ->
                zos.putNextEntry(ZipEntry("word/document.xml"))
                zos.write("""<w:document><w:body><w:p><w:r><w:t>Meeting summary</w:t></w:r></w:p></w:body></w:document>""".toByteArray())
                zos.closeEntry()
            }
            docxFile.writeBytes(docxBytes.toByteArray())
            val docxRes = LocalDataInterpreter.analyze(docxFile, layout)
            assertTrue(docxRes is DataInterpreterResult.DocumentText)
            assertEquals("Meeting summary", (docxRes as DataInterpreterResult.DocumentText).text)

            // 4. Valid minimal PDF -> NeedsLinuxPython without proot
            val pdfFile = File(root, "report.pdf").apply {
                writeText("%PDF-1.4\n1 0 obj\n<<>>\nendobj\nstartxref\n9\n%%EOF\n")
            }
            val pdfRes = LocalDataInterpreter.analyze(pdfFile, layout)
            assertTrue("Expected NeedsLinuxPython, got $pdfRes", pdfRes is DataInterpreterResult.NeedsLinuxPython)

            // 5. Corrupt PDF -> Failed
            val badPdf = File(root, "broken.pdf").apply { writeText("not a pdf") }
            val badPdfRes = LocalDataInterpreter.analyze(badPdf, layout)
            assertTrue(badPdfRes is DataInterpreterResult.Failed)
        } finally {
            root.deleteRecursively()
        }
    }
}
