package app.postauto.core

import okio.Buffer
import okio.FileSystem
import okio.Path.Companion.toPath
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class ZipArchiveTest {
    private fun resource(name: String) = File(javaClass.getResource("/zip/$name")!!.toURI()).path.toPath()

    /** STA's feed: ZIP64 extra with sizes only (Okio's openZip reads every entry from offset 0 here). */
    @Test fun zip64SizesOnly() {
        ZipArchive.open(FileSystem.SYSTEM, resource("zip64_sizes_only.zip")).use { z ->
            assertEquals("alpha\n".repeat(50), z.read("a.txt")!!.readUtf8())
            assertEquals("id,name\n1,Brixen\n2,Bozen\n", z.read("b.txt")!!.readUtf8())
            assertEquals("", z.read("empty.txt")!!.readUtf8())
            assertEquals(25L, z.size("b.txt"))
            assertNull(z.read("missing.txt"))
        }
    }

    @Test fun plainJavaZip() {
        val f = File.createTempFile("plain", ".zip").apply { deleteOnExit() }
        ZipOutputStream(f.outputStream()).use { zo ->
            zo.putNextEntry(ZipEntry("x.txt")); zo.write("hello".toByteArray()); zo.closeEntry()
            zo.putNextEntry(ZipEntry("y.txt").apply { method = ZipEntry.STORED; size = 3; crc = java.util.zip.CRC32().apply { update("abc".toByteArray()) }.value })
            zo.write("abc".toByteArray()); zo.closeEntry()
        }
        ZipArchive.open(FileSystem.SYSTEM, f.path.toPath()).use { z ->
            assertEquals("hello", z.read("x.txt")!!.readUtf8())
            assertEquals("abc", z.read("y.txt")!!.readUtf8())
        }
    }

    /** More than 65535 entries: java.util.zip writes a ZIP64 end record. */
    @Test fun zip64EndRecord() {
        val f = File.createTempFile("many", ".zip").apply { deleteOnExit() }
        ZipOutputStream(f.outputStream().buffered()).use { zo ->
            repeat(70_000) { zo.putNextEntry(ZipEntry("e$it.txt")); zo.write("v$it".toByteArray()); zo.closeEntry() }
        }
        ZipArchive.open(FileSystem.SYSTEM, f.path.toPath()).use { z ->
            assertEquals(70_000, z.names().size)
            assertEquals("v0", z.read("e0.txt")!!.readUtf8())
            assertEquals("v69999", z.read("e69999.txt")!!.readUtf8())
        }
    }

    private fun storedZip(name: String, data: ByteArray, flip: Boolean): File {
        val f = File.createTempFile("stored", ".zip").apply { deleteOnExit() }
        val crc = java.util.zip.CRC32().apply { update(data) }.value
        ZipOutputStream(f.outputStream()).use { zo ->
            zo.putNextEntry(ZipEntry(name).apply { method = ZipEntry.STORED; size = data.size.toLong(); this.crc = crc })
            zo.write(data); zo.closeEntry()
        }
        if (flip) {
            val bytes = f.readBytes()
            val at = String(bytes, Charsets.ISO_8859_1).indexOf(String(data, Charsets.ISO_8859_1))
            bytes[at + 2] = (bytes[at + 2].toInt() xor 1).toByte()
            f.writeBytes(bytes)
        }
        return f
    }

    @Test fun storedEntryCrcMismatchThrows() {
        val f = storedZip("x.txt", "hello world, hello zip".toByteArray(), flip = true)
        ZipArchive.open(FileSystem.SYSTEM, f.path.toPath()).use { z ->
            val e = assertThrows(okio.IOException::class.java) { z.read("x.txt")!!.readUtf8() }
            assertTrue(e.message!!.contains("crc"))
        }
    }

    @Test fun intactStoredEntryPassesCrc() {
        val f = storedZip("x.txt", "hello world, hello zip".toByteArray(), flip = false)
        ZipArchive.open(FileSystem.SYSTEM, f.path.toPath()).use { z ->
            assertEquals("hello world, hello zip", z.read("x.txt")!!.readUtf8())
        }
    }

    @Test fun overlongLineThrows() {
        val f = storedZip("x.txt", ByteArray(100 * 1024) { 'a'.code.toByte() }, flip = false)
        ZipArchive.open(FileSystem.SYSTEM, f.path.toPath()).use { z ->
            assertThrows(okio.IOException::class.java) { CsvReader(z.read("x.txt")!!) }
            Unit
        }
        val row = Buffer().writeUtf8("h\n").writeUtf8("a".repeat(100 * 1024)).writeUtf8("\n")
        assertThrows(okio.IOException::class.java) { CsvReader(row).forEach { } }
        Unit
    }

    @Test fun inflatedPastDeclaredSizeThrows() {
        val f = File.createTempFile("bomb", ".zip").apply { deleteOnExit() }
        ZipOutputStream(f.outputStream()).use { zo ->
            zo.putNextEntry(ZipEntry("x.txt")); zo.write(ByteArray(1_000_000) { 'a'.code.toByte() }); zo.closeEntry()
        }
        val bytes = f.readBytes()
        var cd = -1
        for (i in bytes.size - 4 downTo 0) {
            if (bytes[i] == 'P'.code.toByte() && bytes[i + 1] == 'K'.code.toByte() && bytes[i + 2].toInt() == 1 && bytes[i + 3].toInt() == 2) { cd = i; break }
        }
        assertTrue(cd >= 0)
        bytes[cd + 24] = 100; bytes[cd + 25] = 0; bytes[cd + 26] = 0; bytes[cd + 27] = 0 // declared size 100
        f.writeBytes(bytes)
        ZipArchive.open(FileSystem.SYSTEM, f.path.toPath()).use { z ->
            val src = z.read("x.txt")!!
            val e = assertThrows(okio.IOException::class.java) { src.readByteArray() }
            assertTrue(e.message!!.contains("size mismatch"))
        }
        Unit
    }

    @Test fun finalUnterminatedLineStillRead() {
        val rows = ArrayList<List<String>>()
        CsvReader(Buffer().writeUtf8("a,b\n1,2\n3,4")).forEach { rows += it.toList() }
        assertEquals(listOf(listOf("1", "2"), listOf("3", "4")), rows)
    }

    private fun plainZipBytes(): ByteArray {
        val bo = java.io.ByteArrayOutputStream()
        ZipOutputStream(bo).use { zo ->
            zo.putNextEntry(ZipEntry("x.txt")); zo.write("hello world".toByteArray()); zo.closeEntry()
        }
        return bo.toByteArray()
    }

    private fun lastIndexOfSig(b: ByteArray, sig: Int): Int =
        (b.size - 4 downTo 0).first { i -> java.nio.ByteBuffer.wrap(b, i, 4).order(java.nio.ByteOrder.LITTLE_ENDIAN).int == sig }

    @Test fun corruptCentralDirectoryClosesFile() {
        val b = plainZipBytes()
        val cd = lastIndexOfSig(b, 0x02014b50)
        val eocd = lastIndexOfSig(b, 0x06054b50)
        // Keep the first 10 bytes of the central directory and the end record: the entry is cut short.
        val cut = b.copyOfRange(0, cd + 10) + b.copyOfRange(eocd, b.size)
        val fs = okio.fakefilesystem.FakeFileSystem()
        val p = "/bad.zip".toPath()
        fs.write(p) { write(cut) }
        assertThrows(Exception::class.java) { ZipArchive.open(fs, p) }
        fs.checkNoOpenFiles()
    }

    @Test fun unsupportedCompressionClosesFile() {
        val b = plainZipBytes()
        // Method 12 in the local header (offset 8) and the central directory (offset 10 of its record).
        b[8] = 12
        b[lastIndexOfSig(b, 0x02014b50) + 10] = 12
        val fs = okio.fakefilesystem.FakeFileSystem()
        val p = "/m12.zip".toPath()
        fs.write(p) { write(b) }
        val z = ZipArchive.open(fs, p)
        assertThrows(Exception::class.java) { z.read("x.txt") }
        z.close()
        fs.checkNoOpenFiles()
    }
}
