package app.potareader.formats

import app.potareader.core.Highlighter
import app.potareader.core.Html
import org.commonmark.ext.gfm.strikethrough.StrikethroughExtension
import org.commonmark.ext.gfm.tables.TablesExtension
import org.commonmark.ext.task.list.items.TaskListItemsExtension
import org.commonmark.parser.Parser
import org.commonmark.renderer.html.HtmlRenderer

/** Line-numbered code view used by every plain-text style format. */
object CodeView {
    /** Files above this size skip syntax highlighting to stay fast. */
    const val HIGHLIGHT_LIMIT = 768 * 1024

    fun render(text: String, ext: String, sb: StringBuilder = StringBuilder()): StringBuilder {
        val lines = when {
            text.length > HIGHLIGHT_LIMIT -> Highlighter.plainLines(text)
            ext == "json" || ext == "jsonl" -> Highlighter.highlight(text, Highlighter.JSON)
            ext == "diff" || ext == "patch" -> Highlighter.highlightDiff(text)
            Highlighter.isMarkup(ext) -> Highlighter.highlightMarkup(text)
            else -> Highlighter.langFor(ext)?.let { Highlighter.highlight(text, it) } ?: Highlighter.plainLines(text)
        }
        val count = if (lines.size > 1 && lines.last().isEmpty()) lines.size - 1 else lines.size
        val gutter = count.toString().length
        sb.append("<pre class=\"code\" style=\"--g:").append(gutter).append("ch\">")
        for (i in 0 until count) sb.append("<span class=\"l\">").append(lines[i]).append("</span>")
        sb.append("</pre>")
        return sb
    }
}

object MarkdownFormat {
    private val extensions = listOf(TablesExtension.create(), StrikethroughExtension.create(), TaskListItemsExtension.create())
    private val parser by lazy { Parser.builder().extensions(extensions).build() }
    private val TASK_LI = Regex("<li>(\\s*(?:<p>)?\\s*<input type=\"checkbox\")")
    private val renderer by lazy { HtmlRenderer.builder().extensions(extensions).sanitizeUrls(true).build() }

    fun render(text: String): String {
        var src = text
        val sb = StringBuilder("<article class=\"prose\">")
        // YAML front matter
        if (src.startsWith("---\n") || src.startsWith("---\r\n")) {
            val end = Regex("\\r?\\n---\\s*(\\r?\\n|$)").find(src, 3)
            if (end != null) {
                val fm = src.substring(src.indexOf('\n') + 1, end.range.first)
                sb.append("<details class=\"frontmatter\"><summary>Front matter</summary><pre>")
                Html.escTo(sb, fm)
                sb.append("</pre></details>")
                src = src.substring(end.range.last + 1)
            }
        }
        // Task-list items: mark the <li> so CSS can drop the bullet (commonmark adds no class).
        sb.append(TASK_LI.replace(renderer.render(parser.parse(src)), "<li class=\"task\">$1"))
        sb.append("</article>")
        return sb.toString()
    }
}

object JsonFormat {
    /** Re-indents JSON token by token. Tolerates comments, trailing commas and invalid input. */
    fun pretty(src: String, indent: String = "  "): String {
        val out = StringBuilder(src.length + src.length / 2)
        var level = 0
        var i = 0
        val n = src.length
        fun newline() {
            out.append('\n')
            repeat(level) { out.append(indent) }
        }
        while (i < n) {
            val c = src[i]
            when {
                c == '"' || c == '\'' -> {
                    var j = i + 1
                    while (j < n && src[j] != c) { if (src[j] == '\\') j++; j++ }
                    j = minOf(j + 1, n)
                    out.append(src, i, j)
                    i = j
                    continue
                }
                c == '{' || c == '[' -> {
                    var j = i + 1
                    while (j < n && src[j].isWhitespace()) j++
                    val close = if (c == '{') '}' else ']'
                    if (j < n && src[j] == close) {
                        out.append(c).append(close); i = j + 1; continue
                    }
                    out.append(c); level++; newline()
                }
                c == '}' || c == ']' -> { level = maxOf(0, level - 1); newline(); out.append(c) }
                c == ',' -> { out.append(','); newline() }
                c == ':' -> out.append(": ")
                c.isWhitespace() -> {}
                c == '/' && i + 1 < n && src[i + 1] == '/' -> {
                    val end = src.indexOf('\n', i).let { if (it < 0) n else it }
                    out.append(src, i, end); newline(); i = end
                    continue
                }
                c == '/' && i + 1 < n && src[i + 1] == '*' -> {
                    val end = src.indexOf("*/", i + 2).let { if (it < 0) n else it + 2 }
                    out.append(src, i, end); i = end
                    continue
                }
                else -> {
                    var j = i
                    while (j < n && !src[j].isWhitespace() && src[j] !in "{}[],:\"'") j++
                    if (j == i) j++
                    out.append(src, i, j)
                    i = j
                    continue
                }
            }
            i++
        }
        // Remove trailing spaces created by newline() before closing brackets after comments.
        return out.toString().lines().joinToString("\n") { it.trimEnd() }
    }

