package app.potareader.formats

import app.potareader.core.Html
import app.potareader.core.Html.esc
import app.potareader.core.TextDecode

class ProtectedDocumentException : Exception("This document is password-protected.")

/**
 * Word 97–2003 (.doc): extracts the main document text via the piece table, then rebuilds
 * paragraphs and tables from Word's control characters. Formatting is not recovered.
 */
object DocFormat {

    fun extractText(cfb: Cfb): String {
        val wd = cfb.stream("WordDocument") ?: throw IllegalArgumentException("No WordDocument stream")
        if (le16(wd, 0) != 0xA5EC) throw IllegalArgumentException("Not a Word 97+ document")
        val nFib = le16(wd, 2)
        val flags = le16(wd, 0x0A)
        if (flags and 0x0100 != 0) throw ProtectedDocumentException()
        if (nFib < 101) throw IllegalArgumentException("Word 6/95 documents aren't supported")
        val table = cfb.stream(if (flags and 0x0200 != 0) "1Table" else "0Table")
            ?: throw IllegalArgumentException("Missing table stream")

        val csw = le16(wd, 32)
        val lwPos = 34 + csw * 2 + 2
        val cslw = le16(wd, 34 + csw * 2)
        val ccpText = le32(wd, lwPos + 12)
        val rgPos = lwPos + cslw * 4 + 2
        val fcClx = le32(wd, rgPos + 33 * 8)
        val lcbClx = le32(wd, rgPos + 33 * 8 + 4)
        if (fcClx <= 0 || lcbClx <= 0 || fcClx >= table.size) throw IllegalArgumentException("No piece table")

        var i = fcClx
        val end = minOf(table.size, fcClx + lcbClx)
        while (i < end && table[i].toInt() == 0x01) i += 3 + le16(table, i + 1) // skip Prc
        if (i >= end || table[i].toInt() != 0x02) throw IllegalArgumentException("Bad piece table")
        val lcb = le32(table, i + 1)
        val plc = i + 5
        val n = (lcb - 4) / 12
        if (n <= 0) return ""
        val sb = StringBuilder()
        for (k in 0 until n) {
            val cpStart = le32(table, plc + k * 4)
            val cpEnd = le32(table, plc + (k + 1) * 4)
            val pcd = plc + (n + 1) * 4 + k * 8
            val fcRaw = le32(table, pcd + 2)
            val compressed = fcRaw and 0x40000000 != 0
            val fc = fcRaw and 0x3FFFFFFF
            val len = cpEnd - cpStart
            if (len <= 0) continue
            if (compressed) {
                val off = fc / 2
                if (off < 0 || off + len > wd.size) continue
                sb.append(String(wd, off, len, TextDecode.CP1252))
            } else {
                if (fc < 0 || fc + len * 2 > wd.size) continue
                sb.append(String(wd, fc, len * 2, Charsets.UTF_16LE))
            }
            if (ccpText > 0 && sb.length >= ccpText) break
        }
        if (ccpText > 0 && sb.length > ccpText) sb.setLength(ccpText)
        return sb.toString()
    }

