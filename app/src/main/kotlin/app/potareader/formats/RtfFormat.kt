package app.potareader.formats

import app.potareader.core.Html
import app.potareader.core.TextDecode
import java.nio.charset.Charset
import java.util.Base64

/** Converts RTF to HTML: paragraphs, basic character formatting, tables and PNG/JPEG pictures. */
class RtfFormat(private val src: String) {

    private class State(
        var bold: Boolean = false,
        var italic: Boolean = false,
        var underline: Boolean = false,
        var strike: Boolean = false,
        var sup: Int = 0,
        var skip: Boolean = false,
        var uc: Int = 1,
        var dest: String? = null,
    ) {
        fun copy() = State(bold, italic, underline, strike, sup, skip, uc, dest)
    }

    private var charset: Charset = TextDecode.CP1252
    private val out = StringBuilder()
    private val para = StringBuilder()
    private var inTable = false
    private var row = ArrayList<String>()
    private var cell = StringBuilder()
    private var tableRows = ArrayList<List<String>>()
    private var intbl = false
    private val pict = StringBuilder()
    private var pictType: String? = null
    private var align: String? = null

    private var openFmt: String = ""

    fun render(): String {
        var st = State()
        val stack = ArrayList<State>()
        var i = 0
        val n = src.length
        var ucSkip = 0
        val bytes = java.io.ByteArrayOutputStream()

        fun flushBytes() {
            if (bytes.size() > 0) {
                text(String(bytes.toByteArray(), charset), st)
                bytes.reset()
            }
        }

        while (i < n) {
            val c = src[i]
            when (c) {
                '{' -> {
                    flushBytes()
                    stack.add(st)
                    st = st.copy()
                    i++
                }
                '}' -> {
                    flushBytes()
                    if (st.dest == "pict" && !st.skip) endPict()
                    st = if (stack.isNotEmpty()) stack.removeAt(stack.size - 1) else State()
                    i++
                }
                '\\' -> {
                    if (i + 1 >= n) { i++; continue }
                    val next = src[i + 1]
                    when {
                        next == '\'' -> {
                            if (i + 3 < n) {
                                val v = src.substring(i + 2, i + 4).toIntOrNull(16)
                                if (ucSkip > 0) ucSkip-- else if (v != null && !st.skip) bytes.write(v)
                            }
                            i += 4
                        }
                        next == '\\' || next == '{' || next == '}' -> {
                            flushBytes(); if (ucSkip > 0) ucSkip-- else text(next.toString(), st); i += 2
                        }
                        next == '~' -> { flushBytes(); text("\u00A0", st); i += 2 }
                        next == '-' -> { i += 2 }
                        next == '_' -> { flushBytes(); text("\u2011", st); i += 2 }
                        next == '*' -> { st.skip = true; i += 2 }
                        next == '\n' || next == '\r' -> { flushBytes(); endParagraph(); i += 2 }
                        next.isLetter() -> {
                            var j = i + 1
                            while (j < n && src[j].isLetter() && src[j].code < 128) j++
                            val word = src.substring(i + 1, j)
                            var k = j
                            if (k < n && (src[k] == '-' || src[k].isDigit())) {
                                k++
                                while (k < n && src[k].isDigit()) k++
                            }
                            val param = if (k > j) src.substring(j, k).toIntOrNull() else null
                            if (k < n && src[k] == ' ') k++
                            i = k
                            flushBytes()
                            if (word == "bin" && param != null) { i += param; continue }
                            if (word == "u" && param != null) {
                                if (!st.skip) {
                                    val cp = if (param < 0) param + 65536 else param
                                    text(String(Character.toChars(cp)), st)
                                }
                                ucSkip = st.uc
                                continue
                            }
                            ucSkip = 0
                            control(word, param, st)
                        }
                        else -> i += 2
                    }
                }
                '\r', '\n' -> i++
                else -> {
                    if (ucSkip > 0) { ucSkip--; i++; continue }
                    if (st.dest == "pict" && !st.skip) {
                        if (c.isLetterOrDigit()) pict.append(c)
                        i++
                        continue
                    }
                    if (!st.skip) {
                        if (c.code < 128) { flushBytes(); text(c.toString(), st) } else { flushBytes(); text(c.toString(), st) }
                    }
                    i++
                }
            }
        }
        flushBytes()
        endParagraph()
        closeTable()
        return "<article class=\"prose\">$out</article>"
    }

    private val skipDest = setOf(
        "fonttbl", "colortbl", "stylesheet", "info", "header", "footer", "headerl", "headerr", "headerf",
        "footerl", "footerr", "footerf", "fldinst", "listtable", "listoverridetable", "revtbl", "rsidtbl",
        "generator", "xmlnstbl", "mmathPr", "themedata", "colorschememapping", "latentstyles",
        "datastore", "pgdsctbl", "filetbl", "object", "objdata", "nonshppict", "bkmkstart", "bkmkend",
        "pntext", "pntxta", "pntxtb", "listtext", "author", "operator", "title", "subject", "keywords",
        "comment", "doccomm", "company", "falt", "panose", "atnid", "atnauthor", "annotation", "xe", "tc",
    )

