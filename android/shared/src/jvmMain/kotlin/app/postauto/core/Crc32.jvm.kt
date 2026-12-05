package app.postauto.core

import java.util.zip.CRC32

internal actual fun crc32(): Crc32 = object : Crc32 {
    private val crc = CRC32()

    override fun update(bytes: ByteArray, length: Int) = crc.update(bytes, 0, length)

    override val value: Long get() = crc.value
}
