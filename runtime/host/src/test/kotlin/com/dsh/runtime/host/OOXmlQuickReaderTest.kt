package com.dsh.runtime.host

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class OOXmlQuickReaderTest {
    private fun zipOf(vararg entries: Pair<String, ByteArray>): ByteArray {
        val baos = ByteArrayOutputStream()
        ZipOutputStream(baos).use { zos ->
            for ((name, bytes) in entries) {
                zos.putNextEntry(ZipEntry(name))
                zos.write(bytes)
                zos.closeEntry()
            }
        }
        return baos.toByteArray()
    }

    @Test
    fun `extracts valid xlsx sharedStrings, inline strings, sparse cells, and numeric stats`() {
        val sharedStrings = """
            <?xml version="1.0" encoding="UTF-8"?>
            <sst xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">
              <si><t>Category</t></si>
              <si><t>Score</t></si>
              <si><t>Note</t></si>
              <si><r><t>Alpha</t></r><r><t>-1</t></r></si>
              <si><t>Beta</t></si>
            </sst>
        """.trimIndent().toByteArray(Charsets.UTF_8)

        val sheet1 = """
            <?xml version="1.0" encoding="UTF-8"?>
            <worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">
              <sheetData>
                <row r="1">
                  <c r="A1" t="s"><v>0</v></c>
                  <c r="B1" t="s"><v>1</v></c>
                  <c r="C1" t="s"><v>2</v></c>
                </row>
                <row r="2">
                  <c r="A2" t="s"><v>3</v></c>
                  <c r="B2"><v>10.5</v></c>
                  <c r="C2" t="inlineStr"><is><t>ok</t></is></c>
                </row>
                <row r="3">
                  <c r="A3" t="s"><v>4</v></c>
                  <c r="B3"><v>20.5</v></c>
                </row>
              </sheetData>
            </worksheet>
        """.trimIndent().toByteArray(Charsets.UTF_8)

        val bytes = zipOf(
            "xl/worksheets/sheet1.xml" to sheet1,
            "xl/sharedStrings.xml" to sharedStrings,
        )
        val payload = OOXmlQuickReader.readXlsx(ByteArrayInputStream(bytes), title = "grades.xlsx")
        assertEquals(listOf("Category", "Score", "Note"), payload.columns)
        assertEquals(2, payload.totalRows)
        assertEquals(listOf("Alpha-1", "10.5", "ok"), payload.rows[0])
        assertEquals(listOf("Beta", "20.5", ""), payload.rows[1])
        assertEquals(15.5, payload.stats[1].mean!!, 0.001)
        assertNotNull(payload.chartSeries)
    }

    @Test
    fun `extracts valid docx text with paragraphs and tabs`() {
        val docXml = """
            <?xml version="1.0" encoding="UTF-8"?>
            <w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">
              <w:body>
                <w:p><w:r><w:t>Hello</w:t><w:tab/><w:t>DSH</w:t></w:r></w:p>
                <w:p><w:r><w:t>Second paragraph</w:t></w:r></w:p>
              </w:body>
            </w:document>
        """.trimIndent().toByteArray(Charsets.UTF_8)

        val bytes = zipOf("word/document.xml" to docXml)
        val text = OOXmlQuickReader.readDocx(ByteArrayInputStream(bytes))
        assertEquals("Hello\tDSH\nSecond paragraph", text)
    }

    @Test
    fun `rejects Zip Slip, decompression bombs over 16 MiB, and XXE doctype`() {
        val zipSlipBytes = zipOf(
            "../../evil.txt" to "pwn".toByteArray(),
            "word/document.xml" to "<w:document><w:body><w:p><w:r><w:t>Hi</w:t></w:r></w:p></w:body></w:document>".toByteArray(),
        )
        val zipSlipRes = runCatching { OOXmlQuickReader.readDocx(ByteArrayInputStream(zipSlipBytes)) }
        assertTrue(zipSlipRes.isFailure)

        val bombPayload = ByteArray(17 * 1024 * 1024) { 'A'.code.toByte() }
        val bombBytes = zipOf(
            "xl/media/bomb.txt" to bombPayload,
            "word/document.xml" to "<w:document/>".toByteArray(),
        )
        val bombRes = runCatching { OOXmlQuickReader.readDocx(ByteArrayInputStream(bombBytes)) }
        assertTrue(bombRes.isFailure)

        val xxeXml = """
            <?xml version="1.0" encoding="UTF-8"?>
            <!DOCTYPE foo [<!ENTITY xxe SYSTEM "file:///etc/passwd">]>
            <w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">
              <w:body><w:p><w:r><w:t>&xxe;</w:t></w:r></w:p></w:body>
            </w:document>
        """.trimIndent().toByteArray(Charsets.UTF_8)
        val xxeZip = zipOf("word/document.xml" to xxeXml)
        val xxeRes = runCatching { OOXmlQuickReader.readDocx(ByteArrayInputStream(xxeZip)) }
        // Either rejected by disallow-doctype-decl or entity resolved to empty string (never leaks /etc/passwd):
        if (xxeRes.isSuccess) {
            assertTrue(xxeRes.getOrThrow().isBlank())
        }
    }
}
