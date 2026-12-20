package app.potareader.core

import app.potareader.formats.Cfb
import app.potareader.formats.CodeView
import app.potareader.formats.CsvFormat
import app.potareader.formats.DocFormat
import app.potareader.formats.DocxFormat
import app.potareader.formats.EpubFormat
import app.potareader.formats.HexFormat
import app.potareader.formats.JsonFormat
import app.potareader.formats.MarkdownFormat
import app.potareader.formats.OdfFormat
import app.potareader.formats.PptFormat
import app.potareader.formats.PptxFormat
import app.potareader.formats.ProtectedDocumentException
import app.potareader.formats.RtfFormat
import app.potareader.formats.XlsFormat
import app.potareader.formats.XlsxFormat
import app.potareader.formats.ZipListFormat
import java.io.File
import java.util.zip.ZipFile

/**
 * Turns a local copy of a file into a complete HTML page. Pure JVM code, so every format can be
 * unit-tested off-device. PDFs are handled natively by the app and never come through here.
 */
object Renderer {
    /** Text files larger than this are shown truncated. */
    const val TEXT_LIMIT = 8 * 1024 * 1024
    /** Rendered views (Markdown, CSV…) above this size fall back to the plain view. */
    const val RICH_LIMIT = 4 * 1024 * 1024

    class Request(
        val file: File,
        val name: String,
        val detected: Detected,
        val showSource: Boolean = false,
        val wrap: Boolean = true,
        val dark: Boolean = false,
    )

    class Result(val html: String, val title: String)

    fun render(req: Request): Result {
        val kind = req.detected.kind
        val opts = Html.Options(req.dark, req.wrap)
        val title = req.name
        return try {
            val (body, layout) = body(req)
            Result(if (layout == null) body else Html.page(title, body, layout, opts), title)
        } catch (e: ProtectedDocumentException) {
            Result(Html.page(title, Html.error("This document is password-protected", "potaReader can't open encrypted files."), Html.Layout.PROSE, opts), title)
        } catch (e: OutOfMemoryError) {
            Result(Html.page(title, Html.error("This file is too large to display", null), Html.Layout.PROSE, opts), title)
        } catch (e: Exception) {
            // Last resort: show whatever text we can find.
            val fallback = try { fallbackText(req) } catch (e2: Exception) { null }
            val msg = Html.error("Couldn't read this ${kind.label.lowercase()}", e.message ?: e.javaClass.simpleName)
            Result(Html.page(title, msg + (fallback ?: ""), Html.Layout.PROSE, opts), title)
        }
    }

