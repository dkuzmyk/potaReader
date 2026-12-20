package app.potareader.formats

import app.potareader.core.Html
import app.potareader.core.Html.esc
import java.util.zip.ZipFile

/** Converts a .pptx presentation to a column of slide cards. */
class PptxFormat(zipFile: ZipFile) {
    private val z = ZipDoc(zipFile)

    fun render(): String {
        val presPath = "ppt/presentation.xml"
        val pres = z.xml(presPath) ?: throw IllegalArgumentException("Missing ppt/presentation.xml")
        val rels = z.rels(presPath)
        val slides = pres.child("sldIdLst")?.elements("sldId")?.mapNotNull { s ->
            s.attr("r:id")?.let { rels[it] }
        }?.map { it.target }?.toList()
            ?: rels.values.filter { it.type.endsWith("/slide") }.map { it.target }.sortedBy { slideNumber(it) }

        val sb = StringBuilder()
        if (slides.isEmpty()) sb.append(Html.note("This presentation has no slides."))
        slides.forEachIndexed { i, path ->
            sb.append("<section class=\"slide\" id=\"slide").append(i + 1).append("\"><div class=\"slide-no\">Slide ").append(i + 1).append("</div>")
            try {
                renderSlide(path, sb)
            } catch (e: Exception) {
                sb.append(Html.note("Couldn't read this slide: ${e.message}"))
            }
            sb.append("</section>")
        }
        return sb.toString()
    }

    private fun slideNumber(path: String) = Regex("(\\d+)\\.xml$").find(path)?.groupValues?.get(1)?.toIntOrNull() ?: 0

    private fun renderSlide(path: String, sb: StringBuilder) {
        val slide = z.xml(path) ?: return
        val rels = z.rels(path)
        val tree = slide.find("spTree") ?: return
        val titles = StringBuilder()
        val body = StringBuilder()
        shapes(tree, rels, titles, body)
        sb.append(titles).append(body)
        if (titles.isEmpty() && body.isEmpty()) sb.append("<p class=\"subtitle\">(No text on this slide)</p>")

        // Speaker notes
        val notesRel = rels.values.firstOrNull { it.type.endsWith("/notesSlide") }
        if (notesRel != null) {
            val notes = try { z.xml(notesRel.target) } catch (e: Exception) { null }
            val text = StringBuilder()
            notes?.find("spTree")?.elements("sp")?.forEach { sp ->
                val ph = sp.find("ph")
                if (ph?.attr("type") == "body") sp.child("txBody")?.let { paragraphs(it, text, bullets = false) }
            }
            if (text.isNotBlank()) sb.append("<div class=\"notes\"><strong>Notes</strong>").append(text).append("</div>")
        }
    }

    private fun shapes(parent: XNode, rels: Map<String, ZipDoc.Rel>, titles: StringBuilder, body: StringBuilder) {
        for (el in parent.elements()) {
            when (el.name) {
                "sp" -> {
                    val ph = el.find("nvPr")?.child("ph")
                    val type = ph?.attr("type")
                    val tx = el.child("txBody") ?: continue
                    when (type) {
                        "title", "ctrTitle" -> {
                            val t = StringBuilder(); paragraphs(tx, t, bullets = false, plain = true)
                            if (t.isNotBlank()) titles.append("<h2>").append(t).append("</h2>")
                        }
                        "subTitle" -> {
                            val t = StringBuilder(); paragraphs(tx, t, bullets = false)
                            if (t.isNotBlank()) titles.append("<div class=\"subtitle\">").append(t).append("</div>")
                        }
                        "sldNum", "dt", "ftr", "hdr" -> {}
                        else -> paragraphs(tx, body, bullets = ph != null)
                    }
                }
                "pic" -> {
                    val id = el.find("blip")?.attr("embed")
                    val rel = id?.let { rels[it] }
                    val uri = if (rel != null && !rel.external) z.imageDataUri(rel.target) else null
                    val alt = el.find("cNvPr")?.attr("descr")
                    if (uri != null) body.append("<p><img src=\"").append(uri).append("\" alt=\"").append(esc(alt?.takeIf { it.isNotBlank() } ?: "Image")).append("\"></p>")
                    else body.append("<p><span class=\"ph\">").append(esc(alt?.ifBlank { null } ?: "Image")).append("</span></p>")
                }
                "graphicFrame" -> {
                    val tbl = el.find("tbl")
                    when {
                        tbl != null -> table(tbl, body)
                        el.find("chart") != null -> body.append("<p><span class=\"ph\">Chart</span></p>")
                        el.find("relIds") != null -> body.append("<p><span class=\"ph\">Diagram</span></p>")
                    }
                }
                "grpSp" -> shapes(el, rels, titles, body)
                "AlternateContent" -> (el.child("Choice") ?: el.child("Fallback"))?.let { shapes(it, rels, titles, body) }
            }
        }
    }

