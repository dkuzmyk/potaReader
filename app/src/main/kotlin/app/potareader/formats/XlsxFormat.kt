package app.potareader.formats

import app.potareader.core.Html
import org.xml.sax.Attributes
import org.xml.sax.InputSource
import org.xml.sax.SAXException
import org.xml.sax.helpers.DefaultHandler
import java.util.zip.ZipFile

/** Converts an .xlsx workbook to HTML tables, one per sheet. */
class XlsxFormat(zipFile: ZipFile) {
    private val z = ZipDoc(zipFile)

    companion object {
        const val MAX_ROWS = 3000
        const val MAX_COLS = 120
        const val MAX_CELLS = 150_000
    }

    private class Sheet(val name: String, val path: String)

    fun render(): String {
        val wbPath = "xl/workbook.xml"
        val wb = z.xml(wbPath) ?: throw IllegalArgumentException("Missing xl/workbook.xml")
        val rels = z.rels(wbPath)
        val date1904 = wb.child("workbookPr")?.attr("date1904").let { it == "1" || it == "true" }
        val sheets = wb.child("sheets")?.elements("sheet")?.mapNotNull { s ->
            val rel = (s.attr("r:id") ?: s.attr("id"))?.let { rels[it] } ?: return@mapNotNull null
            if (rel.external || !rel.type.endsWith("/worksheet")) return@mapNotNull null
            Sheet(s.attr("name") ?: "Sheet", rel.target)
        }?.toList().orEmpty()

        val sstPath = rels.values.firstOrNull { it.type.endsWith("/sharedStrings") }?.target ?: "xl/sharedStrings.xml"
        val strings = readSharedStrings(sstPath)
        val stylesPath = rels.values.firstOrNull { it.type.endsWith("/styles") }?.target ?: "xl/styles.xml"
        val styles = readStyles(stylesPath)

        val sb = StringBuilder()
        if (sheets.isEmpty()) sb.append(Html.note("This workbook has no worksheets (it may contain only charts)."))
        Grid.tabs(sheets.map { it.name }, sb)
        sheets.forEachIndexed { i, sheet ->
            sb.append("<h2 id=\"sheet").append(i + 1).append("\">")
            Html.escTo(sb, sheet.name)
            sb.append("</h2>")
            try {
                renderSheet(sheet.path, strings, styles, date1904, sb)
            } catch (e: Exception) {
                sb.append(Html.note("Couldn't read this sheet: ${e.message}"))
            }
        }
        return sb.toString()
    }

    private fun readSharedStrings(path: String): List<String> {
        val e = z.zip.getEntry(path) ?: return emptyList()
        val list = ArrayList<String>()
        val handler = object : DefaultHandler() {
            val sb = StringBuilder()
            var inSi = false
            var inT = false
            var inPhonetic = 0
            override fun startElement(uri: String?, ln: String?, qn: String?, a: Attributes) {
                when (XNode.localName(ln, qn)) {
                    "si" -> { inSi = true; sb.setLength(0) }
                    "t" -> inT = true
                    "rPh" -> inPhonetic++
                }
            }
            override fun endElement(uri: String?, ln: String?, qn: String?) {
                when (XNode.localName(ln, qn)) {
                    "si" -> { inSi = false; list.add(sb.toString()) }
                    "t" -> inT = false
                    "rPh" -> inPhonetic--
                }
            }
            override fun characters(ch: CharArray, start: Int, length: Int) {
                if (inSi && inT && inPhonetic == 0) sb.append(ch, start, length)
            }
        }
        z.zip.getInputStream(e).use { XNode.newParser().parse(InputSource(it), handler) }
        return list
    }

    /** Number format per cell style index (cellXfs). */
    private class Styles(val fmtIds: IntArray, val codes: Map<Int, String>)

    private fun readStyles(path: String): Styles {
        val xml = try { z.xml(path) } catch (e: Exception) { null } ?: return Styles(IntArray(0), emptyMap())
        val codes = HashMap<Int, String>()
        xml.child("numFmts")?.elements("numFmt")?.forEach { f ->
            val id = f.attr("numFmtId")?.toIntOrNull() ?: return@forEach
            codes[id] = f.attr("formatCode").orEmpty()
        }
        val ids = xml.child("cellXfs")?.elements("xf")?.map { it.attr("numFmtId")?.toIntOrNull() ?: 0 }?.toList().orEmpty()
        return Styles(ids.toIntArray(), codes)
    }

    private class StopParsing : SAXException("enough")

