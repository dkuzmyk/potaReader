package app.potareader.formats

import app.potareader.core.Html.esc
import java.util.zip.ZipFile

/** Converts a .docx (WordprocessingML) document to HTML. */
class DocxFormat(zipFile: ZipFile) {
    private val z = ZipDoc(zipFile)
    private val docPath = "word/document.xml"
    private val rels = z.rels(docPath)
    private val styles = Styles(safeXml(rels.values.firstOrNull { it.type.endsWith("/styles") }?.target ?: "word/styles.xml"))
    private val numbering = Numbering(safeXml(rels.values.firstOrNull { it.type.endsWith("/numbering") }?.target ?: "word/numbering.xml"))
    private val footnotes = ArrayList<String>()
    private val footnoteXml by lazy { safeXml(rels.values.firstOrNull { it.type.endsWith("/footnotes") }?.target ?: "word/footnotes.xml") }
    private val out = StringBuilder()

    private fun safeXml(path: String): XNode? = try { z.xml(path) } catch (e: Exception) { null }

    fun render(): String {
        val doc = z.xml(docPath) ?: throw IllegalArgumentException("Missing word/document.xml")
        val body = doc.child("body") ?: doc
        out.append("<article class=\"prose\">")
        blocks(body, out)
        if (footnotes.isNotEmpty()) {
            out.append("<section class=\"footnotes\"><ol>")
            for (f in footnotes) out.append("<li>").append(f).append("</li>")
            out.append("</ol></section>")
        }
        out.append("</article>")
        return out.toString()
    }

    // ---- block level -------------------------------------------------------------------------

    private fun blocks(parent: XNode, sb: StringBuilder) {
        for (el in parent.elements()) {
            when (el.name) {
                "p" -> paragraph(el, sb)
                "tbl" -> table(el, sb)
                "sdt" -> el.child("sdtContent")?.let { blocks(it, sb) }
                "customXml", "smartTag", "ins", "moveTo" -> blocks(el, sb)
                "AlternateContent" -> (el.child("Choice") ?: el.child("Fallback"))?.let { blocks(it, sb) }
            }
        }
    }

    private fun paragraph(p: XNode, sb: StringBuilder) {
        val pPr = p.child("pPr")
        val styleId = pPr?.child("pStyle")?.attr("val")
        val style = styles.resolve(styleId)
        var heading = style.heading
        pPr?.child("outlineLvl")?.attr("val")?.toIntOrNull()?.let { if (it in 0..5) heading = it + 1 }

        val extras = StringBuilder() // text boxes found inside the paragraph
        val inner = StringBuilder()
        inline(p, inner, extras)

        val cls = when (pPr?.child("jc")?.attr("val")) {
            "center" -> "center"
            "right", "end" -> "right"
            "both", "distribute" -> "justify"
            else -> null
        }
        val clsAttr = if (cls != null) " class=\"$cls\"" else ""

        val numPr = pPr?.child("numPr")
        val numId = numPr?.child("numId")?.attr("val") ?: style.numId
        val ilvl = numPr?.child("ilvl")?.attr("val")?.toIntOrNull() ?: style.ilvl ?: style.listLevel ?: 0

        when {
            numId != null && numId != "0" -> {
                val marker = numbering.next(numId, ilvl)
                sb.append("<div class=\"li\" style=\"margin-left:").append(ilvl * 1.5).append("em\">")
                sb.append("<span class=\"mk\">").append(esc(marker)).append("</span><div class=\"tx\">")
                sb.append(inner).append("</div></div>")
            }
            style.kind == "title" -> sb.append("<h1 class=\"title\">").append(inner).append("</h1>")
            style.kind == "subtitle" -> sb.append("<p class=\"subtitle\">").append(inner).append("</p>")
            heading in 1..6 -> sb.append("<h").append(heading).append(clsAttr).append('>').append(inner).append("</h").append(heading).append('>')
            style.kind == "quote" -> sb.append("<blockquote>").append(inner).append("</blockquote>")
            style.kind == "code" -> sb.append("<pre><code>").append(inner).append("</code></pre>")
            isBlank(inner) -> if (extras.isEmpty()) sb.append("<div class=\"sp\"></div>")
            else -> sb.append("<p").append(clsAttr).append('>').append(inner).append("</p>")
        }
        sb.append(extras)
    }