    private fun table(tbl: XNode, sb: StringBuilder) {
        sb.append("<table class=\"doc-table\">")
        for (tr in tbl.elements("tr")) {
            sb.append("<tr>")
            for (tc in tr.elements("tc")) {
                if (tc.attr("hMerge") == "1" || tc.attr("vMerge") == "1") continue
                sb.append("<td")
                tc.attr("gridSpan")?.toIntOrNull()?.takeIf { it > 1 }?.let { sb.append(" colspan=\"").append(it).append('"') }
                tc.attr("rowSpan")?.toIntOrNull()?.takeIf { it > 1 }?.let { sb.append(" rowspan=\"").append(it).append('"') }
                sb.append('>')
                tc.child("txBody")?.let { paragraphs(it, sb, bullets = false) }
                sb.append("</td>")
            }
            sb.append("</tr>")
        }
        sb.append("</table>")
    }

    /**
     * Renders DrawingML paragraphs. Body placeholders inherit bullets from the slide master, so
     * they are shown as a list unless a paragraph explicitly turns bullets off.
     */
    private fun paragraphs(txBody: XNode, sb: StringBuilder, bullets: Boolean, plain: Boolean = false) {
        var listOpen = false
        for (p in txBody.elements("p")) {
            val text = StringBuilder()
            runs(p, text)
            if (text.isBlank()) {
                if (listOpen) { sb.append("</ul>"); listOpen = false }
                continue
            }
            if (plain) {
                if (sb.isNotEmpty()) sb.append("<br>")
                sb.append(text)
                continue
            }
            val pPr = p.child("pPr")
            val lvl = pPr?.attr("lvl")?.toIntOrNull() ?: 0
            val explicitBullet = pPr?.child("buChar") != null || pPr?.child("buAutoNum") != null
            val noBullet = pPr?.child("buNone") != null
            val asBullet = (bullets || explicitBullet) && !noBullet
            if (asBullet) {
                if (!listOpen) { sb.append("<ul>"); listOpen = true }
                sb.append("<li")
                if (lvl > 0) sb.append(" style=\"margin-left:").append(lvl * 1.2).append("em\"")
                sb.append('>').append(text).append("</li>")
            } else {
                if (listOpen) { sb.append("</ul>"); listOpen = false }
                val algn = when (pPr?.attr("algn")) { "ctr" -> " class=\"center\""; "r" -> " class=\"right\""; else -> "" }
                sb.append("<p").append(algn).append('>').append(text).append("</p>")
            }
        }
        if (listOpen) sb.append("</ul>")
    }

    private fun runs(p: XNode, sb: StringBuilder) {
        for (r in p.elements()) {
            when (r.name) {
                "r", "fld" -> {
                    val t = r.child("t")?.text() ?: continue
                    var html = esc(t)
                    val rPr = r.child("rPr")
                    if (rPr != null) {
                        if (rPr.attr("b") == "1" || rPr.attr("b") == "true") html = "<strong>$html</strong>"
                        if (rPr.attr("i") == "1" || rPr.attr("i") == "true") html = "<em>$html</em>"
                        val u = rPr.attr("u")
                        if (u != null && u != "none") html = "<u>$html</u>"
                        if (rPr.attr("strike").let { it != null && it != "noStrike" }) html = "<s>$html</s>"
                        val base = rPr.attr("baseline")?.toIntOrNull() ?: 0
                        if (base > 0) html = "<sup>$html</sup>" else if (base < 0) html = "<sub>$html</sub>"
                    }
                    sb.append(html)
                }
                "br" -> sb.append("<br>")
            }
        }
    }
}