    private fun control(word: String, param: Int?, st: State) {
        if (word in skipDest) {
            st.skip = true
            st.dest = word
            return
        }
        when (word) {
            "ansicpg" -> param?.let { cp ->
                charset = try { Charset.forName("windows-$cp") } catch (e: Exception) { try { Charset.forName("cp$cp") } catch (e2: Exception) { charset } }
            }
            "shppict" -> st.skip = false // Word's modern picture wrapper: {\*\shppict{\pict\pngblip …}}
            "upr" -> st.skip = true // ANSI half of a {\upr ansi {\*\ud unicode}} pair
            "ud" -> st.skip = false
            "pict" -> { st.dest = "pict"; pict.setLength(0); pictType = null }
            "pngblip" -> pictType = "image/png"
            "jpegblip" -> pictType = "image/jpeg"
            "emfblip", "wmetafile", "macpict", "dibitmap", "wbitmap" -> if (st.dest == "pict") pictType = null
            "par" -> { endParagraph() }
            "sect", "page" -> endParagraph()
            "line" -> para.append("<br>")
            "tab" -> textRaw("<span class=\"tab\"></span>", st)
            "emdash" -> text("—", st)
            "endash" -> text("–", st)
            "bullet" -> text("•", st)
            "lquote" -> text("‘", st)
            "rquote" -> text("’", st)
            "ldblquote" -> text("“", st)
            "rdblquote" -> text("”", st)
            "emspace", "enspace", "qmspace" -> text(" ", st)
            "b" -> st.bold = param != 0
            "i" -> st.italic = param != 0
            "ul", "uld", "uldb", "ulw", "ulwave", "uldash", "ulth" -> st.underline = param != 0
            "ulnone" -> st.underline = false
            "strike", "striked" -> st.strike = param != 0
            "super" -> st.sup = 1
            "sub" -> st.sup = -1
            "nosupersub" -> st.sup = 0
            "plain" -> { st.bold = false; st.italic = false; st.underline = false; st.strike = false; st.sup = 0 }
            "uc" -> st.uc = param ?: 1
            "pard" -> { intbl = false; align = null }
            "intbl" -> intbl = true
            "qc" -> align = "center"
            "qr" -> align = "right"
            "qj" -> align = "justify"
            "ql" -> align = null
            "cell", "nestcell" -> { endCell() }
            "row", "nestrow" -> { endRow() }
            "fldrslt" -> {}
        }
    }

    private fun fmtKey(st: State) = "${st.bold}${st.italic}${st.underline}${st.strike}${st.sup}"

    private fun openTags(st: State): String = buildString {
        if (st.bold) append("<strong>")
        if (st.italic) append("<em>")
        if (st.underline) append("<u>")
        if (st.strike) append("<s>")
        if (st.sup > 0) append("<sup>") else if (st.sup < 0) append("<sub>")
    }

    private fun closeTags(key: String): String {
        // key = bold italic underline strike sup, closed in reverse order
        val parts = Regex("(true|false)(true|false)(true|false)(true|false)(-?\\d)").find(key) ?: return ""
        val (b, it, u, s, sup) = parts.destructured
        return buildString {
            if (sup.toInt() > 0) append("</sup>") else if (sup.toInt() < 0) append("</sub>")
            if (s == "true") append("</s>")
            if (u == "true") append("</u>")
            if (it == "true") append("</em>")
            if (b == "true") append("</strong>")
        }
    }

    private fun target(): StringBuilder = if (intbl) cell else para

    private fun text(s: String, st: State) {
        if (st.skip) return
        val sb = StringBuilder()
        Html.escTo(sb, s)
        textRaw(sb.toString(), st)
    }

    private fun textRaw(html: String, st: State) {
        if (st.skip) return
        val key = fmtKey(st)
        val t = target()
        if (key != openFmt) {
            if (openFmt.isNotEmpty()) t.append(closeTags(openFmt))
            t.append(openTags(st))
            openFmt = key
        }
        t.append(html)
    }

    private fun closeFmt() {
        if (openFmt.isNotEmpty()) { target().append(closeTags(openFmt)); openFmt = "" }
    }

    private fun endParagraph() {
        if (intbl) {
            closeFmt()
            cell.append("<br>")
            return
        }
        closeFmt()
        if (inTable) closeTable()
        val s = para.toString()
        if (s.replace(Regex("<[^>]+>"), "").isBlank() && !s.contains("<img")) out.append("<div class=\"sp\"></div>")
        else out.append(if (align != null) "<p class=\"$align\">" else "<p>").append(s).append("</p>")
        para.setLength(0)
    }

    private fun endCell() {
        closeFmt()
        inTable = true
        var s = cell.toString()
        while (s.endsWith("<br>")) s = s.removeSuffix("<br>")
        row.add(s)
        cell = StringBuilder()
    }

    private fun endRow() {
        closeFmt()
        if (cell.isNotBlank()) endCell()
        inTable = true
        if (row.isNotEmpty()) tableRows.add(row)
        row = ArrayList()
        intbl = false
    }

    private fun closeTable() {
        if (tableRows.isEmpty()) { inTable = false; return }
        out.append("<table class=\"doc-table\">")
        for (r in tableRows) {
            out.append("<tr>")
            r.forEach { out.append("<td>").append(it).append("</td>") }
            out.append("</tr>")
        }
        out.append("</table>")
        tableRows = ArrayList()
        inTable = false
    }

    private fun endPict() {
        val type = pictType ?: return
        val hex = pict.toString()
        if (hex.length < 16 || hex.length > 40_000_000) return
        val data = ByteArray(hex.length / 2)
        for (k in data.indices) data[k] = ((Character.digit(hex[2 * k], 16) shl 4) or Character.digit(hex[2 * k + 1], 16)).toByte()
        target().append("<img src=\"data:").append(type).append(";base64,").append(Base64.getEncoder().encodeToString(data)).append("\" alt=\"Image\">")
        pict.setLength(0)
    }
}
