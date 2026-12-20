package app.potareader.formats

/**
 * Reader for Microsoft's Compound File Binary format (OLE2), the container used by
 * .doc, .xls and .ppt files.
 */
class Cfb(private val data: ByteArray) {

    companion object {
        val SIGNATURE = byteArrayOf(
            0xD0.toByte(), 0xCF.toByte(), 0x11, 0xE0.toByte(), 0xA1.toByte(), 0xB1.toByte(), 0x1A, 0xE1.toByte(),
        )
        private const val END = -2 // 0xFFFFFFFE
        private const val FREE = -1
    }

    class Entry(val name: String, val type: Int, val start: Int, val size: Long)

    private val sectorSize: Int
    private val miniSectorSize: Int
    private val miniCutoff: Int
    private val fat: IntArray
    private val miniFat: IntArray
    val entries: List<Entry>
    private val miniStream: ByteArray

    init {
        require(data.size >= 512 && data.copyOf(8).contentEquals(SIGNATURE)) { "Not an OLE2 compound file" }
        sectorSize = 1 shl u16(0x1E)
        miniSectorSize = 1 shl u16(0x20)
        require(sectorSize == 512 || sectorSize == 4096) { "Bad sector size" }
        val numFatSectors = i32(0x2C)
        val firstDirSector = i32(0x30)
        miniCutoff = i32(0x38)
        val firstMiniFat = i32(0x3C)
        val numMiniFat = i32(0x40)
        var difatSector = i32(0x44)
        val numDifat = i32(0x48)

        // Collect FAT sector numbers from the header DIFAT and any DIFAT sectors.
        val fatSectors = ArrayList<Int>()
        for (k in 0 until 109) {
            val s = i32(0x4C + k * 4)
            if (s >= 0) fatSectors.add(s)
        }
        var guard = 0
        while (difatSector >= 0 && guard++ < numDifat + 1 && guard < 100_000) {
            val off = sectorOffset(difatSector)
            val per = sectorSize / 4 - 1
            for (k in 0 until per) {
                val s = i32(off + k * 4)
                if (s >= 0) fatSectors.add(s)
            }
            difatSector = i32(off + per * 4)
        }
        val fatList = IntArray(minOf(fatSectors.size, maxOf(numFatSectors, fatSectors.size)) * (sectorSize / 4))
        var idx = 0
        for (s in fatSectors) {
            val off = sectorOffset(s)
            if (off + sectorSize > data.size) break
            for (k in 0 until sectorSize / 4) {
                if (idx < fatList.size) fatList[idx++] = i32(off + k * 4)
            }
        }
        fat = fatList

        val dir = readChain(firstDirSector, Long.MAX_VALUE)
        val list = ArrayList<Entry>()
        var p = 0
        while (p + 128 <= dir.size) {
            val nameLen = (dir[p + 0x40].toInt() and 0xFF) or ((dir[p + 0x41].toInt() and 0xFF) shl 8)
            val type = dir[p + 0x42].toInt() and 0xFF
            val chars = ((nameLen / 2) - 1).coerceIn(0, 31)
            val name = String(dir, p, chars * 2, Charsets.UTF_16LE)
            val start = le32(dir, p + 0x74)
            val size = le32(dir, p + 0x78).toLong() and 0xFFFFFFFFL
            list.add(Entry(name, type, start, size))
            p += 128
        }
        entries = list

        miniFat = if (numMiniFat > 0 && firstMiniFat >= 0) {
            val b = readChain(firstMiniFat, Long.MAX_VALUE)
            IntArray(b.size / 4) { le32(b, it * 4) }
        } else IntArray(0)
        val root = entries.firstOrNull { it.type == 5 }
        miniStream = if (root != null && root.start >= 0 && root.size > 0) readChain(root.start, root.size) else ByteArray(0)
    }

    fun has(name: String) = entries.any { (it.type == 2) && it.name.equals(name, ignoreCase = true) }

    fun stream(name: String): ByteArray? {
        val e = entries.firstOrNull { it.type == 2 && it.name.equals(name, ignoreCase = true) } ?: return null
        return read(e)
    }

    fun read(e: Entry): ByteArray {
        if (e.size == 0L) return ByteArray(0)
        return if (e.size < miniCutoff) readMini(e.start, e.size) else readChain(e.start, e.size)
    }

    private fun sectorOffset(s: Int) = (s + 1) * sectorSize

    private fun readChain(start: Int, size: Long): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        var s = start
        var guard = 0
        val limit = if (size == Long.MAX_VALUE) Long.MAX_VALUE else size
        while (s >= 0 && s < fat.size && guard++ < fat.size + 1 && out.size() < limit) {
            val off = sectorOffset(s)
            if (off >= data.size) break
            val len = minOf(sectorSize, data.size - off)
            out.write(data, off, len)
            s = fat[s]
            if (s == END || s == FREE) break
        }
        val b = out.toByteArray()
        return if (size != Long.MAX_VALUE && b.size > size) b.copyOf(size.toInt()) else b
    }

    private fun readMini(start: Int, size: Long): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        var s = start
        var guard = 0
        while (s >= 0 && s < miniFat.size && guard++ < miniFat.size + 1 && out.size() < size) {
            val off = s * miniSectorSize
            if (off >= miniStream.size) break
            out.write(miniStream, off, minOf(miniSectorSize, miniStream.size - off))
            s = miniFat[s]
        }
        val b = out.toByteArray()
        return if (b.size > size) b.copyOf(size.toInt()) else b
    }

    private fun u16(off: Int) = (data[off].toInt() and 0xFF) or ((data[off + 1].toInt() and 0xFF) shl 8)
    private fun i32(off: Int) = le32(data, off)
}

internal fun le16(b: ByteArray, off: Int): Int =
    if (off + 1 >= b.size || off < 0) 0 else (b[off].toInt() and 0xFF) or ((b[off + 1].toInt() and 0xFF) shl 8)

internal fun le32(b: ByteArray, off: Int): Int =
    if (off + 3 >= b.size || off < 0) 0 else (b[off].toInt() and 0xFF) or ((b[off + 1].toInt() and 0xFF) shl 8) or
        ((b[off + 2].toInt() and 0xFF) shl 16) or ((b[off + 3].toInt() and 0xFF) shl 24)
