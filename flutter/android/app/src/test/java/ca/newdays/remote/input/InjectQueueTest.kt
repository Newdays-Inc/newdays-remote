// NEWDAYS: JVM unit tests of the injection queue's move coalescing (wave 5.5 device test). Licence: AGPL-3.0.
package ca.newdays.remote.input

import android.view.KeyEvent
import ca.newdays.remote.input.InjectOp.Phase
import com.carriez.flutter_hbb.LEFT_DOWN
import com.carriez.flutter_hbb.LEFT_MOVE
import com.carriez.flutter_hbb.LEFT_UP
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

class InjectQueueTest {
    private fun op(o: InjectOp) = Pending.Op(o)
    private fun down(x: Int, y: Int) = op(InjectOp.Touch(Phase.DOWN, x, y))
    private fun move(x: Int, y: Int) = op(InjectOp.Touch(Phase.MOVE, x, y))
    private fun up(x: Int, y: Int) = op(InjectOp.Touch(Phase.UP, x, y))

    private fun InjectQueue.drain(): List<Pending> = generateSequence { poll() }.toList()

    @Test
    fun aBurstOfMovesCollapsesToTheNewest() {
        val q = InjectQueue()
        for (i in 1..200) q.add(move(i, i * 2))
        assertEquals(1, q.size)
        assertEquals(listOf(move(200, 400)), q.drain())
    }

    @Test
    fun downAndUpAreKeptAndInOrder() {
        val q = InjectQueue()
        q.add(down(1, 1))
        q.add(move(2, 2))
        q.add(move(3, 3))
        q.add(up(3, 3))
        assertEquals(listOf(down(1, 1), move(3, 3), up(3, 3)), q.drain())
    }

    @Test
    fun movesAreNeverMergedAcrossADownOrUp() {
        val q = InjectQueue()
        q.add(down(0, 0))
        q.add(move(1, 1))
        q.add(move(2, 2))
        q.add(up(2, 2))
        q.add(down(5, 5))
        q.add(move(6, 6))
        q.add(move(7, 7))
        q.add(up(7, 7))
        assertEquals(listOf(down(0, 0), move(2, 2), up(2, 2), down(5, 5), move(7, 7), up(7, 7)), q.drain())
    }

    @Test
    fun keysSwipesLongPressesAndTasksAreNeverDroppedOrReordered() {
        val q = InjectQueue()
        val task = Pending.Task {}
        val items = listOf(
            op(InjectOp.Key(KeyEvent.KEYCODE_BACK)),
            op(InjectOp.Key(KeyEvent.KEYCODE_BACK)),
            op(InjectOp.Swipe(5, 500, 410)),
            op(InjectOp.Swipe(5, 500, 410)),
            op(InjectOp.LongPress(1, 2)),
            op(InjectOp.LongPress(1, 2)),
            task,
            task,
        )
        items.forEach(q::add)
        assertEquals(items, q.drain())
    }

    @Test
    fun aKeyOrTaskBetweenMovesEndsTheRun() {
        val q = InjectQueue()
        val task = Pending.Task {}
        q.add(down(0, 0))
        q.add(move(1, 1))
        q.add(move(2, 2))
        q.add(op(InjectOp.Key(KeyEvent.KEYCODE_HOME)))
        q.add(move(3, 3))
        q.add(task)
        q.add(move(4, 4))
        q.add(move(5, 5))
        val out = q.drain()
        assertEquals(listOf(down(0, 0), move(2, 2), op(InjectOp.Key(KeyEvent.KEYCODE_HOME)), move(3, 3)), out.take(4))
        assertSame(task, out[4])
        assertEquals(listOf(move(5, 5)), out.drop(5))
    }

    @Test
    fun aMoveAlreadyTakenByTheInputThreadIsNotReplaced() {
        val q = InjectQueue()
        q.add(move(1, 1))
        assertEquals(move(1, 1), q.poll())
        q.add(move(2, 2))
        assertEquals(listOf(move(2, 2)), q.drain())
        assertNull(q.poll())
    }

    @Test
    fun aFastMouseDragFromTheDeviceTestKeepsItsEnds() {
        // The device test: buttons arrive at (0, 0), ~200 moves in between. Mapped and queued while the input thread
        // is busy, the drag injects as down, one move, up, at the right places.
        val p = PointerMapper()
        val q = InjectQueue()
        fun send(mask: Int, x: Int, y: Int) = p.mouse(mask, x, y, 1, 1919, 1079, 0L).forEach { q.add(Pending.Op(it)) }
        send(0, 400, 600)
        send(LEFT_DOWN, 0, 0)
        for (i in 1..200) send(LEFT_MOVE, 400 + i, 600 - i)
        send(LEFT_UP, 0, 0)
        assertEquals(listOf(down(400, 600), move(600, 400), up(600, 400)), q.drain())
    }
}
