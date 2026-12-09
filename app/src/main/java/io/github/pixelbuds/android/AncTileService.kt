package io.github.pixelbuds.android

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.Intent
import android.graphics.drawable.Icon
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import io.github.pixelbuds.android.maestro.AncState
import io.github.pixelbuds.android.maestro.SettingValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Quick Settings tile: shows the noise-control mode and battery, and tapping
 * it steps to the next mode (the phone's take on middle-clicking the panel icon).
 */
class AncTileService : TileService() {
    private var scope: CoroutineScope? = null

    override fun onStartListening() {
        BudsManager.init(this)
        BudsManager.acquire()
        scope = MainScope().also { s ->
            s.launch { BudsManager.state.collect { render(it) } }
        }
    }

    override fun onStopListening() {
        scope?.cancel()
        scope = null
        BudsManager.release()
    }

    // The Intent overload is the only one on Android 12–13; newer versions use the PendingIntent one.
    @SuppressLint("StartActivityAndCollapseDeprecated")
    override fun onClick() {
        val state = BudsManager.state.value
        if (state.link !is Link.Connected) {
            // Nothing to switch yet: open the app so the user sees why.
            val intent = Intent(this, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                startActivityAndCollapse(
                    PendingIntent.getActivity(this, 0, intent, PendingIntent.FLAG_IMMUTABLE)
                )
            } else {
                @Suppress("DEPRECATION")
                startActivityAndCollapse(intent)
            }
            return
        }
        val next = nextAncMode(state.settings.anc, state.settings.ancLoop)
        BudsManager.write(SettingValue.CurrentAnc(next))
        // Keep the connection up long enough for the write to go out.
        BudsManager.acquire()
        MainScope().launch {
            delay(2_000)
            BudsManager.release()
        }
    }

    private fun render(state: BudsState) {
        val tile = qsTile ?: return
        tile.label = getString(R.string.tile_label)
        when (val link = state.link) {
            is Link.Connected -> {
                val mode = state.settings.anc
                tile.state = if (mode == null || mode == AncState.Off) Tile.STATE_INACTIVE else Tile.STATE_ACTIVE
                val battery = state.battery?.let { b ->
                    " · L ${b.left.level?.let { "$it%" } ?: "—"} R ${b.right.level?.let { "$it%" } ?: "—"}"
                } ?: ""
                tile.subtitle = (mode?.let { getString(ancLabel(it)) } ?: link.name) + battery
                tile.icon = Icon.createWithResource(this, ancIcon(mode))
            }
            else -> {
                tile.state = Tile.STATE_UNAVAILABLE
                tile.subtitle = getString(R.string.not_connected)
                tile.icon = Icon.createWithResource(this, R.drawable.ic_headphones)
            }
        }
        tile.updateTile()
    }
}

fun ancLabel(mode: AncState) = when (mode) {
    AncState.Active -> R.string.anc_active
    AncState.Adaptive -> R.string.anc_adaptive
    AncState.Aware -> R.string.anc_aware
    AncState.Off -> R.string.anc_off
}

fun ancIcon(mode: AncState?) = when (mode) {
    AncState.Active -> R.drawable.ic_anc
    AncState.Adaptive -> R.drawable.ic_adaptive
    AncState.Aware -> R.drawable.ic_aware
    AncState.Off, null -> R.drawable.ic_headphones
}
