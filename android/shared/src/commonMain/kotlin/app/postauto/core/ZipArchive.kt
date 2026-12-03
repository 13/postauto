package app.postauto.core

import okio.Buffer
import okio.BufferedSource
import okio.Closeable
import okio.FileHandle
import okio.FileSystem
import okio.ForwardingSource
import okio.IOException
import okio.Inflater
import okio.InflaterSource
import okio.Path
import okio.Source
import okio.buffer
import okio.use

/**
 * Minimal read-only ZIP reader (stored + deflate, ZIP64). Exists because Okio's `openZip` mis-reads archives whose
 * ZIP64 extra field carries only the two sizes (as STA's GTFS feed does) and then serves every entry from offset 0.
 */
class ZipArchive private constructor(private val handle: FileHandle, private val entries: Map<String, Entry>) : Closeable {

    private class Entry(val method: Int, val compressedSize: Long, val size: Long, val localHeader: Long, val crc: Long)

    fun names(): Set<String> = entries.keys

    /** Uncompressed size, or null if there is no such entry. */
    fun size(name: String): Long? = entries[name]?.size

    /** The entry's content, or null if there is no such entry. */
    fun read(name: String): BufferedSource? {
        val e = entries[name] ?: return null
        val header = Buffer()
        handle.read(e.localHeader, header, 30)
        if (header.readIntLe() != LOCAL_SIG) throw IOException("bad local header for $name")
        header.skip(22)
        val nameLen = header.readShortLe().toInt() and 0xffff
        val extraLen = header.readShortLe().toInt() and 0xffff
        val raw: Source = LimitedSource(handle.source(e.localHeader + 30 + nameLen + extraLen), e.compressedSize)
        try {
            val content = when (e.method) {
                0 -> raw
                8 -> InflaterSource(raw.buffer(), Inflater(true))
                else -> throw IOException("unsupported compression ${e.method} for $name")
            }
            return CheckedSource(content, name, e.crc, e.size).buffer()
        } catch (t: Throwable) {
            raw.close()
            throw t
        }
    }

    override fun close() = handle.close()

    private class LimitedSource(source: Source, private var remaining: Long) : ForwardingSource(source) {
        override fun read(sink: Buffer, byteCount: Long): Long {
            if (remaining <= 0) return -1
            val n = super.read(sink, minOf(byteCount, remaining))
            if (n > 0) remaining -= n
            return n
        }
    }

    /** Verifies size and CRC32 once the entry has been read to its end; an early close checks nothing. */
    private class CheckedSource(source: Source, val name: String, val expectedCrc: Long, val expectedSize: Long) : ForwardingSource(source) {
        private val tmp = Buffer()
        private val scratch = ByteArray(8192)
        private var crc = Crc32.INIT
        private var size = 0L
        private var done = false

        override fun read(sink: Buffer, byteCount: Long): Long {
            val n = super.read(tmp, minOf(byteCount, expectedSize - size + 1)) // one byte past the declared size is enough to know
            if (n < 0) {
                if (!done) {
                    done = true
                    if (size != expectedSize) throw IOException("size mismatch: $name")
                    if (Crc32.finish(crc) != expectedCrc) throw IOException("crc mismatch: $name")
                }
                return -1
            }
            while (true) {
                val k = tmp.read(scratch)
                if (k <= 0) break
                crc = Crc32.update(crc, scratch, k)
                sink.write(scratch, 0, k)
            }
            size += n
            if (size > expectedSize) throw IOException("size mismatch: $name")
            return n
        }
    }

    private object Crc32 {
        const val INIT = -1
        private val table = IntArray(256) { n ->
            var c = n
            repeat(8) { c = if (c and 1 != 0) (c ushr 1) xor 0xEDB88320.toInt() else c ushr 1 }
            c
        }

        fun update(crc: Int, b: ByteArray, len: Int): Int {
            var c = crc
            for (i in 0 until len) c = table[(c xor b[i].toInt()) and 0xff] xor (c ushr 8)
            return c
        }

        fun finish(crc: Int): Long = crc.inv().toLong() and 0xffffffffL
    }