    private fun renderSheet(path: String, strings: List<String>, styles: Styles, date1904: Boolean, sb: StringBuilder) {
        val entry = z.zip.getEntry(path) ?: throw IllegalArgumentException("missing $path")
        val cells = HashMap<Int, HashMap<Int, Cell>>()
        val merges = ArrayList<IntArray>()
        var maxRow = -1
        var maxCol = -1
        var cellCount = 0
        var truncated = false

        val handler = object : DefaultHandler() {
            var rowIdx = -1
            var colIdx = -1
            var type: String? = null
            var style = 0
            val value = StringBuilder()
            var inV = false
            var inT = false
            var inIs = false

            override fun startElement(uri: String?, ln: String?, qn: String?, a: Attributes) {
                when (XNode.localName(ln, qn)) {
                    "row" -> {
                        rowIdx = a.getValue("r")?.toIntOrNull()?.minus(1) ?: (rowIdx + 1)
                        colIdx = -1
                    }
                    "c" -> {
                        val ref = a.getValue("r")?.let { NumFmt.parseRef(it) }
                        colIdx = ref?.second ?: (colIdx + 1)
                        if (ref != null) rowIdx = ref.first
                        type = a.getValue("t")
                        style = a.getValue("s")?.toIntOrNull() ?: 0
                        value.setLength(0)
                    }
                    "v" -> inV = true
                    "is" -> inIs = true
                    "t" -> inT = true
                    "mergeCell" -> a.getValue("ref")?.let { ref ->
                        val parts = ref.split(':')
                        val p1 = NumFmt.parseRef(parts[0])
                        val p2 = NumFmt.parseRef(parts.getOrElse(1) { parts[0] })
                        if (p1 != null && p2 != null) merges.add(intArrayOf(p1.first, p1.second, p2.first, p2.second))
                    }
                }
            }

            override fun endElement(uri: String?, ln: String?, qn: String?) {
                when (XNode.localName(ln, qn)) {
                    "v" -> inV = false
                    "t" -> inT = false
                    "is" -> inIs = false
                    "c" -> {
                        val raw = value.toString()
                        if (raw.isEmpty()) return
                        if (rowIdx >= MAX_ROWS || colIdx >= MAX_COLS || cellCount >= MAX_CELLS) { truncated = true; return }
                        val cell = toCell(raw, type, style, strings, styles, date1904)
                        cells.getOrPut(rowIdx) { HashMap() }[colIdx] = cell
                        cellCount++
                        if (rowIdx > maxRow) maxRow = rowIdx
                        if (colIdx > maxCol) maxCol = colIdx
                    }
                }
            }

            override fun characters(ch: CharArray, start: Int, length: Int) {
                if (inV || (inIs && inT)) value.append(ch, start, length)
            }
        }
        try {
            z.zip.getInputStream(entry).use { XNode.newParser().parse(InputSource(it), handler) }
        } catch (_: StopParsing) {}

        if (maxRow < 0) {
            sb.append(Html.note("This sheet is empty."))
            return
        }
        if (truncated) sb.append(Html.note("Large sheet: showing the first ${minOf(maxRow + 1, MAX_ROWS)} rows and ${minOf(maxCol + 1, MAX_COLS)} columns."))
        val rows = ArrayList<MutableList<Cell?>>(maxRow + 1)
        for (r in 0..maxRow) {
            val src = cells[r]
            val row = ArrayList<Cell?>(maxCol + 1)
            for (c in 0..maxCol) row.add(src?.get(c))
            rows.add(row)
        }
        Grid.applyMerges(rows, merges.filter { it[0] <= maxRow && it[1] <= maxCol }.map {
            intArrayOf(it[0], it[1], minOf(it[2], maxRow), minOf(it[3], maxCol))
        })
        Grid.html(rows, header = null, colLetters = true, sb = sb)
    }

    private fun toCell(raw: String, type: String?, style: Int, strings: List<String>, styles: Styles, date1904: Boolean): Cell {
        return when (type) {
            "s" -> Cell(strings.getOrNull(raw.trim().toIntOrNull() ?: -1) ?: "")
            "inlineStr", "str" -> Cell(raw)
            "b" -> Cell(if (raw.trim() == "1" || raw.trim() == "true") "TRUE" else "FALSE")
            "e" -> Cell(raw)
            "d" -> Cell(raw.replace('T', ' ').removeSuffix("Z"))
            else -> {
                val v = raw.trim().toDoubleOrNull() ?: return Cell(raw)
                val fmtId = styles.fmtIds.getOrElse(style) { 0 }
                val code = styles.codes[fmtId]
                val text = NumFmt.format(v, fmtId, code, date1904)
                Cell(text, numeric = !NumFmt.isDate(fmtId, code ?: NumFmt.builtin(fmtId)))
            }
        }
    }
}