    fun render(cfb: Cfb): String {
        val text = extractText(cfb)
        val out = StringBuilder("<article class=\"prose\">")
        out.append(Html.note("Word 97–2003 document: showing text and tables only. Formatting isn't preserved."))
        val para = StringBuilder()
        val cells = ArrayList<String>()
        val rows = ArrayList<List<String>>()
        var fieldDepth = 0
        val fieldShowing = ArrayList<Boolean>()
        var prevWasCellEnd = false

        fun flushTable() {
            if (rows.isEmpty()) return
            out.append("<table class=\"doc-table\">")
            for (r in rows) {
                out.append("<tr>")
                r.forEach { out.append("<td>").append(it).append("</td>") }
                out.append("</tr>")
            }
            out.append("</table>")
            rows.clear()
        }

        for (ch in text) {
            val showing = fieldShowing.isEmpty() || fieldShowing.last()
            when (ch) {
                '\u0013' -> { fieldDepth++; fieldShowing.add(false); continue } // field begin: code follows
                '\u0014' -> { if (fieldShowing.isNotEmpty()) fieldShowing[fieldShowing.size - 1] = true; continue }
                '\u0015' -> { if (fieldDepth > 0) { fieldDepth--; fieldShowing.removeAt(fieldShowing.size - 1) }; continue }
            }
            if (!showing) continue
            when (ch) {
                '\r', '\u000C' -> {
                    if (rows.isNotEmpty() && cells.isEmpty() && !prevWasCellEnd) flushTable()
                    val s = para.toString()
                    if (s.isBlank()) out.append("<div class=\"sp\"></div>") else out.append("<p>").append(s).append("</p>")
                    para.setLength(0)
                    prevWasCellEnd = false
                }
                '\u0007' -> {
                    if (prevWasCellEnd) {
                        // Row-end mark: a cell mark immediately after another.
                        if (cells.isNotEmpty()) rows.add(ArrayList(cells))
                        cells.clear()
                        prevWasCellEnd = false
                    } else {
                        cells.add(para.toString())
                        para.setLength(0)
                        prevWasCellEnd = true
                    }
                }
                '\u000B' -> { para.append("<br>"); prevWasCellEnd = false }
                '\t' -> { para.append("<span class=\"tab\"></span>"); prevWasCellEnd = false }
                '\u001E' -> para.append('\u2011')
                '\u001F', '\u0001', '\u0008', '\u0002', '\u0005', '\u0003', '\u0004' -> {}
                else -> {
                    if (ch.code < 0x20) continue
                    Html.escTo(para, ch.toString())
                    prevWasCellEnd = false
                }
            }
        }
        if (cells.isNotEmpty()) rows.add(ArrayList(cells))
        flushTable()
        if (para.isNotBlank()) out.append("<p>").append(para).append("</p>")
        out.append("</article>")
        return out.toString()
    }
}

/** Excel 97–2003 (.xls, BIFF8 and BIFF5) reader. */
object XlsFormat {

    private class Sheet(val name: String, val offset: Int)

    /** Reads a sequence of records, merging CONTINUE records into segment lists when asked. */
    private class Rec(val type: Int, val data: ByteArray, val pos: Int)

    private fun records(wb: ByteArray, start: Int): Sequence<Rec> = sequence {
        var p = start
        while (p + 4 <= wb.size) {
            val type = le16(wb, p)
            val len = le16(wb, p + 2)
            if (p + 4 + len > wb.size) break
            yield(Rec(type, wb.copyOfRange(p + 4, p + 4 + len), p))
            p += 4 + len
        }
    }

    /** Byte reader over a record plus its CONTINUE records, aware of string flag bytes at boundaries. */
    private class Seg(val segs: List<ByteArray>) {
        var si = 0
        var pos = 0
        private fun ensure(): Boolean {
            while (si < segs.size && pos >= segs[si].size) { si++; pos = 0 }
            return si < segs.size
        }
        fun u8(): Int = if (ensure()) segs[si][pos++].toInt() and 0xFF else 0
        fun u16(): Int = u8() or (u8() shl 8)
        fun i32(): Int = u16() or (u16() shl 16)
        fun skip(n: Int) { repeat(n) { u8() } }
        fun eof(): Boolean = !ensure()
        fun chars(cch: Int, highInit: Boolean): String {
            val sb = StringBuilder(cch)
            var high = highInit
            var left = cch
            while (left > 0) {
                if (si >= segs.size) break
                if (pos >= segs[si].size) {
                    si++; pos = 0
                    if (si >= segs.size) break
                    high = (segs[si][pos++].toInt() and 1) != 0
                    continue
                }
                if (high) {
                    val lo = u8(); val hi = u8()
                    sb.append(((hi shl 8) or lo).toChar())
                } else {
                    sb.append((segs[si][pos++].toInt() and 0xFF).toChar())
                }
                left--
            }
            return sb.toString()
        }
    }

    private fun xlString(b: ByteArray, off: Int, biff8: Boolean, cch8: Boolean = false): String {
        if (!biff8) {
            val cch = if (cch8) b.getOrElse(off) { 0 }.toInt() and 0xFF else le16(b, off)
            val start = off + if (cch8) 1 else 2
            return String(b, start, minOf(cch, b.size - start).coerceAtLeast(0), TextDecode.CP1252)
        }
        val cch = if (cch8) b.getOrElse(off) { 0 }.toInt() and 0xFF else le16(b, off)
        var p = off + if (cch8) 1 else 2
        val flags = b.getOrElse(p) { 0 }.toInt(); p++
        val rich = flags and 0x08 != 0
        val ext = flags and 0x04 != 0
        if (rich) p += 2
        if (ext) p += 4
        return if (flags and 1 != 0) String(b, p, minOf(cch * 2, b.size - p).coerceAtLeast(0), Charsets.UTF_16LE)
        else String(b, p, minOf(cch, b.size - p).coerceAtLeast(0), Charsets.ISO_8859_1)
    }