    private fun isBlank(sb: StringBuilder): Boolean {
        if (sb.contains("<img")) return false
        return sb.replace(Regex("<[^>]+>"), "").replace("&nbsp;", "").isBlank()
    }

    private class CellInfo(val node: XNode, val col: Int, val span: Int, val merge: Int /*0 none,1 restart,2 continue*/) {
        var rowSpan = 1
    }

    private fun table(tbl: XNode, sb: StringBuilder) {
        val rows = ArrayList<List<CellInfo>>()
        for (tr in tbl.elements()) {
            val trNodes = when (tr.name) {
                "tr" -> listOf(tr)
                "sdt" -> tr.child("sdtContent")?.elements("tr")?.toList() ?: emptyList()
                "customXml" -> tr.elements("tr").toList()
                else -> emptyList()
            }
            for (row in trNodes) {
                var col = row.child("trPr")?.child("gridBefore")?.attr("val")?.toIntOrNull() ?: 0
                val cells = ArrayList<CellInfo>()
                for (tc in cellsOf(row)) {
                    val tcPr = tc.child("tcPr")
                    val span = tcPr?.child("gridSpan")?.attr("val")?.toIntOrNull()?.coerceAtLeast(1) ?: 1
                    val vm = tcPr?.child("vMerge")
                    val merge = when {
                        vm == null -> 0
                        vm.attr("val") == "restart" -> 1
                        else -> 2
                    }
                    cells.add(CellInfo(tc, col, span, merge))
                    col += span
                }
                rows.add(cells)
            }
        }
        // Compute row spans for vertically merged cells.
        for ((r, cells) in rows.withIndex()) {
            for (c in cells) {
                if (c.merge != 1) continue
                var k = r + 1
                while (k < rows.size) {
                    val below = rows[k].firstOrNull { it.col == c.col } ?: break
                    if (below.merge != 2) break
                    c.rowSpan++
                    k++
                }
            }
        }
        sb.append("<table class=\"doc-table\">")
        for (cells in rows) {
            sb.append("<tr>")
            for (c in cells) {
                if (c.merge == 2) continue
                sb.append("<td")
                if (c.span > 1) sb.append(" colspan=\"").append(c.span).append('"')
                if (c.rowSpan > 1) sb.append(" rowspan=\"").append(c.rowSpan).append('"')
                sb.append('>')
                blocks(c.node, sb)
                sb.append("</td>")
            }
            sb.append("</tr>")
        }
        sb.append("</table>")
    }

    private fun cellsOf(row: XNode): List<XNode> {
        val out = ArrayList<XNode>()
        for (el in row.elements()) {
            when (el.name) {
                "tc" -> out.add(el)
                "sdt" -> el.child("sdtContent")?.elements("tc")?.forEach { out.add(it) }
                "customXml" -> el.elements("tc").forEach { out.add(it) }
            }
        }
        return out
    }

    // ---- inline level ------------------------------------------------------------------------

    private fun inline(node: XNode, sb: StringBuilder, extras: StringBuilder) {
        for (ch in node.children) {
            if (ch !is XNode) continue
            when (ch.name) {
                "r" -> run(ch, sb, extras)
                "hyperlink" -> {
                    val rel = ch.attr("id")?.let { rels[it] }
                    val href = when {
                        rel != null -> rel.target
                        ch.attr("anchor") != null -> "#" + ch.attr("anchor")
                        else -> null
                    }
                    if (href != null) sb.append("<a href=\"").append(esc(href)).append("\">")
                    inline(ch, sb, extras)
                    if (href != null) sb.append("</a>")
                }
                "ins", "smartTag", "customXml", "fldSimple", "bdo", "dir", "moveTo" -> inline(ch, sb, extras)
                "sdt" -> ch.child("sdtContent")?.let { inline(it, sb, extras) }
                "oMath", "oMathPara" -> sb.append("<i>").append(esc(ch.findAll("t").joinToString("") { it.text() })).append("</i>")
                "AlternateContent" -> (ch.child("Choice") ?: ch.child("Fallback"))?.let { inline(it, sb, extras) }
                "bookmarkStart" -> ch.attr("name")?.let { if (!it.startsWith("_")) sb.append("<a id=\"").append(esc(it)).append("\"></a>") }
            }
        }
    }

