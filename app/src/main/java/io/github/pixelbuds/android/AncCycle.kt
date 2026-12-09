package io.github.pixelbuds.android

import io.github.pixelbuds.android.maestro.AncGestureLoop
import io.github.pixelbuds.android.maestro.AncState

/** Order used by the app and the Quick Settings tile. */
val ANC_ORDER = listOf(AncState.Active, AncState.Adaptive, AncState.Aware, AncState.Off)

/**
 * The noise-control mode the Quick Settings tile switches to: the next mode
 * after [current] among those in the buds' touch-and-hold cycle ([loop]), so
 * tapping the tile matches long-pressing a bud. Falls back to all modes when
 * the cycle isn't known or has fewer than two entries.
 */
fun nextAncMode(current: AncState?, loop: AncGestureLoop?): AncState {
    val modes = ANC_ORDER.filter { loop?.includes(it) ?: true }.takeIf { it.size >= 2 } ?: ANC_ORDER
    val i = modes.indexOf(current)
    return modes[(i + 1) % modes.size]
}
