package app.potareader.formats

import java.util.Base64
import java.util.Locale
import java.util.zip.ZipFile

/** Shared helpers for zip-based formats (OOXML, ODF, EPUB). */
class ZipDoc(val zip: ZipFile) {

    /** Total bytes of images inlined so far; inlining stops past [IMAGE_BUDGET]. */
    private var imageBytes = 0L

    fun has(path: String) = zip.getEntry(path) != null

    fun bytes(path: String, limit: Long = 64L shl 20): ByteArray? {
        val e = zip.getEntry(path) ?: return null
        if (e.size > limit) return null
        return zip.getInputStream(e).use { it.readBytes() }
    }

    fun text(path: String): String? = bytes(path)?.let { String(it, Charsets.UTF_8) }

    fun xml(path: String): XNode? {
        val e = zip.getEntry(path) ?: return null
        return zip.getInputStream(e).use { XNode.parse(it) }
    }

    class Rel(val id: String, val type: String, val target: String, val external: Boolean)

    /** Reads the relationships of an OOXML part, resolving internal targets to zip paths. */
    fun rels(partPath: String): Map<String, Rel> {
        val dir = partPath.substringBeforeLast('/', "")
        val file = partPath.substringAfterLast('/')
        val relPath = (if (dir.isEmpty()) "" else "$dir/") + "_rels/$file.rels"
        val root = try { xml(relPath) } catch (e: Exception) { null } ?: return emptyMap()
        val out = HashMap<String, Rel>()
        for (r in root.elements("Relationship")) {
            val id = r.attr("Id") ?: continue
            val target = r.attr("Target") ?: continue
            val external = r.attr("TargetMode") == "External"
            out[id] = Rel(id, r.attr("Type").orEmpty(), if (external) target else resolve(dir, target), external)
        }
        return out
    }

    /** Inlines an image as a data URI, or returns null for formats a browser can't show. */
    fun imageDataUri(path: String): String? {
        val mime = imageMime(path) ?: return null
        val e = zip.getEntry(path) ?: return null
        if (imageBytes + e.size > IMAGE_BUDGET) return null
        val data = bytes(path, 16L shl 20) ?: return null
        imageBytes += data.size
        return "data:$mime;base64," + Base64.getEncoder().encodeToString(data)
    }

    companion object {
        const val IMAGE_BUDGET = 40L shl 20

        fun resolve(baseDir: String, target: String): String {
            if (target.startsWith("/")) return target.trimStart('/')
            val parts = ArrayList<String>()
            if (baseDir.isNotEmpty()) parts.addAll(baseDir.split('/'))
            for (p in target.split('/')) {
                when (p) {
                    "", "." -> {}
                    ".." -> if (parts.isNotEmpty()) parts.removeAt(parts.size - 1)
                    else -> parts.add(p)
                }
            }
            return parts.joinToString("/")
        }

        fun imageMime(path: String): String? = when (path.substringAfterLast('.').lowercase(Locale.ROOT)) {
            "png" -> "image/png"
            "jpg", "jpeg", "jpe", "jfif" -> "image/jpeg"
            "gif" -> "image/gif"
            "bmp" -> "image/bmp"
            "webp" -> "image/webp"
            "svg" -> "image/svg+xml"
            "ico" -> "image/x-icon"
            "avif" -> "image/avif"
            else -> null // emf, wmf, tiff… can't be shown in a WebView
        }
    }
}

/** Number formatting shared by the XLSX, XLS and ODS readers. */
object NumFmt {
    private val BUILTIN_DATE = setOf(14, 15, 16, 17, 18, 19, 20, 21, 22, 27, 30, 36, 45, 46, 47, 50, 57)
    private val BUILTIN = mapOf(
        1 to "0", 2 to "0.00", 3 to "#,##0", 4 to "#,##0.00", 9 to "0%", 10 to "0.00%", 11 to "0.00E+00",
        14 to "yyyy-mm-dd", 15 to "d-mmm-yy", 16 to "d-mmm", 17 to "mmm-yy", 18 to "h:mm AM/PM",
        19 to "h:mm:ss AM/PM", 20 to "h:mm", 21 to "h:mm:ss", 22 to "yyyy-mm-dd h:mm", 37 to "#,##0 ;(#,##0)",
        38 to "#,##0 ;[Red](#,##0)", 39 to "#,##0.00;(#,##0.00)", 40 to "#,##0.00;[Red](#,##0.00)",
        45 to "mm:ss", 46 to "[h]:mm:ss", 47 to "mmss.0", 48 to "##0.0E+0", 49 to "@",
    )

    fun builtin(id: Int): String? = BUILTIN[id]

