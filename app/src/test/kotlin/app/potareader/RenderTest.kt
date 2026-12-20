package app.potareader

import app.potareader.core.Detector
import app.potareader.core.Kind
import app.potareader.core.Renderer
import app.potareader.core.TextDecode
import app.potareader.formats.CsvFormat
import app.potareader.formats.JsonFormat
import app.potareader.formats.NumFmt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class RenderTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun file(name: String, text: String): File = tmp.newFile(name).also { it.writeText(text) }

    private fun zip(name: String, entries: Map<String, String>): File {
        val f = tmp.newFile(name)
        ZipOutputStream(f.outputStream()).use { z ->
            for ((path, content) in entries) {
                z.putNextEntry(ZipEntry(path))
                z.write(content.toByteArray())
                z.closeEntry()
            }
        }
        return f
    }

    private fun render(f: File, source: Boolean = false): Pair<Kind, String> {
        val det = Detector.detect(f, f.name, null)
        return det.kind to Renderer.render(Renderer.Request(f, f.name, det, showSource = source)).html
    }

    @Test fun markdown() {
        val (kind, html) = render(file("a.md", "# Title\n\n| a | b |\n|---|---|\n| 1 | 2 |\n\n- [x] done\n\n~~gone~~"))
        assertEquals(Kind.MARKDOWN, kind)
        assertTrue(html.contains("<h1>Title</h1>"))
        assertTrue(html.contains("<table>"))
        assertTrue(html.contains("type=\"checkbox\""))
        assertTrue(html.contains("<li class=\"task\">"))
        assertTrue(html.contains("<del>gone</del>"))
    }

    @Test fun markdownTableAlignment() {
        val (_, html) = render(file("t.md", "| a | b |\n|---|--:|\n| x | 1 |\n"))
        assertTrue(html.contains("<td align=\"right\">1</td>"))
        assertTrue(html.contains("td[align=right],th[align=right]{text-align:right}"))
    }

    @Test fun markdownSourceView() {
        val (_, html) = render(file("a.md", "# Title"), source = true)
        assertTrue(html.contains("class=\"code\""))
        assertFalse(html.contains("<h1>"))
    }

    @Test fun jsonPrettyPrint() {
        val pretty = JsonFormat.pretty("""{"a":[1,2,{}],"b":{"c":"x,y"},"d":[]}""")
        assertEquals("{\n  \"a\": [\n    1,\n    2,\n    {}\n  ],\n  \"b\": {\n    \"c\": \"x,y\"\n  },\n  \"d\": []\n}", pretty)
    }

    @Test fun jsonDetectedWithoutExtension() {
        val (kind, html) = render(file("data", """{"key": true}"""))
        assertEquals(Kind.JSON, kind)
        assertTrue(html.contains("class=\"a\""))
    }

    @Test fun csvQuotesAndNewlines() {
        val (rows, _) = CsvFormat.parse("a,b\n\"x, y\",\"he said \"\"hi\"\"\"\n\"multi\nline\",2\n", ',')
        assertEquals(listOf("x, y", "he said \"hi\""), rows[1])
        assertEquals("multi\nline", rows[2][0])
        assertEquals(';', CsvFormat.detectDelimiter("a;b;c\n1;2;3\n", "csv"))
    }

    @Test fun csvRendersTable() {
        val (kind, html) = render(file("t.csv", "name,qty\nspud,3\n"))
        assertEquals(Kind.CSV, kind)
        assertTrue(html.contains("<table class=\"grid\">"))
        assertTrue(html.contains("<td class=\"num\">3</td>"))
        assertTrue(html.contains("<td class=\"nw\">spud</td>"))
    }

    @Test fun codeHighlighting() {
        val (kind, html) = render(file("x.kt", "fun main() { val s = \"hi\" // c\n}"))
        assertEquals(Kind.CODE, kind)
        assertTrue(html.contains("<span class=\"k\">fun</span>"))
        assertTrue(html.contains("<span class=\"s\">&quot;hi&quot;</span>"))
        assertTrue(html.contains("<span class=\"c\">// c</span>"))
    }

    @Test fun htmlIsEscapedInTextFiles() {
        val (_, html) = render(file("x.txt", "<script>alert(1)</script>"))
        assertFalse(html.contains("<script>alert"))
        assertTrue(html.contains("&lt;script&gt;"))
    }

    @Test fun decodesLatin1AndUtf16() {
        assertEquals("Café", TextDecode.decode(byteArrayOf(0x43, 0x61, 0x66, 0xE9.toByte())))
        val utf16 = byteArrayOf(0xFF.toByte(), 0xFE.toByte()) + "hé".toByteArray(Charsets.UTF_16LE)
        assertEquals("hé", TextDecode.decode(utf16))
    }

    @Test fun docx() {
        val f = zip("d.docx", mapOf(
            "[Content_Types].xml" to "<Types/>",
            "word/document.xml" to """<w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main"><w:body>
                <w:p><w:pPr><w:pStyle w:val="Heading1"/></w:pPr><w:r><w:t>Hello</w:t></w:r></w:p>
                <w:p><w:r><w:rPr><w:b/></w:rPr><w:t>Bold</w:t></w:r><w:r><w:t xml:space="preserve"> plain</w:t></w:r></w:p>
                <w:tbl><w:tr><w:tc><w:p><w:r><w:t>Cell</w:t></w:r></w:p></w:tc></w:tr></w:tbl>
                </w:body></w:document>""",
        ))
        val (kind, html) = render(f)
        assertEquals(Kind.DOCX, kind)
        assertTrue(html, html.contains("<h1>Hello</h1>"))
        assertTrue(html.contains("<strong>Bold</strong> plain"))
        assertTrue(html.contains("<td><p>Cell</p></td>"))
    }

    @Test fun xlsx() {
        val f = zip("b.xlsx", mapOf(
            "xl/workbook.xml" to """<workbook xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main" xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships"><sheets><sheet name="Data" sheetId="1" r:id="rId1"/></sheets></workbook>""",
            "xl/_rels/workbook.xml.rels" to """<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet" Target="worksheets/sheet1.xml"/></Relationships>""",
            "xl/sharedStrings.xml" to """<sst xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main"><si><t>Spud</t></si></sst>""",
            "xl/worksheets/sheet1.xml" to """<worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main"><sheetData>
                <row r="1"><c r="A1" t="s"><v>0</v></c><c r="B1"><v>0.30000000000000004</v></c></row>
                <row r="3"><c r="C3" t="b"><v>1</v></c></row></sheetData></worksheet>""",
        ))
        val (kind, html) = render(f)
        assertEquals(Kind.XLSX, kind)
        assertTrue(html.contains("<h2 id=\"sheet1\">Data</h2>"))
        assertTrue(html.contains(">Spud<"))
        assertTrue(html, html.contains(">0.3<"))
        assertTrue(html.contains(">TRUE<"))
    }

    @Test fun pptxUsesRelationshipIdNotSlideId() {
        val f = zip("p.pptx", mapOf(
            "ppt/presentation.xml" to """<p:presentation xmlns:p="http://schemas.openxmlformats.org/presentationml/2006/main" xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships"><p:sldIdLst><p:sldId id="256" r:id="rId7"/></p:sldIdLst></p:presentation>""",
            "ppt/_rels/presentation.xml.rels" to """<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Id="rId7" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/slide" Target="slides/slide1.xml"/></Relationships>""",
            "ppt/slides/slide1.xml" to """<p:sld xmlns:p="http://schemas.openxmlformats.org/presentationml/2006/main" xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main"><p:cSld><p:spTree>
                <p:sp><p:nvSpPr><p:nvPr><p:ph type="title"/></p:nvPr></p:nvSpPr><p:txBody><a:p><a:r><a:t>Slide title</a:t></a:r></a:p></p:txBody></p:sp>
                </p:spTree></p:cSld></p:sld>""",
        ))
        val (kind, html) = render(f)
        assertEquals(Kind.PPTX, kind)
        assertTrue(html, html.contains("<h2>Slide title</h2>"))
    }

    @Test fun rtf() {
        val (kind, html) = render(file("r.rtf", """{\rtf1\ansi{\fonttbl{\f0 Arial;}}\b Bold\b0  caf\'e9 \u8364?\par}"""))
        assertEquals(Kind.RTF, kind)
        assertTrue(html, html.contains("<strong>Bold</strong>"))
        assertTrue(html.contains("café"))
        assertTrue(html.contains("€"))
        assertFalse(html.contains("Arial"))
    }

    @Test fun numberFormats() {
        assertEquals("1,234.50", NumFmt.format(1234.5, 4, null, false))
        assertEquals("42%", NumFmt.format(0.42, 9, null, false))
        assertEquals("2026-04-02", NumFmt.format(46114.0, 14, null, false))
        assertEquals("$19.99", NumFmt.format(19.99, 164, "\"$\"#,##0.00", false))
        assertEquals("(5.00)", NumFmt.format(-5.0, 39, null, false))
        assertEquals("AB", NumFmt.colName(27))
    }

    @Test fun binaryFallsBackToHex() {
        val f = tmp.newFile("blob.bin").also { it.writeBytes(ByteArray(300) { (it % 7).toByte() }) }
        val (kind, html) = render(f)
        assertEquals(Kind.BINARY, kind)
        assertTrue(html.contains("class=\"hex\""))
    }

    /** Renders every file in $POTA_SAMPLES into $POTA_OUT for eyeballing. Skipped otherwise. */
    @Test fun renderSampleDirectory() {
        val dir = System.getenv("POTA_SAMPLES")?.let { File(it) }
        assumeTrue(dir != null && dir.isDirectory)
        val out = File(System.getenv("POTA_OUT") ?: File(dir, "out").path).apply { mkdirs() }
        val report = StringBuilder()
        for (f in dir!!.listFiles()!!.filter { it.isFile }.sortedBy { it.name }) {
            val det = Detector.detect(f, f.name, null)
            if (det.kind == Kind.PDF) { report.append("${f.name}: PDF (native viewer)\n"); continue }
            val start = System.nanoTime()
            val html = Renderer.render(Renderer.Request(f, f.name, det)).html
            val ms = (System.nanoTime() - start) / 1_000_000
            File(out, f.name + ".html").writeText(html)
            val failed = html.contains("class=\"error\"")
            report.append("${f.name}: ${det.kind} ${html.length}B ${ms}ms${if (failed) "  <-- ERROR" else ""}\n")
        }
        File(out, "report.txt").writeText(report.toString())
        println(report)
    }
}
