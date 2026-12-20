package app.potareader.formats

import app.potareader.core.Html

/** One cell of a spreadsheet-like grid. */
class Cell(val text: String, val numeric: Boolean = false) {
    var colSpan = 1
    var rowSpan = 1
    /** True when this cell is covered by another cell's span and must not be emitted. */
    var covered = false
}

/** Renders rows of cells as a sticky-header HTML table. */
object Grid {
    private val NUMERIC = Regex("^[-+(]?[\$€£¥]?\\s?[\\d.,]*\\d[\\d.,]*\\s?%?\\)?$")

    /** Short single-token cells (dates, ids) never wrap; wrapping "2026-04-02" at the hyphen reads badly. */
    private const val NOWRAP_MAX = 24

    fun looksNumeric(s: String): Boolean = s.length < 40 && NUMERIC.matches(s.trim())

    /**
     * @param header first row rendered in <thead> (e.g. CSV header), or null.
     * @param colLetters when true, adds an A/B/C… header row (spreadsheets).
     * @param rowLabels labels for the row-number column; null means 1..n.
     */
    fun html(
        rows: List<List<Cell?>>,
        header: List<Cell?>?,
        colLetters: Boolean,
        rowLabels: List<String>? = null,
        sb: StringBuilder = StringBuilder(),
    ): StringBuilder {
        val cols = maxOf(rows.maxOfOrNull { it.size } ?: 0, header?.size ?: 0)
        sb.append("<table class=\"grid\">")
        if (colLetters || header != null) {
            sb.append("<thead>")
            if (colLetters) {
                sb.append("<tr><th class=\"rn\"></th>")
                for (c in 0 until cols) sb.append("<th class=\"col\">").append(NumFmt.colName(c)).append("</th>")
                sb.append("</tr>")
            }
            if (header != null) {
                sb.append("<tr><th class=\"rn\"></th>")
                for (c in 0 until cols) {
                    val cell = header.getOrNull(c)
                    sb.append("<th>")
                    if (cell != null) Html.escTo(sb, cell.text)
                    sb.append("</th>")
                }
                sb.append("</tr>")
            }
            sb.append("</thead>")
        }
        sb.append("<tbody>")
        for ((r, row) in rows.withIndex()) {
            sb.append("<tr><td class=\"rn\">").append(rowLabels?.getOrNull(r) ?: (r + 1).toString()).append("</td>")
            var c = 0
            while (c < cols) {
                val cell = row.getOrNull(c)
                if (cell != null && cell.covered) { c++; continue }
                sb.append("<td")
                if (cell != null) {
                    if (cell.numeric) sb.append(" class=\"num\"")
                    else if (cell.text.length in 1..NOWRAP_MAX && cell.text.none { it.isWhitespace() }) sb.append(" class=\"nw\"")
                    if (cell.colSpan > 1) sb.append(" colspan=\"").append(cell.colSpan).append('"')
                    if (cell.rowSpan > 1) sb.append(" rowspan=\"").append(cell.rowSpan).append('"')
                }
                sb.append('>')
                if (cell != null) Html.escTo(sb, cell.text)
                sb.append("</td>")
                c++
            }
            sb.append("</tr>")
        }
        sb.append("</tbody></table>")
        return sb
    }

    /** Applies merged ranges (0-based, inclusive) to a dense grid. */
    fun applyMerges(rows: MutableList<MutableList<Cell?>>, merges: List<IntArray>) {
        for (m in merges) {
            val (r1, c1, r2, c2) = m.toList()
            if (r1 >= rows.size) continue
            val top = rows[r1]
            while (top.size <= c1) top.add(null)
            val cell = top[c1] ?: Cell("").also { top[c1] = it }
            val lastRow = minOf(r2, rows.size - 1)
            cell.rowSpan = lastRow - r1 + 1
            cell.colSpan = c2 - c1 + 1
            for (r in r1..lastRow) {
                val row = rows[r]
                while (row.size <= c2) row.add(null)
                for (c in c1..c2) {
                    if (r == r1 && c == c1) continue
                    row[c] = (row[c] ?: Cell("")).also { it.covered = true }
                }
            }
        }
    }

    /** Sheet navigation chips for multi-sheet workbooks. */
    fun tabs(names: List<String>, sb: StringBuilder) {
        if (names.size < 2) return
        sb.append("<nav class=\"tabs\">")
        names.forEachIndexed { i, n ->
            sb.append("<a href=\"#sheet").append(i + 1).append("\">")
            Html.escTo(sb, n)
            sb.append("</a>")
        }
        sb.append("</nav>")
    }
}
