package io.github.pixelbuds.android.ui

import androidx.annotation.StringRes
import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoMode
import androidx.compose.material.icons.rounded.Bluetooth
import androidx.compose.material.icons.rounded.BluetoothAudio
import androidx.compose.material.icons.rounded.BluetoothDisabled
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Devices
import androidx.compose.material.icons.rounded.Headphones
import androidx.compose.material.icons.rounded.Headset
import androidx.compose.material.icons.rounded.Hearing
import androidx.compose.material.icons.rounded.NoiseAware
import androidx.compose.material.icons.rounded.NoiseControlOff
import androidx.compose.material.icons.rounded.RecordVoiceOver
import androidx.compose.material.icons.rounded.Sensors
import androidx.compose.material.icons.rounded.TouchApp
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonGroupDefaults
import androidx.compose.material3.CircularWavyProgressIndicator
import androidx.compose.material3.ContainedLoadingIndicator
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.LargeFlexibleTopAppBar
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.ToggleButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.pixelbuds.android.ANC_ORDER
import io.github.pixelbuds.android.BudsSettings
import io.github.pixelbuds.android.BudsState
import io.github.pixelbuds.android.Link
import io.github.pixelbuds.android.OtherBuds
import io.github.pixelbuds.android.R
import io.github.pixelbuds.android.ancLabel
import io.github.pixelbuds.android.maestro.AncState
import io.github.pixelbuds.android.maestro.Battery
import io.github.pixelbuds.android.maestro.BatteryCell
import io.github.pixelbuds.android.maestro.SettingValue

class BudsActions(
    val setAnc: (AncState) -> Unit,
    val write: (SettingValue) -> Unit,
    val openBudsSettings: () -> Unit,
    val grantPermission: () -> Unit,
    val openBluetoothSettings: () -> Unit,
)

/** One pair of earbuds the app can show: the Pixel Buds (full controls) or other buds (battery only). */
private sealed interface Device {
    val key: String
    val name: String

    data class Pixel(override val name: String) : Device {
        override val key get() = PIXEL_KEY
    }

    data class Other(val buds: OtherBuds) : Device {
        override val key get() = buds.address
        override val name get() = buds.name
    }
}

private const val PIXEL_KEY = "pixel"

@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun BudsScreen(
    state: BudsState,
    others: List<OtherBuds>,
    selected: String?,
    onSelectDevice: (String) -> Unit,
    actions: BudsActions,
) {
    val scroll = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    val link = state.link
    val devices = buildList {
        when (link) {
            is Link.Connected -> add(Device.Pixel(link.name))
            is Link.Connecting -> add(Device.Pixel(link.name))
            else -> {}
        }
        others.forEach { add(Device.Other(it)) }
    }
    val current = devices.firstOrNull { it.key == selected } ?: devices.firstOrNull()

    Scaffold(
        modifier = Modifier.nestedScroll(scroll.nestedScrollConnection),
        topBar = {
            LargeFlexibleTopAppBar(
                title = { Text(current?.name ?: stringResource(R.string.app_name)) },
                subtitle = {
                    Text(
                        stringResource(
                            if (current is Device.Other) R.string.status_connected else statusText(link)
                        )
                    )
                },
                scrollBehavior = scroll,
            )
        },
    ) { padding ->
        val inner = PaddingValues(bottom = padding.calculateBottomPadding())
        Column(Modifier.fillMaxSize().padding(top = padding.calculateTopPadding())) {
            if (devices.size >= 2 && current != null) {
                DevicePicker(devices, current, onSelectDevice)
            }
            AnimatedContent(
                targetState = current?.key to (link is Link.Connected),
                modifier = Modifier.fillMaxSize(),
                label = "device",
            ) { (key, connected) ->
                val device = devices.firstOrNull { it.key == key }
                when {
                    device is Device.Other -> OtherControls(device.buds, actions, inner)
                    device is Device.Pixel && connected -> Controls(state, actions, inner)
                    else -> Status(link, actions, inner)
                }
            }
        }
    }
}

