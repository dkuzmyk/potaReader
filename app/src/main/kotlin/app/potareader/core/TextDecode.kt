package app.potareader.core

import java.io.File
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction

/** Turns bytes into text: honours BOMs, prefers UTF-8, falls back to Windows-1252. */
object TextDecode {

    val CP1252: Charset = try {
        Charset.forName("windows-1252")
    } catch (e: Exception) {
        Charsets.ISO_8859_1
    }

    class Loaded(val text: String, val truncated: Boolean, val totalBytes: Long)

    /** Reads at most [limit] bytes of [file] as text. */
    fun load(file: File, limit: Int): Loaded {
        val total = file.length()
        val toRead = minOf(total, limit.toLong()).toInt()
        val bytes = ByteArray(toRead)
        file.inputStream().use { input ->
            var off = 0
            while (off < toRead) {
                val r = input.read(bytes, off, toRead - off)
                if (r < 0) break
                off += r
            }
        }
        val truncated = total > toRead
        var len = bytes.size
        if (truncated) len = utf8Boundary(bytes, len)
        return Loaded(decode(bytes, len), truncated, total)
    }

    /** Moves [len] back so it doesn't split a UTF-8 multi-byte sequence. */
    private fun utf8Boundary(b: ByteArray, len: Int): Int {
        var i = len - 1
        var cont = 0
        while (i >= 0 && cont < 3 && (b[i].toInt() and 0xC0) == 0x80) { i--; cont++ }
        if (i < 0) return len
        val lead = b[i].toInt() and 0xFF
        val need = when {
            lead >= 0xF0 -> 3
            lead >= 0xE0 -> 2
            lead >= 0xC0 -> 1
            else -> return len
        }
        return if (cont >= need) len else i
    }

    fun decode(b: ByteArray, len: Int = b.size): String {
        if (len >= 3 && b[0] == 0xEF.toByte() && b[1] == 0xBB.toByte() && b[2] == 0xBF.toByte()) {
            return String(b, 3, len - 3, Charsets.UTF_8)
        }
        if (len >= 2 && b[0] == 0xFF.toByte() && b[1] == 0xFE.toByte()) {
            return String(b, 2, len - 2, Charsets.UTF_16LE)
        }
        if (len >= 2 && b[0] == 0xFE.toByte() && b[1] == 0xFF.toByte()) {
            return String(b, 2, len - 2, Charsets.UTF_16BE)
        }
        utf16WithoutBom(b, len)?.let { return String(b, 0, len, it) }
        return try {
            Charsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(b, 0, len))
                .toString()
        } catch (e: CharacterCodingException) {
            String(b, 0, len, CP1252)
        }
    }

    /** Spots UTF-16 text without a BOM: lots of zero bytes all on the same (odd or even) side. */
    private fun utf16WithoutBom(b: ByteArray, len: Int): Charset? {
        val n = minOf(len, 2048) and 1.inv()
        if (n < 8) return null
        var evenZeros = 0
        var oddZeros = 0
        for (i in 0 until n) if (b[i].toInt() == 0) { if (i % 2 == 0) evenZeros++ else oddZeros++ }
        val pairs = n / 2
        return when {
            oddZeros > pairs * 0.4 && evenZeros < pairs * 0.05 -> Charsets.UTF_16LE
            evenZeros > pairs * 0.4 && oddZeros < pairs * 0.05 -> Charsets.UTF_16BE
            else -> null
        }
    }

    /** Heuristic: few control characters and no NUL bytes (unless it's UTF-16). */
    fun looksLikeText(b: ByteArray, len: Int): Boolean {
        if (len == 0) return true
        if (len >= 2 && (b[0] == 0xFF.toByte() && b[1] == 0xFE.toByte() || b[0] == 0xFE.toByte() && b[1] == 0xFF.toByte())) return true
        if (utf16WithoutBom(b, len) != null) return true
        var control = 0
        for (i in 0 until len) {
            val c = b[i].toInt() and 0xFF
            if (c == 0) return false
            if (c < 0x20 && c != 9 && c != 10 && c != 13 && c != 12 && c != 27) control++
        }
        return control <= len / 50
    }
}