    companion object {
        private const val LOCAL_SIG = 0x04034b50
        private const val CENTRAL_SIG = 0x02014b50
        private const val EOCD_SIG = 0x06054b50
        private const val ZIP64_LOCATOR_SIG = 0x07064b50
        private const val ZIP64_EOCD_SIG = 0x06064b50
        private const val MAX32 = 0xffffffffL

        fun open(fs: FileSystem, path: Path): ZipArchive {
            val handle = fs.openReadOnly(path)
            try {
                return ZipArchive(handle, readCentralDirectory(handle))
            } catch (e: Throwable) {
                handle.close()
                throw e
            }
        }

        private fun bytes(h: FileHandle, at: Long, n: Long): Buffer = Buffer().also { b ->
            var got = 0L
            while (got < n) {
                val r = h.read(at + got, b, n - got)
                if (r <= 0) throw IOException("unexpected end of zip")
                got += r
            }
        }

        private fun readCentralDirectory(h: FileHandle): Map<String, Entry> {
            val size = h.size()
            val tailLen = minOf(size, 22L + 65535)
            val tail = bytes(h, size - tailLen, tailLen).readByteArray()
            var eocd = -1
            for (i in tail.size - 22 downTo 0) {
                if (tail.intLe(i) == EOCD_SIG) { eocd = i; break }
            }
            if (eocd < 0) throw IOException("not a zip file")
            var count = tail.shortLe(eocd + 10).toLong()
            var cdOffset = tail.intLe(eocd + 16).toLong() and MAX32
            val locator = eocd - 20
            if (locator >= 0 && tail.intLe(locator) == ZIP64_LOCATOR_SIG) {
                val z = bytes(h, tail.longLe(locator + 8), 56)
                if (z.readIntLe() != ZIP64_EOCD_SIG) throw IOException("bad zip64 end record")
                z.skip(20) // record size, versions, disk numbers
                z.skip(8) // entries on this disk
                count = z.readLongLe() // total entries
                z.skip(8) // central directory size
                cdOffset = z.readLongLe()
            }
            return h.source(cdOffset).buffer().use { cd ->
                val out = LinkedHashMap<String, Entry>()
                repeat(count.toInt()) {
                    if (cd.readIntLe() != CENTRAL_SIG) throw IOException("bad central directory")
                    cd.skip(6)
                    val method = cd.readShortLe().toInt() and 0xffff
                    cd.skip(4) // time, date
                    val crc = cd.readIntLe().toLong() and MAX32
                    var compressed = cd.readIntLe().toLong() and MAX32
                    var uncompressed = cd.readIntLe().toLong() and MAX32
                    val nameLen = cd.readShortLe().toInt() and 0xffff
                    val extraLen = cd.readShortLe().toInt() and 0xffff
                    val commentLen = cd.readShortLe().toInt() and 0xffff
                    cd.skip(8)
                    var offset = cd.readIntLe().toLong() and MAX32
                    val name = cd.readUtf8(nameLen.toLong())
                    val extra = Buffer().also { cd.readFully(it, extraLen.toLong()) }
                    while (extra.size >= 4) {
                        val id = extra.readShortLe().toInt() and 0xffff
                        val len = extra.readShortLe().toInt() and 0xffff
                        val field = Buffer().also { extra.readFully(it, minOf(len.toLong(), extra.size)) }
                        if (id == 1) {
                            // Only the values that overflowed in the fixed header are present, in this order.
                            if (uncompressed == MAX32 && field.size >= 8) uncompressed = field.readLongLe()
                            if (compressed == MAX32 && field.size >= 8) compressed = field.readLongLe()
                            if (offset == MAX32 && field.size >= 8) offset = field.readLongLe()
                        }
                    }
                    cd.skip(commentLen.toLong())
                    if (!name.endsWith("/")) out[name] = Entry(method, compressed, uncompressed, offset, crc)
                }
                out
            }
        }

        private fun ByteArray.intLe(i: Int) =
            (this[i].toInt() and 0xff) or ((this[i + 1].toInt() and 0xff) shl 8) or
                ((this[i + 2].toInt() and 0xff) shl 16) or ((this[i + 3].toInt() and 0xff) shl 24)

        private fun ByteArray.shortLe(i: Int) = (this[i].toInt() and 0xff) or ((this[i + 1].toInt() and 0xff) shl 8)

        private fun ByteArray.longLe(i: Int) = (intLe(i).toLong() and MAX32) or (intLe(i + 4).toLong() shl 32)
    }
}