/** M3 Expressive connected toggle group that switches between connected earbuds. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun DevicePicker(devices: List<Device>, current: Device, onSelect: (String) -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween),
    ) {
        devices.forEachIndexed { i, device ->
            ToggleButton(
                checked = device.key == current.key,
                onCheckedChange = { onSelect(device.key) },
                shapes = when (i) {
                    0 -> ButtonGroupDefaults.connectedLeadingButtonShapes()
                    devices.lastIndex -> ButtonGroupDefaults.connectedTrailingButtonShapes()
                    else -> ButtonGroupDefaults.connectedMiddleButtonShapes()
                },
                modifier = Modifier.weight(1f).semantics { role = Role.RadioButton },
            ) {
                Icon(
                    if (device is Device.Pixel) Icons.Rounded.Headphones else Icons.Rounded.Headset,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(Modifier.size(6.dp))
                Text(device.name, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

/** Buds without a known control protocol: Android's battery reading and a way to their settings. */
@Composable
private fun OtherControls(buds: OtherBuds, actions: BudsActions, padding: PaddingValues) {
    LazyColumn(
        contentPadding = PaddingValues(
            start = 16.dp,
            end = 16.dp,
            top = 8.dp,
            bottom = padding.calculateBottomPadding() + 24.dp,
        ),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item("battery") {
            Row { BatteryTile(R.string.both_earbuds, BatteryCell(buds.battery, false), Modifier.weight(1f)) }
        }
        item("info") {
            Surface(
                shape = RoundedCornerShape(28.dp),
                color = MaterialTheme.colorScheme.surfaceContainer,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(Modifier.padding(20.dp)) {
                    Text(stringResource(R.string.other_title), style = MaterialTheme.typography.titleLarge)
                    Spacer(Modifier.height(8.dp))
                    Text(
                        stringResource(R.string.other_body, buds.name),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(16.dp))
                    FilledTonalButton(onClick = actions.openBluetoothSettings) {
                        Text(stringResource(R.string.bluetooth_settings))
                    }
                }
            }
        }
    }
}

