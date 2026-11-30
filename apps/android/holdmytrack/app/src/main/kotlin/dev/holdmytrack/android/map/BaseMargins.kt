package dev.holdmytrack.android.map

/**
 * MapLibre's own margins for its compass, logo and attribution, before [ChromeInsets] moves them.
 * Trap: MapLibre restores its UI settings with the moves applied, so each margin is captured once,
 * the first time it's asked for, and carried through a save rather than captured again, which would
 * move it twice on every rotation. A key missing from a save, as in one an older release made, is
 * captured afresh.
 */
class BaseMargins {
    private val values = HashMap<String, Int>()

    /** The margin under [key]: [current] the first time it's asked for, what was kept after. */
    fun of(key: String, current: Int): Int = values.getOrPut(key) { current }

    /** What to save, by key. */
    fun saved(): Map<String, Int> = values.toMap()

    /** Takes back what [saved] gave. */
    fun restore(saved: Map<String, Int>) {
        values.putAll(saved)
    }
}