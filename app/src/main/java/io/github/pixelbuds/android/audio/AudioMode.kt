package io.github.pixelbuds.android.audio

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.IBinder
import android.util.Log
import io.github.pixelbuds.android.MainActivity
import io.github.pixelbuds.android.R
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class AudioMode {
    /** A2DP: high-quality playback, the buds' mic is not in use. */
    HighQuality,
    /** HFP/SCO: the buds' mic is on, audio both ways drops to call quality. */
    Headset,
}

/**
 * Switches the buds between A2DP and headset (SCO) mode.
 *
 * Android has no public API to choose a Bluetooth profile, so headset mode
 * is done the way call apps do it: [HeadsetModeService] puts audio in
 * communication mode and selects the buds' SCO device. Stopping the service
 * hands audio back to A2DP.
 */
object AudioModeController {
    private const val TAG = "AudioMode"

    private val _mode = MutableStateFlow(AudioMode.HighQuality)
    val mode: StateFlow<AudioMode> = _mode.asStateFlow()

    private var listener: AudioManager.OnCommunicationDeviceChangedListener? = null

    /** Starts tracking the system's communication device so the UI stays in sync. */
    fun watch(context: Context) {
        if (listener != null) return
        val am = context.getSystemService(AudioManager::class.java)
        val l = AudioManager.OnCommunicationDeviceChangedListener { refresh(context) }
        am.addOnCommunicationDeviceChangedListener(context.mainExecutor, l)
        listener = l
        refresh(context)
    }

    fun refresh(context: Context) {
        val am = context.getSystemService(AudioManager::class.java)
        _mode.value = if (am.communicationDevice?.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO) {
            AudioMode.Headset
        } else {
            AudioMode.HighQuality
        }
    }

    fun set(context: Context, mode: AudioMode, budsAddress: String?) {
        val intent = Intent(context, HeadsetModeService::class.java)
        when (mode) {
            AudioMode.Headset -> {
                intent.putExtra(HeadsetModeService.EXTRA_ADDRESS, budsAddress)
                context.startForegroundService(intent)
            }
            AudioMode.HighQuality -> context.stopService(intent)
        }
        _mode.value = mode
    }

    internal fun enterHeadset(context: Context, address: String?): Boolean {
        val am = context.getSystemService(AudioManager::class.java)
        val sco = am.availableCommunicationDevices.filter { it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO }
        val device = sco.firstOrNull { address != null && it.address.equals(address, ignoreCase = true) }
            ?: sco.firstOrNull()
        if (device == null) {
            Log.w(TAG, "no Bluetooth SCO device available")
            return false
        }
        am.mode = AudioManager.MODE_IN_COMMUNICATION
        val ok = am.setCommunicationDevice(device)
        if (!ok) am.mode = AudioManager.MODE_NORMAL
        refresh(context)
        return ok
    }

    internal fun leaveHeadset(context: Context) {
        val am = context.getSystemService(AudioManager::class.java)
        am.clearCommunicationDevice()
        am.mode = AudioManager.MODE_NORMAL
        refresh(context)
    }
}

/** Holds the buds in headset (mic) mode for as long as it runs. */
class HeadsetModeService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }
        startForeground(NOTIFICATION_ID, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
        val address = intent?.getStringExtra(EXTRA_ADDRESS)
        if (!AudioModeController.enterHeadset(this, address)) {
            stopSelf()
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        AudioModeController.leaveHeadset(this)
        super.onDestroy()
    }

    private fun notification(): Notification {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL, getString(R.string.headset_channel), NotificationManager.IMPORTANCE_LOW)
        )
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE,
        )
        val stop = PendingIntent.getService(
            this, 1, Intent(this, HeadsetModeService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE,
        )
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_headset_mic)
            .setContentTitle(getString(R.string.headset_active))
            .setContentText(getString(R.string.headset_active_text))
            .setContentIntent(open)
            .setOngoing(true)
            .addAction(
                Notification.Action.Builder(null, getString(R.string.switch_to_high_quality), stop).build()
            )
            .build()
    }

    companion object {
        const val EXTRA_ADDRESS = "address"
        private const val ACTION_STOP = "io.github.pixelbuds.android.STOP_HEADSET"
        private const val CHANNEL = "headset_mode"
        private const val NOTIFICATION_ID = 1
    }
}