    fun render(text: String, lines: Boolean): StringBuilder {
        val formatted = if (lines) {
            text.lineSequence().filter { it.isNotBlank() }.joinToString("\n\n") { pretty(it.trim()) }
        } else pretty(text.trim())
        return CodeView.render(formatted, "json")
    }
}

object CsvFormat {
    const val MAX_CELLS = 200_000

    fun detectDelimiter(text: String, ext: String): Char {
        if (ext == "tsv" || ext == "tab") return '\t'
        if (ext == "psv") return '|'
        val sample = text.lineSequence().take(30).filter { it.isNotBlank() }.toList()
        if (sample.isEmpty()) return ','
        var best = ','
        var bestScore = -1.0
        for (d in charArrayOf(',', ';', '\t', '|')) {
            val counts = sample.map { line -> countOutsideQuotes(line, d) }
            val nonZero = counts.count { it > 0 }
            if (nonZero == 0) continue
            val mode = counts.groupingBy { it }.eachCount().maxByOrNull { it.value }!!
            val score = mode.value.toDouble() / sample.size * 10 + (if (mode.key > 0) mode.key.coerceAtMost(20) else 0) * 0.1 + nonZero
            if (score > bestScore) { bestScore = score; best = d }
        }
        return best
    }

    private fun countOutsideQuotes(line: String, d: Char): Int {
        var q = false
        var n = 0
        for (c in line) { if (c == '"') q = !q else if (c == d && !q) n++ }
        return n
    }

    /** RFC 4180 parser: quoted fields, doubled quotes, embedded newlines. */
    fun parse(text: String, delim: Char, maxCells: Int = MAX_CELLS): Pair<List<List<String>>, Boolean> {
        val rows = ArrayList<List<String>>()
        var row = ArrayList<String>()
        val field = StringBuilder()
        var inQuotes = false
        var i = 0
        val n = text.length
        var cells = 0
        while (i < n) {
            val c = text[i]
            if (inQuotes) {
                if (c == '"') {
                    if (i + 1 < n && text[i + 1] == '"') { field.append('"'); i++ } else inQuotes = false
                } else field.append(c)
            } else {
                when (c) {
                    '"' -> if (field.isEmpty()) inQuotes = true else field.append(c)
                    delim -> { row.add(field.toString()); field.setLength(0); cells++ }
                    '\r' -> {}
                    '\n' -> {
                        row.add(field.toString()); field.setLength(0); cells++
                        rows.add(row); row = ArrayList()
                        if (cells >= maxCells) return rows to (i + 1 < n)
                    }
                    else -> field.append(c)
                }
            }
            i++
        }
        if (field.isNotEmpty() || row.isNotEmpty()) { row.add(field.toString()); rows.add(row) }
        return rows to false
    }

    fun render(text: String, ext: String, truncatedInput: Boolean): String {
        var src = text.removePrefix("\uFEFF")
        var delim = detectDelimiter(src, ext)
        if (src.startsWith("sep=")) {
            src.getOrNull(4)?.let { delim = it }
            src = src.substringAfter('\n')
        }
        val (rows, truncated) = parse(src, delim)
        val sb = StringBuilder()
        if (rows.isEmpty()) return Html.note("This file is empty.")
        val name = when (delim) { '\t' -> "tab"; ';' -> "semicolon"; '|' -> "pipe"; else -> "comma" }
        val cols = rows.maxOf { it.size }
        val shown = if (truncated || truncatedInput) "showing the first ${rows.size - 1} rows" else "${rows.size - 1} rows"
        sb.append(Html.note("$shown × $cols columns · $name-separated"))
        val header = rows.first().map { Cell(it) }
        val body = rows.drop(1).map { r -> r.map { Cell(it, Grid.looksNumeric(it)) } }
        Grid.html(body, header, colLetters = false, sb = sb)
        return sb.toString()
    }
}

object HexFormat {
    const val LIMIT = 64 * 1024

