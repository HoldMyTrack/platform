package dev.holdmytrack.android.recording

/**
 * Who [RecordingService] tells about a change: each bound map adds its own listener and removes
 * only that one. A map replacing another binds before the old one stops, so a single slot the old
 * one cleared on its way out would leave the new map blind to the recording until it bound again.
 * Used on the main thread only.
 */
class RecordingListeners {
    private val listeners = LinkedHashSet<() -> Unit>()

    fun add(listener: () -> Unit) {
        listeners += listener
    }

    fun remove(listener: () -> Unit) {
        listeners -= listener
    }

    fun clear() = listeners.clear()

    /** Tells each listener, a copy taken first so one may remove itself as it's told. */
    fun tell() = listeners.toList().forEach { it() }
}
