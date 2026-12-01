package app.postauto.core

import okio.FileSystem
import okio.Path.Companion.toPath
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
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
}
