package io.github.pixelbuds.android.maestro

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

/** Test vectors taken from pbpctrl's libmaestro. */
class ProtocolTest {
    private fun bytes(vararg v: Int) = ByteArray(v.size) { v[it].toByte() }

    @Test
    fun encodesFrames() {
        assertArrayEquals(
            bytes(0x7e, 0x06, 0x08, 0x09, 0x03, 0x8b, 0x3b, 0xf7, 0x42, 0x7e),
            Hdlc.encode(Hdlc.Frame(0x010203, 0x03, ByteArray(0))),
        )
        assertArrayEquals(
            bytes(
                0x7e, 0x06, 0x08, 0x09, 0x03, 0x05, 0x06, 0x07, 0x7d, 0x5d,
                0x7d, 0x5e, 0x7f, 0xff, 0xe6, 0x2d, 0x17, 0xc6, 0x7e,
            ),
            Hdlc.encode(Hdlc.Frame(0x010203, 0x03, bytes(0x05, 0x06, 0x07, 0x7d, 0x7e, 0x7f, 0xff))),
        )
    }

    @Test
    fun decodesFramesAcrossChunks() {
        val data = bytes(
            0x7e, 0x06, 0x08, 0x09, 0x03, 0x05, 0x06, 0x07, 0x7d, 0x5d,
            0x7d, 0x5e, 0x7f, 0xff, 0xe6, 0x2d, 0x17, 0xc6, 0x7e,
        )
        val frames = mutableListOf<Hdlc.Frame>()
        val dec = Hdlc.Decoder()
        dec.feed(data.copyOfRange(0, 9)) { frames += it }
        assertEquals(0, frames.size)
        dec.feed(data.copyOfRange(9, data.size)) { frames += it }
        // Then a corrupted copy, then a good one again.
        val bad = data.copyOf().also { it[12] = 0x00 }
        dec.feed(bad) { frames += it }
        dec.feed(data) { frames += it }
        assertEquals(2, frames.size)
        for (f in frames) {
            assertEquals(0x010203L, f.address)
            assertEquals(0x03, f.control)
            assertArrayEquals(bytes(0x05, 0x06, 0x07, 0x7d, 0x7e, 0x7f, 0xff), f.data)
        }
    }

    @Test
    fun addressVarints() {
        assertArrayEquals(bytes(0x68, 0x49), Hdlc.encodeAddress(0x01234))
        assertArrayEquals(bytes(0xa8, 0xd8, 0x43), Hdlc.encodeAddress(0x87654))
        assertArrayEquals(bytes(0x01), Hdlc.encodeAddress(0))
        assertArrayEquals(bytes(0xfe, 0xfe, 0xfe, 0xfe, 0x1f), Hdlc.encodeAddress(0xFFFFFFFFL))
        assertEquals(0x3fffL to 2, Hdlc.decodeAddress(bytes(0xfe, 0xff), 2))
    }

    @Test
    fun rpcPacketRoundTrip() {
        val p = RpcPacket(RpcPacket.REQUEST, 21, pwHash("a.B"), pwHash("C"), bytes(1, 2, 3), 0, -1)
        val d = RpcPacket.decode(p.encode())
        assertEquals(
            listOf(p.type, p.channelId, p.serviceId, p.methodId, p.status, p.callId),
            listOf(d.type, d.channelId, d.serviceId, d.methodId, d.status, d.callId),
        )
        assertArrayEquals(bytes(1, 2, 3), d.payload)
    }

    @Test
    fun settingValuesRoundTrip() {
        val values = listOf(
            SettingValue.CurrentAnc(AncState.Adaptive),
            SettingValue.InEarDetection(false),
            SettingValue.Multipoint(true),
            SettingValue.ConversationDetection(false),
            SettingValue.TouchControls(true),
            SettingValue.GestureLoop(AncGestureLoop(active = true, off = false, aware = true, adaptive = true)),
        )
        for (v in values) {
            assertEquals(v, SettingValue.decode(ProtoMessage.parse(SettingValue.encode(v))))
        }
    }

    @Test
    fun decodesBattery() {
        val info = ProtoWriter().apply {
            message(6) {
                message(2) { varint(1, 80); varint(2, 2) }
                message(3) { varint(1, 75); varint(2, 1) }
            }
        }.toByteArray()
        val b = decodeBattery(info)
        assertEquals(BatteryCell(80, true), b.left)
        assertEquals(BatteryCell(75, false), b.right)
        assertEquals(BatteryCell(null, false), b.case)
    }

    @Test
    fun hashMatchesPigweed() {
        // Reference values from pbpctrl's hash_65599 (u32, shown as signed Int).
        assertEquals(2128507370, pwHash("maestro_pw.Maestro"))
        assertEquals(1905916484, pwHash("GetSoftwareInfo"))
        assertEquals(-1362055599, pwHash("ReadSetting"))
    }
}
