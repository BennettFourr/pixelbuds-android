package io.github.pixelbuds.android

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothClass
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.BluetoothSocket
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.util.Log
import io.github.pixelbuds.android.maestro.AncGestureLoop
import io.github.pixelbuds.android.maestro.AncState
import io.github.pixelbuds.android.maestro.Battery
import io.github.pixelbuds.android.maestro.MAESTRO_UUID
import io.github.pixelbuds.android.maestro.MaestroClient
import io.github.pixelbuds.android.maestro.MaestroService
import io.github.pixelbuds.android.maestro.SettingValue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

sealed interface Link {
    data object NoPermission : Link
    data object BluetoothOff : Link
    data object Searching : Link
    data class Connecting(val name: String) : Link
    data class Connected(val name: String, val address: String) : Link
    data class Disconnected(val error: String?) : Link
}

/** The settings the app shows. `null` = not read yet / not supported. */
data class BudsSettings(
    val anc: AncState? = null,
    val ancLoop: AncGestureLoop? = null,
    val inEarDetection: Boolean? = null,
    val conversationDetection: Boolean? = null,
    val multipoint: Boolean? = null,
    val touchControls: Boolean? = null,
) {
    fun apply(v: SettingValue) = when (v) {
        is SettingValue.CurrentAnc -> copy(anc = v.state)
        is SettingValue.GestureLoop -> copy(ancLoop = v.loop)
        is SettingValue.InEarDetection -> copy(inEarDetection = v.on)
        is SettingValue.ConversationDetection -> copy(conversationDetection = v.on)
        is SettingValue.Multipoint -> copy(multipoint = v.on)
        is SettingValue.TouchControls -> copy(touchControls = v.on)
    }
}

data class BudsState(
    val link: Link = Link.Searching,
    val battery: Battery? = null,
    val settings: BudsSettings = BudsSettings(),
    /** Whether the buds are connected over LE Audio; null until known or before Android 13. */
    val leAudio: Boolean? = null,
)

/**
 * Earbuds other than Pixel Buds (e.g. Redmi) that are connected for audio.
 * The app can only read the battery level Android itself gets from them.
 */
data class OtherBuds(val name: String, val address: String, val battery: Int?)

/**
 * Owns the Bluetooth session with the buds. It only talks to buds that are
 * already connected for audio, so it never pulls them away from another
 * device. Runs while at least one screen or tile holds it via [acquire].
 */
@SuppressLint("MissingPermission") // every entry point checks BLUETOOTH_CONNECT first
object BudsManager {
    private const val TAG = "BudsManager"
    private const val RETRY_MS = 5_000L
    private const val LINGER_MS = 15_000L
    private const val LE_AUDIO_POLL_MS = 3_000L
    private const val OTHERS_POLL_MS = 5_000L
    private val EARBUD_CLASSES = setOf(
        BluetoothClass.Device.AUDIO_VIDEO_WEARABLE_HEADSET,
        BluetoothClass.Device.AUDIO_VIDEO_HANDSFREE,
        BluetoothClass.Device.AUDIO_VIDEO_HEADPHONES,
    )

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val _state = MutableStateFlow(BudsState())
    val state: StateFlow<BudsState> = _state.asStateFlow()
    private val _others = MutableStateFlow<List<OtherBuds>>(emptyList())
    val others: StateFlow<List<OtherBuds>> = _others.asStateFlow()

    private lateinit var appContext: Context
    private var users = 0
    private var job: Job? = null
    private var othersJob: Job? = null
    private var stopJob: Job? = null
    private var commands = Channel<SettingValue>(Channel.UNLIMITED)
    private val proxies = mutableMapOf<Int, BluetoothProfile>()

    fun init(context: Context) {
        if (!::appContext.isInitialized) appContext = context.applicationContext
    }

    /** Keep the connection up until the matching [release]. */
    fun acquire() {
        users++
        stopJob?.cancel()
        stopJob = null
        if (job?.isActive != true) {
            commands = Channel(Channel.UNLIMITED)
            job = scope.launch { run() }
        }
        if (othersJob?.isActive != true) othersJob = scope.launch { watchOthers() }
    }

    fun release() {
        users = (users - 1).coerceAtLeast(0)
        if (users == 0 && stopJob == null) {
            stopJob = scope.launch {
                delay(LINGER_MS)
                job?.cancelAndJoin()
                job = null
                othersJob?.cancelAndJoin()
                othersJob = null
                stopJob = null
                closeProxies()
            }
        }
    }

    /** Called after the user grants the Bluetooth permission, to retry right away. */
    fun permissionChanged() {
        if (users > 0) {
            job?.cancel()
            commands = Channel(Channel.UNLIMITED)
            job = scope.launch { run() }
        }
    }

    fun write(value: SettingValue) {
        if (_state.value.link !is Link.Connected) return
        // Optimistic: the change stream doesn't always echo our own writes.
        _state.update { it.copy(settings = it.settings.apply(value)) }
        commands.trySend(value)
    }

    private fun hasPermission() =
        appContext.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED

    private fun setLink(link: Link) = _state.update {
        if (link is Link.Connected) it.copy(link = link) else BudsState(link = link)
    }

