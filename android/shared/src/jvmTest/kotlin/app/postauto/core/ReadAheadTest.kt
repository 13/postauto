package app.postauto.core

import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import okio.Buffer
import okio.IOException
import okio.Source
import okio.Timeout
import okio.buffer
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class ReadAheadTest {
    /** Hands out at most [step] bytes a read, like an inflater does. */
    private class Trickle(private val data: ByteArray, private val step: Int, private val failAtEnd: Boolean = false) : Source {
        private var pos = 0
        var closed = false

        override fun read(sink: Buffer, byteCount: Long): Long {
            if (pos == data.size) {
                if (failAtEnd) throw IOException("crc mismatch: x")
                return -1
            }
            val n = minOf(byteCount.toInt(), step, data.size - pos)
            sink.write(data, pos, n)
            pos += n
            return n.toLong()
        }

        override fun timeout() = Timeout.NONE
        override fun close() { closed = true }
    }

    @Test fun sameBytes() = runBlocking {
        val data = Random(1).nextBytes(1_000_003)
        for (step in listOf(1_000, 77_777, 1 shl 20)) {
            val src = Trickle(data, step)
            val read = withContext(IO) { readAhead(src, chunkSize = 4096, chunks = 3).buffer().use { it.readByteArray() } }
            assertContentEquals(data, read)
            assertEquals(true, src.closed)
        }
    }

    @Test fun empty() = runBlocking {
        assertEquals(0, withContext(IO) { readAhead(Trickle(ByteArray(0), 10)).buffer().use { it.readByteArray().size } })
    }

    @Test fun failureReachesTheReader() {
        val e = assertFailsWith<IOException> {
            runBlocking {
                withContext(IO) { readAhead(Trickle(ByteArray(10_000), 999, failAtEnd = true), chunkSize = 1024).buffer().use { it.readByteArray() } }
            }
        }
        assertEquals("crc mismatch: x", e.message)
    }
}
