package io.github.hagosalema.lazycanvas

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.remember

/**
 * Which nodes are selected, by node key.
 *
 * Keys — not indices — because indices shift when the caller inserts or reorders
 * items, and a selection that silently jumps to different nodes is worse than no
 * selection at all.
 *
 * Selection is deliberately *not* saved across process death: keys are arbitrary
 * caller objects with no guarantee of being `Parcelable`. Hoist it into your own
 * saved state if it matters to you.
 */
@Stable
public class SelectionState {
    // A map because SnapshotStateSet is newer than the runtime floor this library
    // supports; the value is unused.
    private val selected = mutableStateMapOf<Any, Unit>()

    /** Live view of the selected keys. Reading it in composition subscribes to changes. */
    public val selectedKeys: Set<Any> get() = selected.keys

    /** How many nodes are selected. */
    public val size: Int get() = selected.size

    /** True when nothing is selected. */
    public val isEmpty: Boolean get() = selected.isEmpty()

    /** Whether the node with this [key] is selected. */
    public fun isSelected(key: Any): Boolean = selected.containsKey(key)

    /** Adds [key] to the selection, leaving the rest of it alone. */
    public fun select(key: Any) {
        selected[key] = Unit
    }

    /** Removes [key] from the selection. */
    public fun deselect(key: Any) {
        selected.remove(key)
    }

    /** Selects [key] if it is not selected, deselects it if it is. */
    public fun toggle(key: Any) {
        if (selected.containsKey(key)) selected.remove(key) else selected[key] = Unit
    }

    /** Selects exactly [key], discarding any previous selection. */
    public fun selectOnly(key: Any) {
        selected.clear()
        selected[key] = Unit
    }

    /** Replaces the selection with [keys]. What a completed marquee does. */
    public fun replaceWith(keys: Collection<Any>) {
        selected.clear()
        keys.forEach { selected[it] = Unit }
    }

    /** Adds [keys] to the selection, keeping what was already selected. */
    public fun addAll(keys: Collection<Any>) {
        keys.forEach { selected[it] = Unit }
    }

    /** Deselects everything. */
    public fun clear() {
        selected.clear()
    }
}

/** Creates a [SelectionState] that survives recomposition. */
@Composable
public fun rememberSelectionState(): SelectionState = remember { SelectionState() }

/** What a one-finger drag starting on empty canvas does. */
public enum class CanvasDragMode {
    /** Moves the camera. The default, and what a canvas without selection wants. */
    Pan,

    /**
     * Draws a selection rectangle and selects the nodes it touches. Apps normally
     * bind this to a tool palette or a modifier key.
     */
    Marquee,
}
