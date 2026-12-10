package io.github.pixelbuds.android

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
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

        val actions = BudsActions(
            setAnc = { BudsManager.write(SettingValue.CurrentAnc(it)) },
            write = BudsManager::write,
            openBudsSettings = ::openBudsSettings,
            grantPermission = ::askPermissions,
            openBluetoothSettings = { startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS)) },
        )

        setContent {
            BudsTheme {
                val state by BudsManager.state.collectAsStateWithLifecycle()
                val others by BudsManager.others.collectAsStateWithLifecycle()
                var selected by rememberSaveable { mutableStateOf<String?>(null) }
                BudsScreen(state, others, selected, { selected = it }, actions)
            }
        }

        if (savedInstanceState == null) askPermissions()
    }

    override fun onStart() {
        super.onStart()
        BudsManager.acquire()
    }

    override fun onStop() {
        BudsManager.release()
        super.onStop()
    }

    /**
     * LE Audio can only be switched in system Settings. Open the buds' own
     * detail page where Settings supports it, else the Bluetooth page.
     */
    private fun openBudsSettings() {
        val address = (BudsManager.state.value.link as? Link.Connected)?.address
        if (address != null) {
            val detail = Intent("com.android.settings.BLUETOOTH_DEVICE_DETAIL_SETTINGS")
                .putExtra(":settings:show_fragment_args", Bundle().apply { putString("device_address", address) })
                .putExtra("device_address", address)
            try {
                startActivity(detail)
                return
            } catch (_: ActivityNotFoundException) {
            }
        }
        startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS))
    }

    private fun askPermissions() {
        val wanted = buildList {
            add(Manifest.permission.BLUETOOTH_CONNECT)
        }.filter { checkSelfPermission(it) != android.content.pm.PackageManager.PERMISSION_GRANTED }
        if (wanted.isNotEmpty()) requestPermissions.launch(wanted.toTypedArray())
    }
}
