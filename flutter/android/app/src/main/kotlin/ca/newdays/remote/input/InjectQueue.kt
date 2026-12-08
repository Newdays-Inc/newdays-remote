// NEWDAYS: the injection queue of InjectInputSink, with drag moves coalesced (wave 5.5 device test). Pure Kotlin,
// unit-tested on the JVM (InjectQueueTest).
//
// A fast drag sends a move every millisecond or so; with the first, synchronous injection (about a frame per event)
// a 0.2 s drag took over 4 s to arrive. Injection is asynchronous now, but a stale position is still worth nothing:
// only the newest position of a run of moves matters, so a move replaces the move queued directly before it. Nothing
// else is ever dropped or reordered: a down, an up, a long press, a swipe, a key or any other work ends the run, so
// moves are never merged across it.
// Licence: AGPL-3.0, as the rest of this repository (newdays/MODIFICATIONS.md).
package ca.newdays.remote.input

/** One queued piece of injection work. */
sealed class Pending {
    /** A pointer operation from [PointerMapper]. */
    data class Op(val op: InjectOp) : Pending()

    /** Any other work, run in order (keys, the self-test, releasing held keys). Never coalesced. */
    class Task(val work: () -> Unit) : Pending()

    val isMove: Boolean
        get() = this is Op && op is InjectOp.Touch && op.phase == InjectOp.Phase.MOVE
}

/** FIFO of [Pending] work. Not thread-safe: InjectInputSink guards it with its lock. */
class InjectQueue {
    private val items = ArrayDeque<Pending>()

    val size: Int
        get() = items.size

    /** Queue [item]; a move replaces a move queued directly before it (same gesture, nothing in between). */
    fun add(item: Pending) {
        if (item.isMove && items.lastOrNull()?.isMove == true) items.removeLast()
        items.addLast(item)
    }

    /** The oldest item, or null when empty. */
    fun poll(): Pending? = items.removeFirstOrNull()
}
