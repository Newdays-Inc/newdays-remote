// NEWDAYS: the supporter overlay's session lifecycle, "show taps" and mask logging decisions (spec PHASE5 s6.2, s6.4,
// s6.5; wave 5.4). Pure Kotlin, unit-tested on the JVM (OverlayLifecycleTest). NewdaysOverlay does the Android work.
// Licence: AGPL-3.0, as the rest of this repository (newdays/MODIFICATIONS.md).
package ca.newdays.remote.overlay

/**
 * The authorized screen sessions (s6.2: the overlay is shown while at least one exists). Session starts come from
 * upstream's `add_connection` (authorized), ends from `newdays_remove_connection` (src/newdays.rs, every session end)
 * and, as a safety net, from upstream's `stop_capture` (sent when no screen session is left). File-transfer sessions
 * have no screen and are not counted (upstream's stop_capture does not count them either). Not thread-safe:
 * NewdaysOverlay guards it with its lock.
 */
class OverlaySessions {
    private val ids = HashSet<Int>()

    val active: Boolean
        get() = ids.isNotEmpty()

    /** An authorized session. True when it is the first one: show the overlay and turn show-taps on. */
    fun authorized(id: Int, isFileTransfer: Boolean): Boolean {
        if (isFileTransfer) return false
        val wasEmpty = ids.isEmpty()
        return ids.add(id) && wasEmpty
    }

    /** A session ended. True when it was the last screen session: remove the overlay, clear ink, restore show-taps. */
    fun removed(id: Int): Boolean = ids.remove(id) && ids.isEmpty()

    /** Every screen session ended (stop_capture) or the service stops. True when sessions were still counted. */
    fun allEnded(): Boolean {
        val had = ids.isNotEmpty()
        ids.clear()
        return had
    }
}

/**
 * s6.4 "show taps": at the first session set `Settings.System` `show_touches` to 1, restore the previous value at the
 * end. [read] gives the current value (null: cannot be read); [write] sets one (false: refused, e.g. a
 * SecurityException or the IllegalArgumentException Android 6+ throws for a non-public System setting). The value is
 * written only when it differs. [supported] (the debug record `showTapsControl`) is null until the first attempt.
 * Not thread-safe (main thread only).
 */
class ShowTaps(private val read: () -> Int?, private val write: (Int) -> Boolean) {
    /** Null before the first attempt; false when show_touches could not be read or set. */
    var supported: Boolean? = null
        private set

    // The value to restore at the end; null when nothing was changed (or nothing is to be restored).
    private var restore: Int? = null
    private var on = false

    /** The first session started. Returns [supported]. */
    fun sessionStart(): Boolean {
        if (on) return supported == true
        on = true
        val previous = read()
        if (previous == null) {
            supported = false
            return false
        }
        if (previous == ON) {
            supported = true // already on (e.g. set permanently by staging): nothing to restore
            return true
        }
        val ok = write(ON)
        supported = ok
        if (ok) restore = previous
        return ok
    }

    /** The last session ended: restore what was there before (only if this app changed it). */
    fun sessionEnd() {
        if (!on) return
        on = false
        val value = restore ?: return
        restore = null
        write(value)
    }

    companion object {
        /** `Settings.System.SHOW_TOUCHES` (hidden constant). */
        const val KEY = "show_touches"
        const val ON = 1
    }
}

/**
 * s6.5 step 1 / checklist row 8: the raw masks are logged so the stock clients' masks can be confirmed on the wire
 * (s2.5). Only a change of (kind, mask) is logged (a drag logs its mask once, not every move); never a position.
 * Not thread-safe: NewdaysOverlay guards it with its lock.
 */
class MaskLog {
    private var lastKind = -1
    private var lastMask = -1

    /** True when (kind, mask) differs from the last event, i.e. it should be logged. */
    fun changed(kind: Int, mask: Int): Boolean {
        if (kind == lastKind && mask == lastMask) return false
        lastKind = kind
        lastMask = mask
        return true
    }

    fun reset() {
        lastKind = -1
        lastMask = -1
    }
}