    private fun rk(v: Int): Double {
        val d = if (v and 0x02 != 0) (v shr 2).toDouble()
        else java.lang.Double.longBitsToDouble((v.toLong() and 0xFFFFFFFCL) shl 32)
        return if (v and 0x01 != 0) d / 100 else d
    }

    private fun double(b: ByteArray, off: Int): Double {
        var bits = 0L
        for (k in 7 downTo 0) bits = (bits shl 8) or (b[off + k].toLong() and 0xFF)
        return java.lang.Double.longBitsToDouble(bits)
    }

    fun render(cfb: Cfb): String {
        val wb = cfb.stream("Workbook") ?: cfb.stream("Book") ?: throw IllegalArgumentException("No Workbook stream")
        val sheets = ArrayList<Sheet>()
        val sst = ArrayList<String>()
        val xfFormats = ArrayList<Int>()
        val formats = HashMap<Int, String>()
        var biff8 = true
        var date1904 = false

        // Workbook globals.
        val it = records(wb, 0).iterator()
        var first = true
        while (it.hasNext()) {
            val r = it.next()
            if (first) {
                first = false
                if (r.type != 0x0809) throw IllegalArgumentException("Unsupported Excel version (pre-97)")
                biff8 = le16(r.data, 0) == 0x0600
                continue
            }
            when (r.type) {
                0x002F -> throw ProtectedDocumentException()
                0x0022 -> date1904 = le16(r.data, 0) == 1
                0x0085 -> {
                    val off = le32(r.data, 0)
                    val sheetType = r.data.getOrElse(5) { 0 }.toInt()
                    if (sheetType == 0) sheets.add(Sheet(xlString(r.data, 6, biff8, cch8 = true), off))
                }
                0x041E -> {
                    val id = le16(r.data, 0)
                    formats[id] = xlString(r.data, 2, biff8, cch8 = !biff8)
                }
                0x00E0 -> xfFormats.add(le16(r.data, 2))
                0x00FC -> {
                    val segs = arrayListOf(r.data)
                    // gather CONTINUE records
                    var p = r.pos + 4 + r.data.size
                    while (p + 4 <= wb.size && le16(wb, p) == 0x003C) {
                        val len = le16(wb, p + 2)
                        segs.add(wb.copyOfRange(p + 4, minOf(wb.size, p + 4 + len)))
                        p += 4 + len
                    }
                    val s = Seg(segs)
                    s.skip(4)
                    val unique = s.i32()
                    for (k in 0 until unique) {
                        if (s.eof()) break
                        val cch = s.u16()
                        val flags = s.u8()
                        val runs = if (flags and 0x08 != 0) s.u16() else 0
                        val extLen = if (flags and 0x04 != 0) s.i32() else 0
                        sst.add(s.chars(cch, flags and 1 != 0))
                        s.skip(runs * 4)
                        if (extLen > 0) s.skip(extLen)
                    }
                }
                0x000A -> break
            }
        }

        val sb = StringBuilder()
        Grid.tabs(sheets.map { it.name }, sb)
        sheets.forEachIndexed { idx, sheet ->
            sb.append("<h2 id=\"sheet").append(idx + 1).append("\">").append(esc(sheet.name)).append("</h2>")
            try {
                renderSheet(wb, sheet.offset, biff8, sst, xfFormats, formats, date1904, sb)
            } catch (e: Exception) {
                sb.append(Html.note("Couldn't read this sheet: ${e.message}"))
            }
        }
        if (sheets.isEmpty()) sb.append(Html.note("No worksheets found."))
        return sb.toString()
    }

