package app.postauto.core

/**
 * CRC-32 (the ZIP/zlib polynomial) of the bytes passed to [update]. The platform's own where it has one ([crc32]): the
 * timetable import checks about 740 MB with it, and java.util.zip's is hardware-accelerated (a byte-wise table in
 * Kotlin took 0.8 s on a desktop for shapes.txt alone).
 */
internal interface Crc32 {
    fun update(bytes: ByteArray, length: Int)

    /** The CRC of everything passed so far, as an unsigned 32-bit value. */
    val value: Long
}

internal expect fun crc32(): Crc32