@StringRes
private fun statusText(link: Link) = when (link) {
    Link.NoPermission -> R.string.status_permission
    Link.BluetoothOff -> R.string.status_bt_off
    Link.Searching -> R.string.status_searching
    is Link.Connecting -> R.string.status_connecting
    is Link.Connected -> R.string.status_connected
    is Link.Disconnected -> R.string.status_retrying
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun Status(link: Link, actions: BudsActions, padding: PaddingValues) {
    Column(
        modifier = Modifier.fillMaxSize().padding(padding).padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        when (link) {
            Link.NoPermission, Link.BluetoothOff -> {
                val icon = if (link == Link.BluetoothOff) Icons.Rounded.BluetoothDisabled else Icons.Rounded.Bluetooth
                ShapedIcon(icon, MaterialShapes.Cookie9Sided.toShape())
            }
            else -> ContainedLoadingIndicator(modifier = Modifier.size(96.dp))
        }
        Spacer(Modifier.height(24.dp))
        val (title, body) = when (link) {
            Link.NoPermission -> R.string.permission_title to R.string.permission_body
            Link.BluetoothOff -> R.string.bt_off_title to R.string.bt_off_body
            is Link.Connecting -> R.string.connecting_title to R.string.connecting_body
            is Link.Disconnected -> R.string.retry_title to R.string.retry_body
            else -> R.string.searching_title to R.string.searching_body
        }
        Text(stringResource(title), style = MaterialTheme.typography.headlineSmall, textAlign = TextAlign.Center)
        Spacer(Modifier.height(8.dp))
        Text(
            stringResource(body),
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        if (link is Link.Disconnected && link.error != null) {
            Spacer(Modifier.height(8.dp))
            Text(
                link.error,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
        }
        Spacer(Modifier.height(24.dp))
        if (link == Link.NoPermission) {
            Button(onClick = actions.grantPermission) { Text(stringResource(R.string.grant_permission)) }
        } else {
            FilledTonalButton(onClick = actions.openBluetoothSettings) {
                Text(stringResource(R.string.bluetooth_settings))
            }
        }
    }
}

@Composable
private fun ShapedIcon(icon: ImageVector, shape: androidx.compose.ui.graphics.Shape) {
    Box(
        modifier = Modifier
            .size(112.dp)
            .clip(shape)
            .background(MaterialTheme.colorScheme.primaryContainer),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            icon,
            contentDescription = null,
            modifier = Modifier.size(48.dp),
            tint = MaterialTheme.colorScheme.onPrimaryContainer,
        )
    }
}

@Composable
private fun Controls(state: BudsState, actions: BudsActions, padding: PaddingValues) {
    LazyColumn(
        contentPadding = PaddingValues(
            start = 16.dp,
            end = 16.dp,
            top = padding.calculateTopPadding() + 8.dp,
            bottom = padding.calculateBottomPadding() + 24.dp,
        ),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        state.battery?.let { b -> item("battery") { BatteryRow(b) } }
        item("anc") { NoiseControl(state.settings.anc, actions.setAnc) }
        state.leAudio?.let { on -> item("le-audio") { LeAudioRow(on, actions.openBudsSettings) } }
        item("settings-title") { SectionTitle(R.string.section_settings) }
        item("settings") { SettingsGroup(state.settings, actions.write) }
    }
}

@Composable
private fun SectionTitle(@StringRes text: Int) {
    Text(
        stringResource(text),
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(start = 8.dp, top = 8.dp, bottom = 4.dp),
    )
}

@Composable
private fun BatteryRow(b: Battery) {
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        BatteryTile(R.string.left, b.left, Modifier.weight(1f))
        BatteryTile(R.string.right, b.right, Modifier.weight(1f))
        BatteryTile(R.string.case_label, b.case, Modifier.weight(1f))
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun BatteryTile(@StringRes label: Int, cell: BatteryCell, modifier: Modifier) {
    val name = stringResource(label)
    val description = when {
        cell.level == null -> stringResource(R.string.battery_unknown, name)
        cell.charging -> stringResource(R.string.battery_charging, name, cell.level)
        else -> stringResource(R.string.battery_level, name, cell.level)
    }
    ElevatedCard(
        modifier = modifier.semantics(mergeDescendants = true) { contentDescription = description },
        shape = RoundedCornerShape(28.dp),
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(vertical = 16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Box(modifier = Modifier.size(72.dp), contentAlignment = Alignment.Center) {
                CircularWavyProgressIndicator(
                    progress = { (cell.level ?: 0) / 100f },
                    modifier = Modifier.fillMaxSize(),
                )
                Text(
                    cell.level?.let { "$it%" } ?: "—",
                    style = MaterialTheme.typography.titleMedium,
                )
            }
            Spacer(Modifier.height(8.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (cell.charging) {
                    Icon(
                        Icons.Rounded.Bolt,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                        tint = MaterialTheme.colorScheme.primary,
                    )
                }
                Text(name, style = MaterialTheme.typography.labelLarge)
            }
        }
    }
}

private fun ancIcon(mode: AncState) = when (mode) {
    AncState.Active -> Icons.Rounded.NoiseAware
    AncState.Adaptive -> Icons.Rounded.AutoMode
    AncState.Aware -> Icons.Rounded.Hearing
    AncState.Off -> Icons.Rounded.NoiseControlOff
}

@StringRes
private fun ancShortLabel(mode: AncState) = when (mode) {
    AncState.Active -> R.string.anc_active_short
    AncState.Adaptive -> R.string.anc_adaptive
    AncState.Aware -> R.string.anc_aware_short
    AncState.Off -> R.string.anc_off
}

@StringRes
private fun ancDescription(mode: AncState?) = when (mode) {
    AncState.Active -> R.string.anc_active_desc
    AncState.Adaptive -> R.string.anc_adaptive_desc
    AncState.Aware -> R.string.anc_aware_desc
    AncState.Off -> R.string.anc_off_desc
    null -> R.string.anc_unknown_desc
}

@Composable
private fun NoiseControl(current: AncState?, onSelect: (AncState) -> Unit) {
    ControlCard(
        title = R.string.section_anc,
        subtitle = current?.let { ancLabel(it) },
        description = ancDescription(current),
    ) {
        ConnectedToggleRow(
            options = ANC_ORDER,
            selected = current,
            icon = ::ancIcon,
            label = ::ancShortLabel,
            onSelect = onSelect,
        )
    }
}

/**
 * LE Audio on/off for the buds. Android only lets the system Settings app
 * change it, so the switch shows the real state and tapping the row opens
 * the buds' Bluetooth settings.
 */
@Composable
private fun LeAudioRow(on: Boolean, openSettings: () -> Unit) {
    Surface(
        onClick = openSettings,
        shape = RoundedCornerShape(28.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
        modifier = Modifier.fillMaxWidth(),
    ) {
        ListItem(
            leadingContent = { Icon(Icons.Rounded.BluetoothAudio, contentDescription = null) },
            supportingContent = {
                Text(stringResource(if (on) R.string.le_audio_on else R.string.le_audio_off))
            },
            trailingContent = {
                Switch(
                    checked = on,
                    onCheckedChange = null,
                    thumbContent = if (on) {
                        { Icon(Icons.Rounded.Check, null, Modifier.size(SwitchDefaults.IconSize)) }
                    } else {
                        null
                    },
                )
            },
            colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
        ) {
            Text(stringResource(R.string.le_audio))
        }
    }
}

@Composable
private fun ControlCard(
    @StringRes title: Int,
    @StringRes subtitle: Int?,
    @StringRes description: Int,
    content: @Composable () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(28.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(20.dp)) {
            Row(verticalAlignment = Alignment.Bottom) {
                Text(
                    stringResource(title),
                    style = MaterialTheme.typography.titleLarge,
                    modifier = Modifier.weight(1f),
                )
                AnimatedContent(targetState = subtitle, label = "subtitle") { s ->
                    if (s != null) {
                        Text(
                            stringResource(s),
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                }
            }
            Spacer(Modifier.height(16.dp))
            content()
            Spacer(Modifier.height(12.dp))
            AnimatedContent(targetState = description, label = "description") { d ->
                Text(
                    stringResource(d),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

/** An M3 Expressive connected button group: one selectable toggle per option. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun <T> ConnectedToggleRow(
    options: List<T>,
    selected: T?,
    icon: (T) -> ImageVector,
    label: (T) -> Int,
    onSelect: (T) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween),
    ) {
        options.forEachIndexed { i, option ->
            ToggleButton(
                checked = option == selected,
                onCheckedChange = { onSelect(option) },
                shapes = when (i) {
                    0 -> ButtonGroupDefaults.connectedLeadingButtonShapes()
                    options.lastIndex -> ButtonGroupDefaults.connectedTrailingButtonShapes()
                    else -> ButtonGroupDefaults.connectedMiddleButtonShapes()
                },
                contentPadding = PaddingValues(horizontal = 4.dp, vertical = 12.dp),
                modifier = Modifier.weight(1f).semantics { role = Role.RadioButton },
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Icon(icon(option), contentDescription = null)
                    Spacer(Modifier.height(4.dp))
                    Text(
                        stringResource(label(option)),
                        style = MaterialTheme.typography.labelMedium,
                        maxLines = 1,
                    )
                }
            }
        }
    }
}

private data class Toggle(
    @StringRes val title: Int,
    @StringRes val summary: Int,
    val icon: ImageVector,
    val value: Boolean?,
    val make: (Boolean) -> SettingValue,
)

/** Expressive grouped list: rounded outer corners, tight inner corners, small gaps. */
@Composable
private fun SettingsGroup(s: BudsSettings, write: (SettingValue) -> Unit) {
    val toggles = listOf(
        Toggle(R.string.in_ear, R.string.in_ear_desc, Icons.Rounded.Sensors, s.inEarDetection, SettingValue::InEarDetection),
        Toggle(
            R.string.conversation, R.string.conversation_desc, Icons.Rounded.RecordVoiceOver,
            s.conversationDetection, SettingValue::ConversationDetection,
        ),
        Toggle(R.string.multipoint, R.string.multipoint_desc, Icons.Rounded.Devices, s.multipoint, SettingValue::Multipoint),
        Toggle(R.string.touch, R.string.touch_desc, Icons.Rounded.TouchApp, s.touchControls, SettingValue::TouchControls),
    ).filter { it.value != null }

    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        toggles.forEachIndexed { i, t ->
            val big = 24.dp
            val small = 6.dp
            val shape = RoundedCornerShape(
                topStart = if (i == 0) big else small,
                topEnd = if (i == 0) big else small,
                bottomStart = if (i == toggles.lastIndex) big else small,
                bottomEnd = if (i == toggles.lastIndex) big else small,
            )
            val on = t.value == true
            Surface(
                checked = on,
                onCheckedChange = { write(t.make(it)) },
                shape = shape,
                color = MaterialTheme.colorScheme.surfaceContainer,
                modifier = Modifier.fillMaxWidth(),
            ) {
                ListItem(
                    supportingContent = { Text(stringResource(t.summary)) },
                    leadingContent = { Icon(t.icon, contentDescription = null) },
                    trailingContent = {
                        Switch(
                            checked = on,
                            onCheckedChange = null,
                            thumbContent = if (on) {
                                { Icon(Icons.Rounded.Check, null, Modifier.size(SwitchDefaults.IconSize)) }
                            } else {
                                null
                            },
                        )
                    },
                    colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
                ) {
                    Text(stringResource(t.title))
                }
            }
        }
    }
}
