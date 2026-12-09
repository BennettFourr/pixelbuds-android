package io.github.pixelbuds.android.maestro

import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull

/** UUID under which the buds advertise the Maestro RFCOMM service. */
val MAESTRO_UUID: UUID = UUID.fromString("25e97ff7-24ce-4c4c-8951-f764a708f7b5")

class RpcException(val status: Int, message: String) : IOException(message)

/**
 * A minimal Pigweed RPC (pw_rpc) client over the buds' Maestro channel.
 *
 * Call [start] once; it reads packets on [Dispatchers.IO] until the stream
 * closes, then fails every pending call.
 */
class MaestroClient(
    private val input: InputStream,
    private val output: OutputStream,
) {
    private data class CallKey(val channel: Int, val service: Int, val method: Int, val call: Int)

    private sealed interface Pending {
        class Unary(val result: CompletableDeferred<ByteArray>) : Pending
        class Stream(val items: Channel<ByteArray>) : Pending
    }

    private val pending = ConcurrentHashMap<CallKey, Pending>()
    private val writeLock = Any()
    private val unaryLock = Mutex()
    val closed = CompletableDeferred<Throwable>()

    fun start(scope: CoroutineScope): Job = scope.launch(Dispatchers.IO) {
        val decoder = Hdlc.Decoder()
        val buf = ByteArray(4096)
        val error: Throwable = try {
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                decoder.feed(buf, n) { frame ->
                    if (frame.control != CONTROL) return@feed
                    val packet = runCatching { RpcPacket.decode(frame.data) }.getOrNull() ?: return@feed
                    dispatch(packet)
                }
            }
            IOException("connection closed")
        } catch (e: Throwable) {
            e
        }
        failAll(error)
    }

    private fun failAll(error: Throwable) {
        closed.complete(error)
        for (key in pending.keys.toList()) {
            when (val p = pending.remove(key)) {
                is Pending.Unary -> p.result.completeExceptionally(error)
                is Pending.Stream -> p.items.close(error)
                null -> {}
            }
        }
    }

    private fun dispatch(packet: RpcPacket) {
        val key = CallKey(packet.channelId, packet.serviceId, packet.methodId, packet.callId)
        when (packet.type) {
            RpcPacket.RESPONSE -> when (val p = pending.remove(key)) {
                is Pending.Unary ->
                    if (packet.status == 0) p.result.complete(packet.payload)
                    else p.result.completeExceptionally(RpcException(packet.status, "rpc failed: status ${packet.status}"))
                is Pending.Stream -> p.items.close()
                null -> {}
            }
            RpcPacket.SERVER_ERROR -> {
                val error = RpcException(packet.status, "server error: status ${packet.status}")
                when (val p = pending.remove(key)) {
                    is Pending.Unary -> p.result.completeExceptionally(error)
                    is Pending.Stream -> p.items.close(error)
                    null -> {}
                }
            }
            RpcPacket.SERVER_STREAM -> when (val p = pending[key]) {
                is Pending.Stream -> p.items.trySend(packet.payload)
                else -> {}
            }
        }
    }

    private fun send(packet: RpcPacket) {
        val frame = Hdlc.Frame(addressForChannel(packet.channelId), CONTROL, packet.encode())
        val bytes = Hdlc.encode(frame)
        synchronized(writeLock) {
            output.write(bytes)
            output.flush()
        }
    }

    private suspend fun sendIo(packet: RpcPacket) = withContext(Dispatchers.IO) { send(packet) }

    /**
     * Finds the channel the buds talk on. On connect they push a
     * `GetSoftwareInfo` response on one of six channels; if that doesn't come,
     * ask on all of them and take whichever answers.
     */
    suspend fun resolveChannel(): Int {
        val (service, method) = ids("maestro_pw.Maestro/GetSoftwareInfo")
        val found = CompletableDeferred<Int>()
        val keys = RESOLVE_CHANNELS.map { ch ->
            val key = CallKey(ch, service, method, OPEN_CALL_ID)
            val result = CompletableDeferred<ByteArray>()
            result.invokeOnCompletion { e -> if (e == null) found.complete(ch) }
            pending[key] = Pending.Unary(result)
            key
        }
        try {
            withTimeoutOrNull(3_000) { found.await() }?.let { return it }
            for (key in keys) {
                sendIo(RpcPacket(RpcPacket.REQUEST, key.channel, service, method, callId = OPEN_CALL_ID))
            }
            return withTimeout(5_000) { found.await() }
        } finally {
            keys.forEach { pending.remove(it) }
        }
    }

    suspend fun unary(channel: Int, path: String, payload: ByteArray = ByteArray(0)): ByteArray =
        unaryLock.withLock {
            val (service, method) = ids(path)
            val key = CallKey(channel, service, method, 0)
            val result = CompletableDeferred<ByteArray>()
            pending[key] = Pending.Unary(result)
            try {
                sendIo(RpcPacket(RpcPacket.REQUEST, channel, service, method, payload))
                withTimeout(5_000) { result.await() }
            } finally {
                pending.remove(key)
            }
        }

    fun serverStream(channel: Int, path: String, payload: ByteArray = ByteArray(0)): Flow<ByteArray> = flow {
        val (service, method) = ids(path)
        val key = CallKey(channel, service, method, 0)
        val items = Channel<ByteArray>(Channel.UNLIMITED)
        pending[key] = Pending.Stream(items)
        try {
            sendIo(RpcPacket(RpcPacket.REQUEST, channel, service, method, payload))
            for (item in items) emit(item)
        } finally {
            if (pending.remove(key) != null && !closed.isCompleted) {
                // Tell the buds we're no longer listening (status CANCELLED).
                try {
                    send(RpcPacket(RpcPacket.CLIENT_ERROR, channel, service, method, status = 1))
                } catch (_: IOException) {
                }
            }
        }
    }

    private companion object {
        const val CONTROL = 0x03
        const val OPEN_CALL_ID = -1 // 0xFFFFFFFF

        // Peers in the HDLC address.
        const val CASE = 2
        const val LEFT_BT_CORE = 3
        const val RIGHT_BT_CORE = 4
        const val LEFT_SENSOR_HUB = 5
        const val RIGHT_SENSOR_HUB = 6
        const val MAESTRO_A = 10
        const val MAESTRO_B = 13

        val CHANNELS = mapOf(
            18 to (MAESTRO_A to CASE),
            19 to (MAESTRO_A to LEFT_BT_CORE),
            20 to (MAESTRO_A to LEFT_SENSOR_HUB),
            21 to (MAESTRO_A to RIGHT_BT_CORE),
            22 to (MAESTRO_A to RIGHT_SENSOR_HUB),
            23 to (MAESTRO_B to CASE),
            24 to (MAESTRO_B to LEFT_BT_CORE),
            25 to (MAESTRO_B to LEFT_SENSOR_HUB),
            26 to (MAESTRO_B to RIGHT_BT_CORE),
            27 to (MAESTRO_B to RIGHT_SENSOR_HUB),
        )
        val RESOLVE_CHANNELS = listOf(18, 19, 21, 23, 24, 26)

        fun addressForChannel(channel: Int): Long {
            val (source, target) = CHANNELS[channel] ?: throw IllegalArgumentException("unknown channel $channel")
            return (((source and 0xF) shl 6) or ((target and 0xF) shl 10)).toLong()
        }

        fun ids(path: String): Pair<Int, Int> {
            val split = path.lastIndexOf('/')
            return pwHash(path.substring(0, split)) to pwHash(path.substring(split + 1))
        }
    }
}

