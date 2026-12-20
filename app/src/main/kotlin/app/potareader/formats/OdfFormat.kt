package app.potareader.formats

import app.potareader.core.Html
import app.potareader.core.Html.esc
import java.util.zip.ZipFile

/** Converts OpenDocument text, spreadsheets and presentations (content.xml) to HTML. */
class OdfFormat(zipFile: ZipFile) {
    private val z = ZipDoc(zipFile)

    private class TextStyle(val bold: Boolean, val italic: Boolean, val underline: Boolean, val strike: Boolean, val pos: Int)

    private val styles = HashMap<String, TextStyle>()
    private val notes = ArrayList<String>()
    private var slideNo = 0
    private var sheetNo = 0
    private val sheetNames = ArrayList<String>()

    companion object {
        const val MAX_ROWS = 3000
        const val MAX_COLS = 120
    }

    fun render(): String {
        val content = z.xml("content.xml") ?: throw IllegalArgumentException("Missing content.xml")
        loadStyles(content.child("automatic-styles"))
        try { z.xml("styles.xml")?.let { s -> loadStyles(s.child("styles")); loadStyles(s.child("automatic-styles")) } } catch (_: Exception) {}
        val body = content.child("body") ?: content
        val sb = StringBuilder()
        val inner = StringBuilder()
        blocks(body, inner)
        val isSheet = body.child("spreadsheet") != null
        if (isSheet) Grid.tabs(sheetNames, sb) else sb.append("<article class=\"prose\">")
        sb.append(inner)
        if (notes.isNotEmpty()) {
            sb.append("<section class=\"footnotes\"><ol>")
            notes.forEach { sb.append("<li>").append(it).append("</li>") }
            sb.append("</ol></section>")
        }
        if (!isSheet) sb.append("</article>")
        return sb.toString()
    }

    fun isSpreadsheet(): Boolean = sheetNames.isNotEmpty()

    private fun loadStyles(node: XNode?) {
        node ?: return
        for (s in node.elements("style")) {
            val name = s.attr("name") ?: continue
            val tp = s.child("text-properties") ?: continue
            styles[name] = TextStyle(
                bold = tp.attr("font-weight").let { it == "bold" || (it?.toIntOrNull() ?: 0) >= 600 },
                italic = tp.attr("font-style") == "italic" || tp.attr("font-style") == "oblique",
                underline = tp.attr("text-underline-style").let { it != null && it != "none" },
                strike = tp.attr("text-line-through-style").let { it != null && it != "none" },
                pos = tp.attr("text-position").let { p ->
                    when {
                        p == null -> 0
                        p.startsWith("super") || (p.substringBefore('%').toIntOrNull() ?: 0) > 0 -> 1
                        p.startsWith("sub") || (p.substringBefore('%').toIntOrNull() ?: 0) < 0 -> -1
                        else -> 0
                    }
                },
            )
        }
    }

    private fun blocks(parent: XNode, sb: StringBuilder) {
        for (el in parent.elements()) {
            when (el.name) {
                "text", "spreadsheet", "presentation", "drawing", "section", "index-body", "table-of-content",
                "alphabetical-index", "illustration-index", "bibliography", "deletion-not", "frame-content" -> blocks(el, sb)
                "h" -> {
                    val lvl = el.attr("outline-level")?.toIntOrNull()?.coerceIn(1, 6) ?: 1
                    sb.append("<h").append(lvl).append('>')
                    inline(el, sb)
                    sb.append("</h").append(lvl).append('>')
                }
                "p" -> {
                    val inner = StringBuilder()
                    val extras = StringBuilder()
                    inline(el, inner, extras)
                    if (inner.isBlank() && extras.isEmpty()) sb.append("<div class=\"sp\"></div>")
                    else if (inner.isNotBlank()) sb.append("<p>").append(inner).append("</p>")
                    sb.append(extras)
                }
                "list" -> list(el, sb)
                "table" -> table(el, sb)
                "page" -> slide(el, sb)
                "frame" -> frame(el, sb, sb)
                "custom-shape", "rect", "ellipse", "polygon", "g" -> blocks(el, sb)
                "text-box" -> blocks(el, sb)
                "soft-page-break" -> {}
            }
        }
    }

    private fun list(el: XNode, sb: StringBuilder) {
        sb.append("<ul>")
        for (item in el.elements()) {
            if (item.name != "list-item" && item.name != "list-header") continue
            sb.append("<li>")
            val inner = StringBuilder()
            blocks(item, inner)
            // Unwrap single paragraphs for tighter lists.
            val s = inner.toString()
            sb.append(if (s.startsWith("<p>") && s.endsWith("</p>") && s.indexOf("<p>", 1) < 0) s.substring(3, s.length - 4) else s)
            sb.append("</li>")
        }
        sb.append("</ul>")
    }