    private suspend fun run() {
        while (true) {
            val error = try {
                session()
                null
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "buds session ended", e)
                e.message ?: e.javaClass.simpleName
            }
            if (_state.value.link is Link.Connected || _state.value.link is Link.Connecting) {
                setLink(Link.Disconnected(error))
            }
            delay(RETRY_MS)
        }
    }

    /** One attempt: wait for the buds, connect, and serve until something fails. */
    private suspend fun session() {
        if (!hasPermission()) {
            setLink(Link.NoPermission)
            return
        }
        val adapter = appContext.getSystemService(BluetoothManager::class.java)?.adapter
        if (adapter == null || !adapter.isEnabled) {
            setLink(Link.BluetoothOff)
            return
        }
        val device = findConnectedBuds(adapter)
        if (device == null) {
            if (_state.value.link !is Link.Disconnected) setLink(Link.Searching)
            return
        }
        val name = device.alias ?: device.name ?: "Pixel Buds"
        setLink(Link.Connecting(name))

        val socket = withContext(Dispatchers.IO) {
            device.createRfcommSocketToServiceRecord(MAESTRO_UUID).also { it.connect() }
        }
        try {
            serve(socket, name, device.address)
        } finally {
            withContext(Dispatchers.IO) { runCatching { socket.close() } }
        }
    }

    private suspend fun serve(socket: BluetoothSocket, name: String, address: String) = coroutineScope {
        val client = MaestroClient(socket.inputStream, socket.outputStream)
        val reader = client.start(this)
        try {
            val channel = client.resolveChannel()
            val svc = MaestroService(client, channel)
            Log.i(TAG, "maestro connected to $name on channel $channel")
            setLink(Link.Connected(name, address))

            var settings = BudsSettings()
            for (id in SettingValue.READABLE) {
                runCatching { svc.readSetting(id) }
                    .onSuccess { v -> if (v != null) settings = settings.apply(v) }
                    .onFailure { Log.d(TAG, "reading setting $id failed", it) }
            }
            _state.update { it.copy(settings = settings) }

            launch { svc.battery().collect { b -> _state.update { it.copy(battery = b) } } }
            launch { watchLeAudio(address) }
            launch {
                svc.settingsChanges().collect { v -> _state.update { it.copy(settings = it.settings.apply(v)) } }
            }
            while (true) {
                select {
                    commands.onReceive { svc.writeSetting(it) }
                    client.closed.onAwait { throw it }
                }
            }
        } finally {
            reader.cancel()
        }
    }

    /**
     * Android has no event for "this device switched to LE Audio" that covers
     * every case, so check the LE Audio profile every few seconds while connected.
     */
    private suspend fun watchLeAudio(address: String) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        val adapter = appContext.getSystemService(BluetoothManager::class.java)?.adapter ?: return
        while (true) {
            val proxy = proxies[BluetoothProfile.LE_AUDIO]
                ?: getProxy(adapter, BluetoothProfile.LE_AUDIO)?.also { proxies[BluetoothProfile.LE_AUDIO] = it }
            val on = proxy?.connectedDevices?.any { it.address == address }
            if (on != null) _state.update { it.copy(leAudio = on) }
            delay(LE_AUDIO_POLL_MS)
        }
    }

    /** Polls for other connected earbuds and the battery level Android has for them. */
    private suspend fun watchOthers() {
        while (true) {
            val adapter = appContext.getSystemService(BluetoothManager::class.java)?.adapter
            _others.value = if (hasPermission() && adapter != null && adapter.isEnabled) {
                val connected = connectedAudioDevices(adapter)
                adapter.bondedDevices
                    .filter { dev ->
                        dev.address in connected &&
                            dev.uuids?.none { it.uuid == MAESTRO_UUID } != false &&
                            dev.bluetoothClass?.deviceClass in EARBUD_CLASSES
                    }
                    .map { OtherBuds(it.alias ?: it.name ?: it.address, it.address, batteryLevel(it)) }
                    .sortedBy { it.name }
            } else {
                emptyList()
            }
            delay(OTHERS_POLL_MS)
        }
    }

    /**
     * The battery level Android got from the headset (HFP battery reports).
     * The getter is hidden from the SDK, so it's read by reflection; null if
     * unknown or not reachable.
     */
    private fun batteryLevel(dev: BluetoothDevice): Int? = try {
        (dev.javaClass.getMethod("getBatteryLevel").invoke(dev) as Int).takeIf { it in 0..100 }
    } catch (e: Exception) {
        null
    }

    /** Bonded buds that advertise Maestro and are connected for audio (classic or LE). */
    private suspend fun findConnectedBuds(adapter: BluetoothAdapter): BluetoothDevice? {
        val connected = connectedAudioDevices(adapter)
        return adapter.bondedDevices.firstOrNull { dev ->
            dev.address in connected && dev.uuids?.any { it.uuid == MAESTRO_UUID } == true
        }
    }

    private suspend fun connectedAudioDevices(adapter: BluetoothAdapter): Set<String> {
        val result = mutableSetOf<String>()
        val profiles = buildList {
            add(BluetoothProfile.A2DP)
            add(BluetoothProfile.HEADSET)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) add(BluetoothProfile.LE_AUDIO)
        }
        for (profile in profiles) {
            val proxy = proxies[profile] ?: getProxy(adapter, profile)?.also { proxies[profile] = it } ?: continue
            proxy.connectedDevices.mapTo(result) { it.address }
        }
        return result
    }

    private suspend fun getProxy(adapter: BluetoothAdapter, profile: Int): BluetoothProfile? {
        val ready = CompletableDeferred<BluetoothProfile?>()
        val ok = adapter.getProfileProxy(appContext, object : BluetoothProfile.ServiceListener {
            override fun onServiceConnected(p: Int, proxy: BluetoothProfile) { ready.complete(proxy) }
            override fun onServiceDisconnected(p: Int) { proxies.remove(p) }
        }, profile)
        if (!ok) return null
        return withTimeoutOrNull(3_000) { ready.await() }
    }

    private fun closeProxies() {
        val adapter = appContext.getSystemService(BluetoothManager::class.java)?.adapter ?: return
        for ((profile, proxy) in proxies) adapter.closeProfileProxy(profile, proxy)
        proxies.clear()
    }
}