    private fun on(el: XNode?): Boolean = el != null && el.attr("val") !in OFF
    private val OFF = setOf("0", "false", "off", "none")

    private fun run(r: XNode, sb: StringBuilder, extras: StringBuilder) {
        val rPr = r.child("rPr")
        val content = StringBuilder()
        for (ch in r.children) {
            if (ch !is XNode) continue
            when (ch.name) {
                "t" -> content.append(esc(ch.text()))
                "tab", "ptab" -> content.append("<span class=\"tab\"></span>")
                "br" -> content.append("<br>")
                "cr" -> content.append("<br>")
                "noBreakHyphen" -> content.append("\u2011")
                "softHyphen" -> content.append("&shy;")
                "sym" -> content.append(esc(symbol(ch.attr("char"))))
                "drawing" -> drawing(ch, content, extras)
                "pict", "object" -> pict(ch, content, extras)
                "AlternateContent" -> {
                    val choice = ch.child("Choice") ?: ch.child("Fallback")
                    if (choice != null) {
                        val tmp = XNode("r", emptyMap()); tmp.children.addAll(choice.children)
                        run(tmp, content, extras)
                    }
                }
                "footnoteReference" -> {
                    val id = ch.attr("id")
                    val text = footnoteText(id)
                    if (text != null) {
                        footnotes.add(text)
                        content.append("<sup>").append(footnotes.size).append("</sup>")
                    }
                }
            }
        }
        if (content.isEmpty()) return
        var html = content.toString()
        if (rPr != null) {
            val va = rPr.child("vertAlign")?.attr("val")
            if (va == "superscript") html = "<sup>$html</sup>" else if (va == "subscript") html = "<sub>$html</sub>"
            if (on(rPr.child("strike")) || on(rPr.child("dstrike"))) html = "<s>$html</s>"
            val u = rPr.child("u")
            if (u != null && u.attr("val") != "none" && u.attr("val") != "0") html = "<u>$html</u>"
            if (on(rPr.child("i")) || on(rPr.child("iCs"))) html = "<em>$html</em>"
            if (on(rPr.child("b")) || on(rPr.child("bCs"))) html = "<strong>$html</strong>"
            val hl = rPr.child("highlight")?.attr("val")
            if (hl != null && hl != "none") html = "<mark>$html</mark>"
            if (rPr.child("rStyle")?.attr("val")?.contains("Code", ignoreCase = true) == true) html = "<code>$html</code>"
            if (on(rPr.child("vanish"))) return
        }
        sb.append(html)
    }

    private fun footnoteText(id: String?): String? {
        if (id == null) return null
        val fn = footnoteXml?.elements("footnote")?.firstOrNull { it.attr("id") == id } ?: return null
        val sb = StringBuilder()
        val extras = StringBuilder()
        for (p in fn.elements("p")) {
            if (sb.isNotEmpty()) sb.append(' ')
            inline(p, sb, extras)
        }
        return sb.toString().trim().ifEmpty { null }
    }

    private fun drawing(d: XNode, content: StringBuilder, extras: StringBuilder) {
        val blip = d.find("blip")
        if (blip != null) {
            val id = blip.attr("embed") ?: blip.attr("link")
            val ext = d.find("extent")
            val widthPx = ext?.attr("cx")?.toLongOrNull()?.let { it / 9525 }
            image(id, widthPx, d.find("docPr")?.attr("descr"), content)
        } else if (d.find("chart") != null) {
            content.append("<span class=\"ph\">Chart</span>")
        }
        d.find("txbxContent")?.let { tb ->
            extras.append("<blockquote>")
            blocks(tb, extras)
            extras.append("</blockquote>")
        }
    }

    private fun pict(p: XNode, content: StringBuilder, extras: StringBuilder) {
        p.find("imagedata")?.let { image(it.attr("id"), null, it.attr("title"), content) }
        p.find("txbxContent")?.let { tb ->
            extras.append("<blockquote>")
            blocks(tb, extras)
            extras.append("</blockquote>")
        }
    }