    private fun slide(page: XNode, sb: StringBuilder) {
        slideNo++
        sb.append("<section class=\"slide\"><div class=\"slide-no\">Slide ").append(slideNo)
        page.attr("name")?.takeIf { !it.matches(Regex("(?i)(page|slide)\\s*\\d+")) }?.let { sb.append(" · ").append(esc(it)) }
        sb.append("</div>")
        val titles = StringBuilder()
        val body = StringBuilder()
        for (el in page.elements()) {
            when (el.name) {
                "frame" -> {
                    if (el.attr("class") == "title") {
                        val t = StringBuilder()
                        el.child("text-box")?.let { tb -> tb.elements().forEach { p -> inline(p, t); t.append(' ') } }
                        if (t.isNotBlank()) titles.append("<h2>").append(t.trim()).append("</h2>")
                    } else frame(el, body, body)
                }
                "notes" -> {
                    val n = StringBuilder()
                    el.elements("frame").forEach { f -> if (f.attr("class") == "notes") f.child("text-box")?.let { blocks(it, n) } }
                    if (n.isNotBlank()) body.append("<div class=\"notes\"><strong>Notes</strong>").append(n).append("</div>")
                }
                else -> blocks(XNode("wrap", emptyMap()).also { it.children.add(el) }, body)
            }
        }
        sb.append(titles).append(body)
        if (titles.isEmpty() && body.isEmpty()) sb.append("<p class=\"subtitle\">(No text on this slide)</p>")
        sb.append("</section>")
    }

    /** A draw:frame holds an image, a text box, a table or an embedded object. */
    private fun frame(el: XNode, inlineOut: StringBuilder, blockOut: StringBuilder) {
        el.child("image")?.let { img ->
            val href = img.attr("href")
            val uri = href?.let { if (it.startsWith("http")) null else z.imageDataUri(ZipDoc.resolve("", it)) }
            if (uri != null) inlineOut.append("<img src=\"").append(uri).append("\" alt=\"Image\">")
            else inlineOut.append("<span class=\"ph\">Image</span>")
            return
        }
        el.child("text-box")?.let { blocks(it, blockOut); return }
        el.child("table")?.let { table(it, blockOut); return }
        if (el.child("object") != null || el.child("object-ole") != null) inlineOut.append("<span class=\"ph\">Embedded object</span>")
    }

    private fun inline(node: XNode, sb: StringBuilder, extras: StringBuilder = sb) {
        var lastSpace = false
        for (ch in node.children) {
            if (ch is String) {
                // ODF collapses runs of whitespace like HTML does.
                val t = ch.replace(Regex("[\\s]+"), " ")
                if (t == " " && lastSpace) continue
                Html.escTo(sb, t)
                lastSpace = t.endsWith(" ")
                continue
            }
            ch as XNode
            lastSpace = false
            when (ch.name) {
                "span" -> {
                    val st = ch.attr("style-name")?.let { styles[it] }
                    val inner = StringBuilder()
                    inline(ch, inner, extras)
                    sb.append(wrap(inner.toString(), st))
                }
                "a" -> {
                    val href = ch.attr("href")
                    if (href != null) sb.append("<a href=\"").append(esc(href)).append("\">")
                    inline(ch, sb, extras)
                    if (href != null) sb.append("</a>")
                }
                "s" -> sb.append("&nbsp;".repeat(ch.attr("c")?.toIntOrNull()?.coerceIn(1, 100) ?: 1))
                "tab" -> sb.append("<span class=\"tab\"></span>")
                "line-break" -> sb.append("<br>")
                "note" -> {
                    val body = StringBuilder()
                    ch.child("note-body")?.elements()?.forEach { inline(it, body); body.append(' ') }
                    notes.add(body.toString().trim())
                    sb.append("<sup>").append(notes.size).append("</sup>")
                }
                "frame" -> frame(ch, sb, extras)
                "annotation", "annotation-end", "bookmark", "bookmark-start", "bookmark-end", "soft-page-break",
                "reference-mark", "reference-mark-start", "reference-mark-end", "change", "change-start", "change-end", "tracked-changes" -> {}
                "custom-shape", "rect", "g" -> blocks(ch, extras)
                else -> inline(ch, sb, extras) // fields (page-number, date, title, …) carry their display text
            }
        }
    }

    private fun wrap(html: String, st: TextStyle?): String {
        if (st == null || html.isEmpty()) return html
        var h = html
        if (st.pos > 0) h = "<sup>$h</sup>" else if (st.pos < 0) h = "<sub>$h</sub>"
        if (st.strike) h = "<s>$h</s>"
        if (st.underline) h = "<u>$h</u>"
        if (st.italic) h = "<em>$h</em>"
        if (st.bold) h = "<strong>$h</strong>"
        return h
    }