    private fun renderSheet(
        wb: ByteArray, offset: Int, biff8: Boolean, sst: List<String>, xf: List<Int>,
        formats: Map<Int, String>, date1904: Boolean, sb: StringBuilder,
    ) {
        val cells = HashMap<Int, HashMap<Int, Cell>>()
        val merges = ArrayList<IntArray>()
        var maxRow = -1
        var maxCol = -1
        var truncated = false
        var pendingFormula: Pair<Int, Int>? = null

        fun put(r: Int, c: Int, cell: Cell) {
            if (r >= XlsxFormat.MAX_ROWS || c >= XlsxFormat.MAX_COLS) { truncated = true; return }
            cells.getOrPut(r) { HashMap() }[c] = cell
            if (r > maxRow) maxRow = r
            if (c > maxCol) maxCol = c
        }

        fun num(r: Int, c: Int, ixfe: Int, v: Double) {
            val fmtId = xf.getOrElse(ixfe) { 0 }
            val code = formats[fmtId]
            put(r, c, Cell(NumFmt.format(v, fmtId, code, date1904), numeric = !NumFmt.isDate(fmtId, code ?: NumFmt.builtin(fmtId))))
        }

        var first = true
        for (rec in records(wb, offset)) {
            val d = rec.data
            if (first) { first = false; if (rec.type != 0x0809) break; continue }
            when (rec.type) {
                0x00FD -> { // LABELSST
                    put(le16(d, 0), le16(d, 2), Cell(sst.getOrElse(le32(d, 6)) { "" }))
                }
                0x0204, 0x00D6 -> put(le16(d, 0), le16(d, 2), Cell(xlString(d, 6, biff8))) // LABEL, RSTRING
                0x0203 -> num(le16(d, 0), le16(d, 2), le16(d, 4), double(d, 6)) // NUMBER
                0x027E -> num(le16(d, 0), le16(d, 2), le16(d, 4), rk(le32(d, 6))) // RK
                0x00BD -> { // MULRK
                    val r = le16(d, 0)
                    var c = le16(d, 2)
                    var p = 4
                    while (p + 6 <= d.size - 2) {
                        num(r, c, le16(d, p), rk(le32(d, p + 2)))
                        p += 6; c++
                    }
                }
                0x0205 -> { // BOOLERR
                    val v = d.getOrElse(6) { 0 }.toInt() and 0xFF
                    val isErr = d.getOrElse(7) { 0 }.toInt() != 0
                    put(le16(d, 0), le16(d, 2), Cell(if (isErr) errorText(v) else if (v != 0) "TRUE" else "FALSE"))
                }
                0x0006 -> { // FORMULA: cached result
                    val r = le16(d, 0); val c = le16(d, 2)
                    if (le16(d, 12) == 0xFFFF) {
                        when (d[6].toInt()) {
                            0 -> pendingFormula = r to c
                            1 -> put(r, c, Cell(if (d[8].toInt() != 0) "TRUE" else "FALSE"))
                            2 -> put(r, c, Cell(errorText(d[8].toInt() and 0xFF)))
                        }
                    } else num(r, c, le16(d, 4), double(d, 6))
                }
                0x0207 -> { // STRING (formula result)
                    pendingFormula?.let { (r, c) -> put(r, c, Cell(xlString(d, 0, biff8))) }
                    pendingFormula = null
                }
                0x00E5 -> { // MERGEDCELLS
                    val count = le16(d, 0)
                    for (k in 0 until count) {
                        val p = 2 + k * 8
                        if (p + 8 > d.size) break
                        merges.add(intArrayOf(le16(d, p), le16(d, p + 4), le16(d, p + 2), le16(d, p + 6)))
                    }
                }
                0x000A -> break
            }
        }
        if (maxRow < 0) { sb.append(Html.note("This sheet is empty.")); return }
        if (truncated) sb.append(Html.note("Large sheet: showing the first ${XlsxFormat.MAX_ROWS} rows and ${XlsxFormat.MAX_COLS} columns."))
        val rows = ArrayList<MutableList<Cell?>>()
        for (r in 0..maxRow) {
            val src = cells[r]
            rows.add(MutableList(maxCol + 1) { c -> src?.get(c) })
        }
        Grid.applyMerges(rows, merges.filter { it[0] <= maxRow && it[1] <= maxCol }.map {
            intArrayOf(it[0], it[1], minOf(it[2], maxRow), minOf(it[3], maxCol))
        })
        Grid.html(rows, header = null, colLetters = true, sb = sb)
    }

