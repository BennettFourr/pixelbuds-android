package io.github.pixelbuds.android.maestro

/** Noise-control modes, numbered as on the wire. */
enum class AncState(val wire: Int) {
    Off(1),
    Active(2),
    Aware(3),
    Adaptive(4);

    companion object {
        fun fromWire(v: Int): AncState? = entries.firstOrNull { it.wire == v }
    }
}

/** Which modes the buds' touch-and-hold gesture cycles through. */
data class AncGestureLoop(
    val active: Boolean,
    val off: Boolean,
    val aware: Boolean,
    val adaptive: Boolean,
) {
    fun includes(mode: AncState) = when (mode) {
        AncState.Active -> active
        AncState.Off -> off
        AncState.Aware -> aware
        AncState.Adaptive -> adaptive
    }
}

/** One battery: `level` is null when the buds don't report it (e.g. the case with both buds out). */
data class BatteryCell(val level: Int?, val charging: Boolean)

data class Battery(val left: BatteryCell, val right: BatteryCell, val case: BatteryCell)

/** The settings the app shows, with their `AllegroSettingType` / `SettingValue` field numbers. */
sealed interface SettingValue {
    data class InEarDetection(val on: Boolean) : SettingValue
    data class TouchControls(val on: Boolean) : SettingValue
    data class Multipoint(val on: Boolean) : SettingValue
    data class GestureLoop(val loop: AncGestureLoop) : SettingValue
    data class CurrentAnc(val state: AncState) : SettingValue
    data class ConversationDetection(val on: Boolean) : SettingValue

    companion object {
        const val ID_OHD = 2
        const val ID_GESTURE = 4
        const val ID_MULTIPOINT = 11
        const val ID_ANC_LOOP = 12
        const val ID_CURRENT_ANC = 13
        const val ID_SPEECH_DETECTION = 22

        val READABLE = listOf(ID_CURRENT_ANC, ID_ANC_LOOP, ID_OHD, ID_MULTIPOINT, ID_SPEECH_DETECTION, ID_GESTURE)

        /** Decodes a `maestro_pw.SettingValue`; null for settings the app doesn't use. */
        internal fun decode(m: ProtoMessage): SettingValue? {
            for (n in m.numbers.reversed()) {
                val f = m[n]!!
                return when (n) {
                    ID_OHD -> InEarDetection(f.bool)
                    ID_GESTURE -> TouchControls(f.bool)
                    ID_MULTIPOINT -> Multipoint(f.bool)
                    ID_ANC_LOOP -> f.message.let {
                        GestureLoop(
                            AncGestureLoop(
                                active = it[1]?.bool ?: false,
                                off = it[2]?.bool ?: false,
                                aware = it[3]?.bool ?: false,
                                adaptive = it[4]?.bool ?: false,
                            )
                        )
                    }
                    ID_CURRENT_ANC -> AncState.fromWire(f.int)?.let(::CurrentAnc)
                    ID_SPEECH_DETECTION -> ConversationDetection(f.bool)
                    else -> continue
                }
            }
            return null
        }

        internal fun encode(v: SettingValue): ByteArray = ProtoWriter().apply {
            when (v) {
                is InEarDetection -> bool(ID_OHD, v.on, always = true)
                is TouchControls -> bool(ID_GESTURE, v.on, always = true)
                is Multipoint -> bool(ID_MULTIPOINT, v.on, always = true)
                is ConversationDetection -> bool(ID_SPEECH_DETECTION, v.on, always = true)
                is CurrentAnc -> varint(ID_CURRENT_ANC, v.state.wire.toLong(), always = true)
                is GestureLoop -> message(ID_ANC_LOOP) {
                    bool(1, v.loop.active)
                    bool(2, v.loop.off)
                    bool(3, v.loop.aware)
                    bool(4, v.loop.adaptive)
                }
            }
        }.toByteArray()
    }
}

/** `pw.rpc.packet.RpcPacket`. */
internal data class RpcPacket(
    val type: Int,
    val channelId: Int,
    val serviceId: Int,
    val methodId: Int,
    val payload: ByteArray = ByteArray(0),
    val status: Int = 0,
    val callId: Int = 0,
) {
    fun encode(): ByteArray = ProtoWriter().apply {
        uint32(1, type)
        uint32(2, channelId)
        fixed32(3, serviceId)
        fixed32(4, methodId)
        bytes(5, payload)
        uint32(6, status)
        uint32(7, callId)
    }.toByteArray()

    companion object {
        const val REQUEST = 0
        const val RESPONSE = 1
        const val CLIENT_ERROR = 4
        const val SERVER_ERROR = 5
        const val SERVER_STREAM = 7

        fun decode(b: ByteArray): RpcPacket {
            val m = ProtoMessage.parse(b)
            return RpcPacket(
                type = m[1]?.int ?: 0,
                channelId = m[2]?.int ?: 0,
                serviceId = m[3]?.int ?: 0,
                methodId = m[4]?.int ?: 0,
                payload = m[5]?.bytes ?: ByteArray(0),
                status = m[6]?.int ?: 0,
                callId = m[7]?.int ?: 0,
            )
        }
    }
}

internal fun decodeBattery(runtimeInfo: ByteArray): Battery {
    val info = ProtoMessage.parse(runtimeInfo)[6]?.message
    fun cell(n: Int): BatteryCell {
        val c = info?.get(n)?.message ?: return BatteryCell(null, false)
        return BatteryCell(
            level = c[1]?.int?.coerceIn(0, 100) ?: 0,
            charging = c[2]?.int == 2,
        )
    }
    // BatteryInfo: case = 1, left = 2, right = 3
    return Battery(left = cell(2), right = cell(3), case = cell(1))
}

/** pw_rpc identifies services and methods by this hash of their names. */
internal fun pwHash(name: String): Int {
    var hash = name.length
    var coef = 65599
    for (ch in name) {
        hash += coef * ch.code
        coef *= 65599
    }
    return hash
}