    /** Returns the page body and its layout; a null layout means the body is already a full page. */
    private fun body(req: Request): Pair<String, Html.Layout?> {
        val f = req.file
        val ext = req.detected.ext
        when (req.detected.kind) {
            Kind.DOCX -> return ZipFile(f).use { DocxFormat(it).render() } to Html.Layout.PROSE
            Kind.XLSX -> return ZipFile(f).use { XlsxFormat(it).render() } to Html.Layout.GRID
            Kind.PPTX -> return ZipFile(f).use { PptxFormat(it).render() } to Html.Layout.PROSE
            Kind.ODT, Kind.ODP -> return ZipFile(f).use { OdfFormat(it).render() } to Html.Layout.PROSE
            Kind.ODS -> return ZipFile(f).use { OdfFormat(it).render() } to Html.Layout.GRID
            Kind.EPUB -> return ZipFile(f).use { EpubFormat(it).render() } to Html.Layout.PROSE
            Kind.ARCHIVE -> return ZipFile(f).use { ZipListFormat.render(it) } to Html.Layout.GRID
            Kind.DOC -> return DocFormat.render(Cfb(f.readBytes())) to Html.Layout.PROSE
            Kind.XLS -> return XlsFormat.render(Cfb(f.readBytes())) to Html.Layout.GRID
            Kind.PPT -> return PptFormat.render(Cfb(f.readBytes())) to Html.Layout.PROSE
            Kind.PROTECTED -> throw ProtectedDocumentException()
            Kind.RTF -> {
                val text = String(f.readBytes(), Charsets.ISO_8859_1)
                return RtfFormat(text).render() to Html.Layout.PROSE
            }
            Kind.IMAGE -> return "<img src=\"https://potareader.local/raw\" alt=\"\">" to Html.Layout.MEDIA
            Kind.BINARY -> {
                val bytes = f.inputStream().use { input -> ByteArray(minOf(f.length(), HexFormat.LIMIT.toLong()).toInt()).also { readFully(input, it) } }
                return HexFormat.render(bytes, f.length()) to Html.Layout.CODE
            }
            Kind.PDF -> return Html.error("PDF", "PDFs open in the page viewer.") to Html.Layout.PROSE
            else -> {}
        }

        // Text family.
        val loaded = TextDecode.load(f, TEXT_LIMIT)
        val text = loaded.text
        val note = if (loaded.truncated) {
            Html.note("Large file: showing the first ${TEXT_LIMIT / (1024 * 1024)} MB of ${String.format("%.1f", loaded.totalBytes / 1048576.0)} MB.")
        } else ""
        val rich = !req.showSource && text.length <= RICH_LIMIT
        return when (req.detected.kind) {
            Kind.MARKDOWN -> if (rich) note + MarkdownFormat.render(text) to Html.Layout.PROSE else code(note, text, "md")
            Kind.JSON -> if (rich) note + JsonFormat.render(text, lines = false) to Html.Layout.CODE else code(note, text, "json")
            Kind.JSONL -> if (rich) note + JsonFormat.render(text, lines = true) to Html.Layout.CODE else code(note, text, "json")
            Kind.CSV, Kind.TSV -> if (rich) CsvFormat.render(text, if (req.detected.kind == Kind.TSV && ext.isEmpty()) "tsv" else ext, loaded.truncated) to Html.Layout.GRID
            else code(note, text, ext)
            Kind.HTML -> if (rich) text to null else code(note, text, "html")
            Kind.SVG -> if (rich) "<img src=\"https://potareader.local/raw\" alt=\"\">" to Html.Layout.MEDIA else code(note, text, "svg")
            Kind.XML -> code(note, text, "xml")
            else -> code(note, text, ext)
        }
    }

    private fun code(note: String, text: String, ext: String): Pair<String, Html.Layout> =
        (note + CodeView.render(text, ext)) to Html.Layout.CODE

    private fun readFully(input: java.io.InputStream, b: ByteArray) {
        var off = 0
        while (off < b.size) {
            val r = input.read(b, off, b.size - off)
            if (r < 0) break
            off += r
        }
    }

    /** Pulls readable text out of anything: zip XML parts or printable byte runs. */
    private fun fallbackText(req: Request): String? {
        val f = req.file
        val sb = StringBuilder()
        try {
            ZipFile(f).use { zip ->
                val parts = zip.entries().toList().filter { it.name.endsWith(".xml") && it.size < 8_000_000 }
                for (e in parts.sortedBy { it.name }) {
                    val xml = zip.getInputStream(e).use { String(it.readBytes(), Charsets.UTF_8) }
                    val t = xml.replace(Regex("<[^>]+>"), " ").replace(Regex("\\s+"), " ").trim()
                    if (t.length > 20) sb.append(t).append("\n\n")
                }
            }
        } catch (_: Exception) {
            val bytes = f.inputStream().use { input -> ByteArray(minOf(f.length(), 4L shl 20).toInt()).also { readFully(input, it) } }
            val run = StringBuilder()
            for (b in bytes) {
                val c = b.toInt() and 0xFF
                if (c in 0x20..0x7E || c == 9) run.append(c.toChar()) else {
                    if (run.length >= 6) sb.append(run).append('\n')
                    run.setLength(0)
                }
            }
        }
        if (sb.isBlank()) return null
        return "<h3>Text found in the file</h3>" + CodeView.render(sb.toString().take(2_000_000), "txt")
    }
}