    private fun errorText(v: Int) = when (v) {
        0x00 -> "#NULL!"; 0x07 -> "#DIV/0!"; 0x0F -> "#VALUE!"; 0x17 -> "#REF!"
        0x1D -> "#NAME?"; 0x24 -> "#NUM!"; 0x2A -> "#N/A"; else -> "#ERR"
    }
}

/** PowerPoint 97–2003 (.ppt): pulls slide text from the outline and each slide's text boxes. */
object PptFormat {
    private const val DOCUMENT = 0x03E8
    private const val SLIDE_LIST = 0x0FF0
    private const val SLIDE_PERSIST = 0x03F3
    private const val TEXT_HEADER = 0x0F9F
    private const val TEXT_CHARS = 0x0FA0
    private const val TEXT_BYTES = 0x0FA8
    private const val SLIDE = 0x03EE
    private const val MAIN_MASTER = 0x03F8
    private const val NOTES = 0x03F0
    private const val USER_EDIT = 0x0FF5
    private const val PERSIST_DIR = 0x1772

    private class Text(val type: Int, val text: String)
    private class SlideData(val persistRef: Int) { val texts = ArrayList<Text>() }

    private fun recType(b: ByteArray, p: Int) = le16(b, p + 2)
    private fun recLen(b: ByteArray, p: Int) = le32(b, p + 4)
    private fun recVer(b: ByteArray, p: Int) = le16(b, p) and 0x0F
    private fun recInst(b: ByteArray, p: Int) = le16(b, p) ushr 4

    private fun atomText(b: ByteArray, p: Int): String? {
        val len = recLen(b, p)
        if (len < 0 || p + 8 + len > b.size) return null
        return when (recType(b, p)) {
            TEXT_CHARS -> String(b, p + 8, len, Charsets.UTF_16LE)
            TEXT_BYTES -> String(b, p + 8, len, TextDecode.CP1252)
            else -> null
        }
    }

    /** Collects text atoms under the container at [p], recursively. */
    private fun collect(b: ByteArray, p: Int, out: MutableList<Text>, depth: Int = 0) {
        if (depth > 32) return
        val end = p + 8 + recLen(b, p)
        var q = p + 8
        var type = 4
        while (q + 8 <= end && q + 8 <= b.size) {
            val t = recType(b, q)
            val len = recLen(b, q)
            if (len < 0 || q + 8 + len > b.size) break
            when {
                t == TEXT_HEADER -> type = le32(b, q + 8)
                t == TEXT_CHARS || t == TEXT_BYTES -> atomText(b, q)?.let { out.add(Text(type, it)) }
                recVer(b, q) == 0x0F -> collect(b, q, out, depth + 1)
            }
            q += 8 + len
        }
    }

    fun render(cfb: Cfb): String {
        val doc = cfb.stream("PowerPoint Document") ?: throw IllegalArgumentException("No PowerPoint Document stream")
        if (cfb.has("EncryptedSummary")) throw ProtectedDocumentException()
        val slides = try { slidesViaPersist(cfb, doc) } catch (e: Exception) { null }
        val sb = StringBuilder()
        if (slides.isNullOrEmpty()) {
            // Fallback: every text atom in stream order, skipping masters.
            val texts = ArrayList<Text>()
            var p = 0
            while (p + 8 <= doc.size) {
                val t = recType(doc, p); val len = recLen(doc, p)
                if (len < 0 || p + 8 + len > doc.size) break
                if (t != MAIN_MASTER) {
                    if (recVer(doc, p) == 0x0F) collect(doc, p, texts) else atomText(doc, p)?.let { texts.add(Text(4, it)) }
                }
                p += 8 + len
            }
            sb.append(Html.note("Showing all text found in this presentation."))
            sb.append("<section class=\"slide\">")
            texts.forEach { paragraphs(it.text, sb, false) }
            sb.append("</section>")
            return sb.toString()
        }
        slides.forEachIndexed { i, s ->
            sb.append("<section class=\"slide\"><div class=\"slide-no\">Slide ").append(i + 1).append("</div>")
            val seen = HashSet<String>()
            val titles = s.texts.filter { it.type == 0 || it.type == 6 }
            titles.forEach { if (seen.add(it.text.trim())) sb.append("<h2>").append(esc(it.text.trim()).replace("\r", "<br>").replace("\u000B", "<br>")).append("</h2>") }
            s.texts.filter { it.type != 0 && it.type != 6 }.forEach {
                if (!seen.add(it.text.trim())) return@forEach
                if (it.type == 5) { // centred body = subtitle
                    sb.append("<div class=\"subtitle\">"); paragraphs(it.text, sb, false); sb.append("</div>")
                } else paragraphs(it.text, sb, it.type == 1 || it.type == 7 || it.type == 8)
            }
            if (s.texts.isEmpty()) sb.append("<p class=\"subtitle\">(No text on this slide)</p>")
            sb.append("</section>")
        }
        return sb.toString()
    }