    fun render(bytes: ByteArray, total: Long): String {
        val sb = StringBuilder()
        sb.append(Html.note("Binary file (${total} bytes). Showing the first ${minOf(total, LIMIT.toLong())} bytes as hex."))
        sb.append("<pre class=\"hex\">")
        val n = minOf(bytes.size, LIMIT)
        var off = 0
        while (off < n) {
            sb.append("<span class=\"o\">").append(String.format("%08x", off)).append("</span>  ")
            val line = StringBuilder()
            for (k in 0 until 16) {
                if (off + k < n) {
                    val b = bytes[off + k].toInt() and 0xFF
                    sb.append(String.format("%02x ", b))
                    line.append(if (b in 0x20..0x7E) b.toChar() else '.')
                } else sb.append("   ")
                if (k == 7) sb.append(' ')
            }
            sb.append(" <span class=\"ch\">")
            Html.escTo(sb, line)
            sb.append("</span>\n")
            off += 16
        }
        sb.append("</pre>")
        return sb.toString()
    }
}

object ZipListFormat {
    fun render(zip: java.util.zip.ZipFile): String {
        val entries = zip.entries().toList()
        val rows = entries.take(5000).map { e ->
            listOf(
                Cell(e.name),
                Cell(if (e.isDirectory) "" else humanSize(e.size), numeric = true),
                Cell(if (e.time > 0) java.text.SimpleDateFormat("yyyy-MM-dd HH:mm", java.util.Locale.US).format(java.util.Date(e.time)) else ""),
            )
        }
        val sb = StringBuilder()
        sb.append(Html.note("ZIP archive with ${entries.size} entries" + if (entries.size > 5000) " (showing 5000)" else ""))
        Grid.html(rows, listOf(Cell("Name"), Cell("Size"), Cell("Modified")), colLetters = false, sb = sb)
        return sb.toString()
    }

    fun humanSize(n: Long): String = when {
        n < 0 -> "?"
        n < 1024 -> "$n B"
        n < 1024 * 1024 -> String.format(java.util.Locale.US, "%.1f KB", n / 1024.0)
        n < 1024L * 1024 * 1024 -> String.format(java.util.Locale.US, "%.1f MB", n / 1048576.0)
        else -> String.format(java.util.Locale.US, "%.2f GB", n / 1073741824.0)
    }
}

/** Minimal EPUB reader: the spine's chapters in order, with images inlined. */
class EpubFormat(zipFile: java.util.zip.ZipFile) {
    private val z = ZipDoc(zipFile)

    fun render(): String {
        val container = z.xml("META-INF/container.xml")
        val opfPath = container?.find("rootfile")?.attr("full-path")
            ?: z.zip.entries().toList().firstOrNull { it.name.endsWith(".opf") }?.name
            ?: throw IllegalArgumentException("No package document")
        val opf = z.xml(opfPath) ?: throw IllegalArgumentException("Missing $opfPath")
        val base = opfPath.substringBeforeLast('/', "")
        val manifest = HashMap<String, Pair<String, String>>()
        opf.find("manifest")?.elements("item")?.forEach { item ->
            val id = item.attr("id") ?: return@forEach
            manifest[id] = ZipDoc.resolve(base, item.attr("href").orEmpty()) to item.attr("media-type").orEmpty()
        }
        val title = opf.find("title")?.text()
        val creator = opf.find("creator")?.text()
        val sb = StringBuilder("<article class=\"prose\">")
        if (!title.isNullOrBlank()) {
            sb.append("<h1 class=\"title\">"); Html.escTo(sb, title); sb.append("</h1>")
            if (!creator.isNullOrBlank()) { sb.append("<p class=\"subtitle\">"); Html.escTo(sb, creator); sb.append("</p>") }
        }
        val spine = opf.find("spine")?.elements("itemref")?.mapNotNull { manifest[it.attr("idref")]?.first }?.toList().orEmpty()
        for (path in spine) {
            val html = z.text(path) ?: continue
            val dir = path.substringBeforeLast('/', "")
            var body = Regex("(?is)<body[^>]*>(.*)</body>").find(html)?.groupValues?.get(1) ?: html
            body = body.replace(Regex("(?is)<script.*?</script>"), "").replace(Regex("(?is)<style.*?</style>"), "")
            // Inline images (img src and SVG image href).
            body = Regex("(?i)(<img[^>]*?\\ssrc=|<image[^>]*?\\s(?:xlink:)?href=)([\"'])([^\"']+)\\2").replace(body) { m ->
                val src = m.groupValues[3]
                val uri = if (src.startsWith("data:")) src else z.imageDataUri(ZipDoc.resolve(dir, src.substringBefore('#')))
                m.groupValues[1] + m.groupValues[2] + (uri ?: "") + m.groupValues[2]
            }
            // Cross-chapter links become in-page anchors.
            body = Regex("(?i)href=([\"'])[^\"'#]*\\.x?html?#([^\"']+)\\1").replace(body) { m -> "href=${m.groupValues[1]}#${m.groupValues[2]}${m.groupValues[1]}" }
            sb.append("<section class=\"chapter\">").append(body).append("</section>")
        }
        sb.append("</article>")
        return sb.toString()
    }
}
