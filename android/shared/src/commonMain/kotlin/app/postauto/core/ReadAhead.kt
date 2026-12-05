package app.postauto.core

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import okio.Buffer
import okio.Source
import okio.Timeout
import okio.use

/**
 * [source] read on another coroutine of [scope] (an I/O dispatcher) while the caller reads the result: for shapes.txt,
 * where inflating 600 MB and parsing it took a phone 1.9 s and 3.4 s one after the other. At most [chunks] buffers of
 * [chunkSize] bytes are in flight, recycled (no allocation per chunk). A failure while reading [source] (a bad CRC at
 * its end included) is thrown to the reader as it was; closing the result stops the reading and closes [source].
 *
 * Blocking: the reader waits on a thread of its own, never on the reading coroutine's dispatcher with one thread.
 */
internal fun CoroutineScope.readAhead(source: Source, chunkSize: Int = 256 * 1024, chunks: Int = 4): Source {
    class Chunk(val bytes: ByteArray, var size: Int)

    val empty = Channel<Chunk>(chunks)
    repeat(chunks) { empty.trySend(Chunk(ByteArray(chunkSize), 0)) }
    val full = Channel<Chunk>(chunks)
    val job = launch(IO) {
        try {
            source.use { src ->
                val tmp = Buffer()
                while (true) {
                    val c = empty.receive()
                    var n = 0
                    while (n < chunkSize) {
                        if (tmp.size == 0L && src.read(tmp, (chunkSize - n).toLong()) < 0) break
                        val r = tmp.read(c.bytes, n, chunkSize - n)
                        if (r > 0) n += r
                    }
                    if (n == 0) break
                    c.size = n
                    full.send(c)
                }
            }
            full.close()
        } catch (e: Throwable) {
            full.close(e)
            throw e
        }
    }

    return object : Source {
        private var current: Chunk? = null
        private var pos = 0
        private var done = false

        override fun read(sink: Buffer, byteCount: Long): Long {
            if (done) return -1
            var c = current
            if (c == null || pos == c.size) {
                if (c != null) empty.trySend(c)
                val r = runBlocking { full.receiveCatching() }
                r.exceptionOrNull()?.let { throw it }
                c = r.getOrNull()
                if (c == null) {
                    done = true
                    current = null
                    return -1
                }
                current = c
                pos = 0
            }
            val n = minOf(byteCount, (c.size - pos).toLong()).toInt()
            sink.write(c.bytes, pos, n)
            pos += n
            return n.toLong()
        }

        override fun timeout(): Timeout = Timeout.NONE

        override fun close() {
            done = true
            job.cancel()
            full.cancel()
            empty.cancel()
        }
    }
}