    private fun paragraphs(text: String, sb: StringBuilder, bullets: Boolean) {
        val parts = text.split('\r').map { it.trim() }.filter { it.isNotEmpty() }
        if (parts.isEmpty()) return
        if (bullets && parts.size > 0) {
            sb.append("<ul>")
            parts.forEach { sb.append("<li>").append(esc(it).replace("\u000B", "<br>")).append("</li>") }
            sb.append("</ul>")
        } else {
            parts.forEach { sb.append("<p>").append(esc(it).replace("\u000B", "<br>")).append("</p>") }
        }
    }

    private fun slidesViaPersist(cfb: Cfb, doc: ByteArray): List<SlideData> {
        val cu = cfb.stream("Current User") ?: throw IllegalArgumentException("no current user")
        var editOff = le32(cu, 16)
        val persist = HashMap<Int, Int>()
        var docRef = -1
        val visited = HashSet<Int>()
        while (editOff > 0 && editOff + 32 <= doc.size && visited.add(editOff)) {
            if (recType(doc, editOff) != USER_EDIT) break
            if (docRef < 0) docRef = le32(doc, editOff + 8 + 16)
            val dirOff = le32(doc, editOff + 8 + 12)
            if (dirOff > 0 && dirOff + 8 <= doc.size && recType(doc, dirOff) == PERSIST_DIR) {
                val end = dirOff + 8 + recLen(doc, dirOff)
                var p = dirOff + 8
                while (p + 4 <= end) {
                    val v = le32(doc, p)
                    val id = v and 0xFFFFF
                    val count = v ushr 20
                    p += 4
                    for (k in 0 until count) {
                        if (p + 4 > end) break
                        persist.putIfAbsent(id + k, le32(doc, p))
                        p += 4
                    }
                }
            }
            editOff = le32(doc, editOff + 8 + 8)
        }
        val docOff = persist[docRef] ?: throw IllegalArgumentException("no document")
        if (recType(doc, docOff) != DOCUMENT) throw IllegalArgumentException("bad document offset")
        val slides = ArrayList<SlideData>()
        val end = docOff + 8 + recLen(doc, docOff)
        var p = docOff + 8
        while (p + 8 <= end && p + 8 <= doc.size) {
            val t = recType(doc, p)
            val len = recLen(doc, p)
            if (t == SLIDE_LIST && recInst(doc, p) == 0) {
                var q = p + 8
                var cur: SlideData? = null
                var type = 4
                while (q + 8 <= p + 8 + len) {
                    val tt = recType(doc, q)
                    when (tt) {
                        SLIDE_PERSIST -> { cur = SlideData(le32(doc, q + 8)); slides.add(cur) }
                        TEXT_HEADER -> type = le32(doc, q + 8)
                        TEXT_CHARS, TEXT_BYTES -> atomText(doc, q)?.let { cur?.texts?.add(Text(type, it)) }
                    }
                    q += 8 + recLen(doc, q)
                }
            }
            p += 8 + len
        }
        // Add text boxes from each slide's own drawing.
        for (s in slides) {
            val off = persist[s.persistRef] ?: continue
            if (off + 8 > doc.size || recType(doc, off) != SLIDE) continue
            val found = ArrayList<Text>()
            collect(doc, off, found)
            val existing = s.texts.map { it.text.trim() }.toHashSet()
            found.filter { it.text.isNotBlank() && it.text.trim() !in existing }.forEach { s.texts.add(it) }
        }
        return slides
    }
}
