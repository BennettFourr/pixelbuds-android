package io.github.pixelbuds.android.maestro

import java.io.ByteArrayOutputStream

/**
 * Just enough protobuf to talk to the buds, so the app needs no protobuf
 * runtime or code generator.
 */
internal class ProtoWriter {
    private val out = ByteArrayOutputStream()

    fun toByteArray(): ByteArray = out.toByteArray()

    private fun rawVarint(value: Long) {
        var v = value
        while (v and 0x7FL.inv() != 0L) {
            out.write(((v and 0x7F) or 0x80).toInt())
            v = v ushr 7
        }
        out.write(v.toInt())
    }

    private fun tag(field: Int, wireType: Int) = rawVarint(((field shl 3) or wireType).toLong())

    /** Varint field. Proto3 omits zero values unless [always] (needed inside a oneof). */
    fun varint(field: Int, value: Long, always: Boolean = false) {
        if (value == 0L && !always) return
        tag(field, 0)
        rawVarint(value)
    }

    fun uint32(field: Int, value: Int, always: Boolean = false) =
        varint(field, value.toLong() and 0xFFFFFFFFL, always)

    fun bool(field: Int, value: Boolean, always: Boolean = false) =
        varint(field, if (value) 1 else 0, always)

    fun fixed32(field: Int, value: Int) {
        if (value == 0) return
        tag(field, 5)
        for (i in 0 until 4) out.write((value ushr (8 * i)) and 0xFF)
    }

    fun bytes(field: Int, value: ByteArray, always: Boolean = false) {
        if (value.isEmpty() && !always) return
        tag(field, 2)
        rawVarint(value.size.toLong())
        out.write(value)
    }

    fun message(field: Int, block: ProtoWriter.() -> Unit) =
        bytes(field, ProtoWriter().apply(block).toByteArray(), always = true)
}

internal class ProtoField(val number: Int, val varint: Long = 0, val bytes: ByteArray? = null) {
    val int: Int get() = varint.toInt()
    val bool: Boolean get() = varint != 0L
    val message: ProtoMessage get() = ProtoMessage.parse(bytes ?: ByteArray(0))
}

internal class ProtoMessage(private val fields: List<ProtoField>) {
    /** The last occurrence of a field wins, as in protobuf. */
    operator fun get(number: Int): ProtoField? = fields.lastOrNull { it.number == number }

    val numbers: List<Int> get() = fields.map { it.number }

    companion object {
        fun parse(b: ByteArray): ProtoMessage {
            val fields = ArrayList<ProtoField>()
            var i = 0
            fun varint(): Long {
                var result = 0L
                var shift = 0
                while (true) {
                    require(i < b.size) { "truncated varint" }
                    val byte = b[i++].toInt() and 0xFF
                    result = result or ((byte and 0x7F).toLong() shl shift)
                    if (byte and 0x80 == 0) return result
                    shift += 7
                    require(shift < 64) { "varint too long" }
                }
            }
            fun fixed(n: Int): Long {
                require(i + n <= b.size) { "truncated fixed field" }
                var v = 0L
                for (k in 0 until n) v = v or ((b[i + k].toLong() and 0xFF) shl (8 * k))
                i += n
                return v
            }
            while (i < b.size) {
                val key = varint()
                val number = (key ushr 3).toInt()
                when ((key and 7).toInt()) {
                    0 -> fields += ProtoField(number, varint = varint())
                    1 -> fields += ProtoField(number, varint = fixed(8))
                    2 -> {
                        val len = varint().toInt()
                        require(len >= 0 && i + len <= b.size) { "truncated bytes field" }
                        fields += ProtoField(number, bytes = b.copyOfRange(i, i + len))
                        i += len
                    }
                    5 -> fields += ProtoField(number, varint = fixed(4))
                    else -> throw IllegalArgumentException("unsupported wire type in field $number")
                }
            }
            return ProtoMessage(fields)
        }
    }
}