/** The `maestro_pw.Maestro` service calls the app uses. */
class MaestroService(private val client: MaestroClient, private val channel: Int) {
    suspend fun readSetting(id: Int): SettingValue? {
        val req = ProtoWriter().apply { varint(4, id.toLong(), always = true) }.toByteArray()
        val rsp = client.unary(channel, "maestro_pw.Maestro/ReadSetting", req)
        val value = ProtoMessage.parse(rsp)[4]?.message ?: return null
        return SettingValue.decode(value)
    }

    suspend fun writeSetting(value: SettingValue) {
        val req = ProtoWriter().apply { bytes(4, SettingValue.encode(value), always = true) }.toByteArray()
        client.unary(channel, "maestro_pw.Maestro/WriteSetting", req)
    }

    fun battery(): Flow<Battery> = flow {
        client.serverStream(channel, "maestro_pw.Maestro/SubscribeRuntimeInfo")
            .collect { emit(decodeBattery(it)) }
    }

    fun settingsChanges(): Flow<SettingValue> = flow {
        client.serverStream(channel, "maestro_pw.Maestro/SubscribeToSettingsChanges").collect { rsp ->
            val value = ProtoMessage.parse(rsp)[4]?.message ?: return@collect
            SettingValue.decode(value)?.let { emit(it) }
        }
    }
}
