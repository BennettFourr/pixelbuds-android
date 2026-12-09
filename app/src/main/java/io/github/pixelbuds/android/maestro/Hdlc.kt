package io.github.pixelbuds.android.maestro

import java.io.ByteArrayOutputStream
import java.util.zip.CRC32

/**
 * HDLC-style framing used by the Maestro protocol (as in Pigweed's pw_hdlc):
 * `0x7E | address (varint) | control | data | CRC-32 (LE) | 0x7E`, with
 * `0x7D`/`0x7E` escaped as `0x7D, byte ^ 0x20`.
 */
internal object Hdlc {
    private const val FLAG = 0x7E
    private const val ESCAPE = 0x7D
    private const val MASK = 0x20

    class Frame(val address: Long, val control: Int, val data: ByteArray)

    fun encode(frame: Frame): ByteArray {
        val out = ByteArrayOutputStream(frame.data.size + 16)
        val crc = CRC32()
        fun put(byte: Int) {
            val b = byte and 0xFF
            crc.update(b)
            if (b == FLAG || b == ESCAPE) {
                out.write(ESCAPE)
                out.write(b xor MASK)
            } else {
                out.write(b)
            }
        }
        out.write(FLAG)
        encodeAddress(frame.address).forEach { put(it.toInt()) }
        put(frame.control)
        frame.data.forEach { put(it.toInt()) }
        val checksum = crc.value
        for (i in 0 until 4) put((checksum ushr (8 * i)).toInt())
        out.write(FLAG)
        return out.toByteArray()
    }

    /** HDLC address varint: 7 bits per byte, shifted left by one; bit 0 marks the last byte. */
    fun encodeAddress(value: Long): ByteArray {
        val out = ByteArrayOutputStream(5)
        var num = value and 0xFFFFFFFFL
        while (num ushr 7 != 0L) {
            out.write(((num and 0x7F) shl 1).toInt())
            num = num ushr 7
        }
        out.write((((num and 0x7F) shl 1) or 1).toInt())
        return out.toByteArray()
    }

    /** Returns the address and how many bytes it used, or null if invalid. */
    fun decodeAddress(bytes: ByteArray, end: Int): Pair<Long, Int>? {
        var address = 0L
        for (i in 0 until minOf(end, 5)) {
            val b = bytes[i].toInt() and 0xFF
            address = address or ((b ushr 1).toLong() shl (i * 7))
            if (address > 0xFFFFFFFFL) return null
            if (b and 1 == 1) return address to i + 1
        }
        return null
    }

    /** Incremental decoder: feed it raw bytes, get complete, checksum-valid frames back. */
    class Decoder(private val maxFrame: Int = 64 * 1024) {
        private val buf = ByteArrayOutputStream(4096)
        private var inFrame = false
        private var escape = false

        fun feed(bytes: ByteArray, len: Int = bytes.size, emit: (Frame) -> Unit) {
            for (i in 0 until len) {
                val b = bytes[i].toInt() and 0xFF
                if (b == FLAG) {
                    // A flag ends the current frame and starts the next one.
                    // An escape right before it means the frame is corrupt.
                    if (inFrame && !escape && buf.size() > 0) decode()?.let(emit)
                    buf.reset()
                    escape = false
                    inFrame = true
                    continue
                }
                if (!inFrame) continue
                when {
                    escape -> {
                        buf.write(b xor MASK)
                        escape = false
                    }
                    b == ESCAPE -> escape = true
                    else -> buf.write(b)
                }
                if (buf.size() > maxFrame) {
                    buf.reset()
                    inFrame = false
                    escape = false
                }
            }
        }

        private fun decode(): Frame? {
            val bytes = buf.toByteArray()
            val n = bytes.size
            if (n < 6) return null
            val crc = CRC32().apply { update(bytes, 0, n - 4) }.value
            var expected = 0L
            for (i in 0 until 4) expected = expected or ((bytes[n - 4 + i].toLong() and 0xFF) shl (8 * i))
            if (crc != expected) return null
            val (address, used) = decodeAddress(bytes, n - 4) ?: return null
            if (n < used + 5) return null
            val control = bytes[used].toInt() and 0xFF
            return Frame(address, control, bytes.copyOfRange(used + 1, n - 4))
        }
    }
}
