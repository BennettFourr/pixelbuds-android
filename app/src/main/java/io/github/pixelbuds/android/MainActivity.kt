package io.github.pixelbuds.android

import android.Manifest
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.pixelbuds.android.audio.AudioModeController
import io.github.pixelbuds.android.maestro.SettingValue
import io.github.pixelbuds.android.ui.BudsActions
import io.github.pixelbuds.android.ui.BudsScreen
import io.github.pixelbuds.android.ui.BudsTheme

class MainActivity : ComponentActivity() {
    private val requestPermissions =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
            BudsManager.permissionChanged()
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        BudsManager.init(this)
        AudioModeController.watch(applicationContext)

        val actions = BudsActions(
            setAnc = { BudsManager.write(SettingValue.CurrentAnc(it)) },
            write = BudsManager::write,
            setAudioMode = { mode ->
                val address = (BudsManager.state.value.link as? Link.Connected)?.address
                AudioModeController.set(this, mode, address)
            },
            grantPermission = ::askPermissions,
            openBluetoothSettings = { startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS)) },
        )

        setContent {
            BudsTheme {
                val state by BudsManager.state.collectAsStateWithLifecycle()
                val audioMode by AudioModeController.mode.collectAsStateWithLifecycle()
                BudsScreen(state, audioMode, actions)
            }
        }

        if (savedInstanceState == null) askPermissions()
    }

    override fun onStart() {
        super.onStart()
        BudsManager.acquire()
        AudioModeController.refresh(this)
    }

    override fun onStop() {
        BudsManager.release()
        super.onStop()
    }

    private fun askPermissions() {
        val wanted = buildList {
            add(Manifest.permission.BLUETOOTH_CONNECT)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) add(Manifest.permission.POST_NOTIFICATIONS)
        }.filter { checkSelfPermission(it) != android.content.pm.PackageManager.PERMISSION_GRANTED }
        if (wanted.isNotEmpty()) requestPermissions.launch(wanted.toTypedArray())
    }
}