    fun isDate(id: Int, code: String?): Boolean {
        if (id in BUILTIN_DATE) return true
        if (code == null) return false
        // Strip quoted literals, escapes and [colour]/[$-locale] blocks, then look for date tokens.
        val s = code.replace(Regex("\"[^\"]*\""), "").replace(Regex("\\\\."), "").replace(Regex("\\[[^\\]]*]"), "")
            .substringBefore(';').lowercase(Locale.ROOT)
        return s.any { it == 'y' || it == 'd' || it == 'h' || it == 's' } ||
            (s.contains('m') && !s.contains('0') && !s.contains('#'))
    }

    fun format(value: Double, id: Int, code: String?, date1904: Boolean): String {
        if (value.isNaN() || value.isInfinite()) return value.toString()
        val fmt = code ?: BUILTIN[id]
        if (isDate(id, fmt)) return formatDate(value, fmt.orEmpty(), date1904)
        if (fmt == null || fmt.equals("General", ignoreCase = true) || fmt == "@") return general(value)
        val sections = fmt.split(';')
        val negSection = value < 0 && sections.size > 1
        val section = if (negSection) sections[1] else sections[0]
        // Keep the currency symbol from [$€-407]-style blocks, drop [Red] and friends.
        val unbracketed = section.replace(Regex("\\[\\$([^-\\]]*)[^\\]]*]"), "$1").replace(Regex("\\[[^\\]]*]"), "")
        val digits = unbracketed.replace(Regex("\"[^\"]*\""), "")
        if (!digits.any { it == '0' || it == '#' || it == '?' }) return general(value)
        val percent = digits.contains('%')
        var v = if (percent) value * 100 else value
        if (negSection) v = Math.abs(v)
        if (digits.contains("E+", ignoreCase = true) || digits.contains("E-", ignoreCase = true)) {
            return String.format(Locale.US, "%.2E", v)
        }
        val dot = digits.indexOf('.')
        val decimals = if (dot < 0) 0 else digits.substring(dot + 1).takeWhile { it == '0' || it == '#' || it == '?' }.length
        val grouping = digits.substringBefore('.').contains(',')
        var s = String.format(Locale.US, if (grouping) "%,.${decimals}f" else "%.${decimals}f", v)
        if (percent) s += "%"
        val currency = Regex("[\$€£¥₹₽₩]").find(unbracketed)?.value
        if (currency != null) {
            val before = unbracketed.indexOf(currency) < unbracketed.indexOfFirst { it == '0' || it == '#' || it == '?' }
            s = if (before) currency + s else "$s $currency"
        }
        if (negSection) s = if (section.contains('(')) "($s)" else "-$s"
        return s
    }

    fun general(v: Double): String {
        if (v == Math.rint(v) && Math.abs(v) < 1e15) return v.toLong().toString()
        val bd = java.math.BigDecimal(v).round(java.math.MathContext(12)).stripTrailingZeros()
        val abs = Math.abs(v)
        return if (abs != 0.0 && (abs < 1e-9 || abs >= 1e15)) String.format(Locale.US, "%.6E", v) else bd.toPlainString()
    }

    fun formatDate(serial: Double, fmt: String, date1904: Boolean): String {
        val lower = fmt.lowercase(Locale.ROOT).replace(Regex("\\[[^\\]]*]"), "")
        val hasDate = lower.contains('y') || lower.contains('d') || (lower.contains('m') && !lower.contains('h') && !lower.contains('s'))
        val hasTime = lower.contains('h') || lower.contains('s')
        var days = Math.floor(serial).toLong()
        var secs = Math.round((serial - days) * 86400)
        if (secs >= 86400) { days += 1; secs -= 86400 }
        val base = if (date1904) java.time.LocalDate.of(1904, 1, 1) else java.time.LocalDate.of(1899, 12, 30)
        // Excel treats 1900 as a leap year; serials before 61 are one day off.
        val date = if (!date1904 && days < 61) base.plusDays(days + 1) else base.plusDays(days)
        val time = String.format(Locale.US, "%02d:%02d", secs / 3600, (secs % 3600) / 60) +
            if (lower.contains('s')) String.format(Locale.US, ":%02d", secs % 60) else ""
        return when {
            hasDate && hasTime -> "$date $time"
            hasTime && !hasDate -> time
            else -> date.toString()
        }
    }

    /** Column letters for a 0-based index: 0 -> A, 26 -> AA. */
    fun colName(index: Int): String {
        var i = index + 1
        val sb = StringBuilder()
        while (i > 0) {
            val r = (i - 1) % 26
            sb.append('A' + r)
            i = (i - 1) / 26
        }
        return sb.reverse().toString()
    }

    /** Parses a cell reference like "BC12" into 0-based (row, col), or null. */
    fun parseRef(ref: String): Pair<Int, Int>? {
        var i = 0
        var col = 0
        while (i < ref.length && ref[i].isLetter()) {
            col = col * 26 + (ref[i].uppercaseChar() - 'A' + 1)
            i++
        }
        if (i == 0 || i == ref.length) return null
        val row = ref.substring(i).toIntOrNull() ?: return null
        return (row - 1) to (col - 1)
    }
}
