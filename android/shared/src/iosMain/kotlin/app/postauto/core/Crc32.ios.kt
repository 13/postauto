package app.postauto.core

/** Byte-wise table CRC-32 (common Kotlin, no cinterop). */
internal actual fun crc32(): Crc32 = TableCrc32()

private class TableCrc32 : Crc32 {
    private var crc = -1

    override fun update(bytes: ByteArray, length: Int) {
        var c = crc
        for (i in 0 until length) c = TABLE[(c xor bytes[i].toInt()) and 0xff] xor (c ushr 8)
        crc = c
    }

    override val value: Long get() = crc.inv().toLong() and 0xffffffffL

    private companion object {
        val TABLE = IntArray(256) { n ->
            var c = n
            repeat(8) { c = if (c and 1 != 0) (c ushr 1) xor 0xEDB88320.toInt() else c ushr 1 }
            c
        }
    }
}