    private fun image(relId: String?, widthPx: Long?, alt: String?, sb: StringBuilder) {
        val rel = relId?.let { rels[it] } ?: return
        val uri = if (rel.external) null else z.imageDataUri(rel.target)
        if (uri == null) {
            sb.append("<span class=\"ph\">").append(esc(alt?.takeIf { it.isNotBlank() } ?: "Image")).append("</span>")
            return
        }
        sb.append("<img src=\"").append(uri).append('"')
        if (widthPx != null && widthPx > 0) sb.append(" style=\"width:").append(widthPx).append("px\"")
        sb.append(" alt=\"").append(esc(alt?.takeIf { it.isNotBlank() } ?: "Image")).append('"')
        sb.append('>')
    }

    private fun symbol(hex: String?): String {
        val code = hex?.toIntOrNull(16) ?: return ""
        val c = if (code >= 0xF000) code - 0xF000 else code
        return when (c) {
            0xB7, 0xA7 -> "•"
            0xFC -> "✓"
            0xFB -> "✗"
            0xE0 -> "→"
            0xD8 -> "➢"
            else -> if (c in 0x20..0x7E || c >= 0xA0) String(Character.toChars(c)) else ""
        }
    }

    // ---- styles ------------------------------------------------------------------------------

    class StyleInfo(val heading: Int, val kind: String?, val numId: String?, val ilvl: Int?, val listLevel: Int? = null)

    private class Styles(xml: XNode?) {
        private class Raw(val name: String, val basedOn: String?, val outline: Int?, val numId: String?, val ilvl: Int?)
        private val raw = HashMap<String, Raw>()
        private val cache = HashMap<String, StyleInfo>()
        private val none = StyleInfo(0, null, null, null)

        init {
            xml?.elements("style")?.forEach { s ->
                val id = s.attr("styleId") ?: return@forEach
                val pPr = s.child("pPr")
                raw[id] = Raw(
                    name = s.child("name")?.attr("val")?.lowercase().orEmpty(),
                    basedOn = s.child("basedOn")?.attr("val"),
                    outline = pPr?.child("outlineLvl")?.attr("val")?.toIntOrNull(),
                    numId = pPr?.child("numPr")?.child("numId")?.attr("val"),
                    ilvl = pPr?.child("numPr")?.child("ilvl")?.attr("val")?.toIntOrNull(),
                )
            }
        }

        fun resolve(id: String?): StyleInfo {
            if (id == null) return none
            return cache.getOrPut(id) { compute(id, 0) }
        }

        private fun compute(id: String, depth: Int): StyleInfo {
            val r = raw[id] ?: return guess(id.lowercase())
            val own = guess(r.name).let { g -> if (g.heading == 0 && g.kind == null) guess(id.lowercase()) else g }
            val heading = when {
                own.heading > 0 -> own.heading
                r.outline != null && r.outline in 0..5 -> r.outline + 1
                else -> 0
            }
            val parent = if (depth < 10 && r.basedOn != null) compute(r.basedOn, depth + 1) else none
            val nameLevel = Regex("^list(?: bullet| number| paragraph| continue)? (\\d)$").find(r.name)?.groupValues?.get(1)?.toInt()?.minus(1)
            return StyleInfo(
                heading = if (heading > 0) heading else parent.heading,
                kind = own.kind ?: parent.kind,
                numId = r.numId ?: parent.numId,
                ilvl = r.ilvl ?: parent.ilvl,
                listLevel = nameLevel ?: parent.listLevel,
            )
        }

        private fun guess(name: String): StyleInfo {
            val n = name.replace(" ", "")
            Regex("heading(\\d)").find(n)?.let { return StyleInfo(it.groupValues[1].toInt().coerceIn(1, 6), null, null, null) }
            return when {
                n == "title" -> StyleInfo(0, "title", null, null)
                n == "subtitle" -> StyleInfo(0, "subtitle", null, null)
                n == "quote" || n == "intensequote" -> StyleInfo(0, "quote", null, null)
                n.contains("code") || n == "htmlpreformatted" || n == "plaintext" -> StyleInfo(0, "code", null, null)
                else -> none
            }
        }
    }

    // ---- numbering ---------------------------------------------------------------------------