    private fun table(t: XNode, sb: StringBuilder) {
        val inSheet = t.attr("name") != null && sheetContext(t)
        val rows = ArrayList<MutableList<Cell?>>()
        val docRows = ArrayList<String>() // for text documents: rendered rows
        var truncated = false

        fun addRows(container: XNode) {
            for (el in container.elements()) {
                when (el.name) {
                    "table-header-rows", "table-rows", "table-row-group" -> addRows(el)
                    "table-row" -> {
                        val repeat = el.attr("number-rows-repeated")?.toIntOrNull()?.coerceAtLeast(1) ?: 1
                        if (inSheet) {
                            val row = ArrayList<Cell?>()
                            for (c in el.elements()) {
                                if (c.name != "table-cell" && c.name != "covered-table-cell") continue
                                val rep = c.attr("number-columns-repeated")?.toIntOrNull()?.coerceAtLeast(1) ?: 1
                                val text = c.elements("p").joinToString("\n") { p -> StringBuilder().also { inline(p, it) }.toString() }
                                    .replace("&nbsp;", " ").replace(Regex("<[^>]+>"), "").let { unescape(it) }
                                val cell = if (c.name == "covered-table-cell") Cell("").also { it.covered = true }
                                else if (text.isEmpty()) null
                                else Cell(text, numeric = c.attr("value-type").let { it == "float" || it == "percentage" || it == "currency" })
                                cell?.colSpan = c.attr("number-columns-spanned")?.toIntOrNull() ?: 1
                                cell?.rowSpan = c.attr("number-rows-spanned")?.toIntOrNull() ?: 1
                                val times = if (text.isEmpty()) minOf(rep, MAX_COLS) else minOf(rep, 50)
                                repeat(times) { if (row.size < MAX_COLS) row.add(cell) }
                            }
                            val empty = row.all { it == null || (it.text.isEmpty() && !it.covered) }
                            val times = if (empty) minOf(repeat, 200) else minOf(repeat, 200)
                            repeat(times) {
                                if (rows.size < MAX_ROWS) rows.add(ArrayList(row)) else truncated = true
                            }
                        } else {
                            val rsb = StringBuilder("<tr>")
                            for (c in el.elements()) {
                                if (c.name == "covered-table-cell") continue
                                if (c.name != "table-cell") continue
                                rsb.append("<td")
                                c.attr("number-columns-spanned")?.toIntOrNull()?.takeIf { it > 1 }?.let { rsb.append(" colspan=\"").append(it).append('"') }
                                c.attr("number-rows-spanned")?.toIntOrNull()?.takeIf { it > 1 }?.let { rsb.append(" rowspan=\"").append(it).append('"') }
                                rsb.append('>')
                                blocks(c, rsb)
                                rsb.append("</td>")
                            }
                            rsb.append("</tr>")
                            docRows.add(rsb.toString())
                        }
                    }
                }
            }
        }
        addRows(t)

        if (!inSheet) {
            sb.append("<table class=\"doc-table\">")
            docRows.forEach { sb.append(it) }
            sb.append("</table>")
            return
        }
        sheetNo++
        val name = t.attr("name") ?: "Sheet $sheetNo"
        sheetNames.add(name)
        sb.append("<h2 id=\"sheet").append(sheetNo).append("\">").append(esc(name)).append("</h2>")
        // Trim trailing empty rows and columns (ODS pads sheets to the full grid).
        while (rows.isNotEmpty() && rows.last().all { it == null || it.text.isEmpty() }) rows.removeAt(rows.size - 1)
        var maxCol = 0
        for (r in rows) {
            var last = r.size - 1
            while (last >= 0 && (r[last] == null || r[last]!!.text.isEmpty())) last--
            maxCol = maxOf(maxCol, last + 1)
        }
        for (r in rows) while (r.size > maxCol) r.removeAt(r.size - 1)
        if (rows.isEmpty()) { sb.append(Html.note("This sheet is empty.")); return }
        if (truncated) sb.append(Html.note("Large sheet: showing the first $MAX_ROWS rows."))
        // Turn spans into covered cells.
        val merges = ArrayList<IntArray>()
        rows.forEachIndexed { r, row -> row.forEachIndexed { c, cell ->
            if (cell != null && !cell.covered && (cell.colSpan > 1 || cell.rowSpan > 1)) merges.add(intArrayOf(r, c, r + cell.rowSpan - 1, c + cell.colSpan - 1))
        } }
        Grid.applyMerges(rows, merges)
        Grid.html(rows, header = null, colLetters = true, sb = sb)
    }

    private var spreadsheetMode: Boolean? = null
    private fun sheetContext(t: XNode): Boolean {
        if (spreadsheetMode == null) spreadsheetMode = z.text("mimetype")?.contains("spreadsheet") == true
        return spreadsheetMode == true
    }

    private fun unescape(s: String) = s.replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"").replace("&#39;", "'").replace("&amp;", "&")
}