    private class Numbering(xml: XNode?) {
        class Level(val fmt: String, val text: String, val start: Int)
        private val abstract = HashMap<String, Array<Level?>>()
        private val nums = HashMap<String, String>() // numId -> abstractNumId
        private val overrides = HashMap<String, HashMap<Int, Int>>() // numId -> lvl -> start
        private val counters = HashMap<String, IntArray>() // abstractNumId -> counters
        private val seenNum = HashSet<String>()

        init {
            xml?.elements("abstractNum")?.forEach { a ->
                val id = a.attr("abstractNumId") ?: return@forEach
                val levels = arrayOfNulls<Level>(9)
                a.elements("lvl").forEach { l ->
                    val i = l.attr("ilvl")?.toIntOrNull() ?: return@forEach
                    if (i in 0..8) levels[i] = Level(
                        l.child("numFmt")?.attr("val") ?: "decimal",
                        l.child("lvlText")?.attr("val") ?: "%${i + 1}.",
                        l.child("start")?.attr("val")?.toIntOrNull() ?: 1,
                    )
                }
                abstract[id] = levels
            }
            xml?.elements("num")?.forEach { n ->
                val id = n.attr("numId") ?: return@forEach
                n.child("abstractNumId")?.attr("val")?.let { nums[id] = it }
                n.elements("lvlOverride").forEach { o ->
                    val lvl = o.attr("ilvl")?.toIntOrNull() ?: return@forEach
                    o.child("startOverride")?.attr("val")?.toIntOrNull()?.let {
                        overrides.getOrPut(id) { HashMap() }[lvl] = it
                    }
                }
            }
        }

        fun next(numId: String, ilvl: Int): String {
            val absId = nums[numId] ?: return "•"
            val levels = abstract[absId] ?: return "•"
            val lvl = ilvl.coerceIn(0, 8)
            val cnt = counters.getOrPut(absId) { IntArray(9) { Int.MIN_VALUE } }
            if (seenNum.add(numId)) {
                overrides[numId]?.forEach { (l, start) -> if (l in 0..8) cnt[l] = start - 1 }
            }
            val level = levels[lvl] ?: Level("bullet", "•", 1)
            cnt[lvl] = if (cnt[lvl] == Int.MIN_VALUE) level.start else cnt[lvl] + 1
            for (d in lvl + 1..8) cnt[d] = Int.MIN_VALUE
            if (level.fmt == "bullet") return bullet(level.text)
            if (level.fmt == "none") return ""
            var text = level.text
            for (k in 0..lvl) {
                val v = if (cnt[k] == Int.MIN_VALUE) (levels[k]?.start ?: 1) else cnt[k]
                text = text.replace("%${k + 1}", fmt(v, levels[k]?.fmt ?: "decimal"))
            }
            return text
        }

        private fun bullet(t: String): String {
            val c = t.firstOrNull() ?: return "•"
            return when (c.code) {
                0xF0B7, 0xB7, 0x2022 -> "•"
                0xF0A7, 0xA7 -> "▪"
                0xF0D8 -> "➢"
                0xF076 -> "❖"
                0xF0FC -> "✓"
                0xF0A8 -> "□"
                'o'.code -> "◦"
                else -> if (c.code in 0xF000..0xF0FF) "•" else t
            }
        }

        private fun fmt(v: Int, f: String): String = when (f) {
            "lowerLetter" -> letters(v).lowercase()
            "upperLetter" -> letters(v)
            "lowerRoman" -> roman(v).lowercase()
            "upperRoman" -> roman(v)
            "decimalZero" -> if (v < 10) "0$v" else v.toString()
            else -> v.toString()
        }

        private fun letters(v: Int): String {
            if (v <= 0) return v.toString()
            val ch = 'A' + (v - 1) % 26
            return ch.toString().repeat((v - 1) / 26 + 1)
        }

        private fun roman(v: Int): String {
            if (v <= 0 || v >= 4000) return v.toString()
            val vals = intArrayOf(1000, 900, 500, 400, 100, 90, 50, 40, 10, 9, 5, 4, 1)
            val syms = arrayOf("M", "CM", "D", "CD", "C", "XC", "L", "XL", "X", "IX", "V", "IV", "I")
            var n = v
            val sb = StringBuilder()
            for (i in vals.indices) while (n >= vals[i]) { sb.append(syms[i]); n -= vals[i] }
            return sb.toString()
        }
    }
}
