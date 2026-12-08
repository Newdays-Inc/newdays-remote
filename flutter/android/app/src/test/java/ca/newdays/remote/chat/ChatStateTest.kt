// NEWDAYS: JVM unit tests of the chat window state (spec PHASE5 s14.5). Licence: AGPL-3.0.
package ca.newdays.remote.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatStateTest {
    @Test
    fun messageWithoutAuthorizedSessionIsNotShown() {
        val s = ChatState()
        assertFalse(s.onIncoming(1, "hello"))
        assertTrue(s.messages.isEmpty())
        assertFalse(s.hasSession)
    }

    @Test
    fun fileTransferSessionDoesNotCount() {
        val s = ChatState()
        s.onAuthorized(1, isFileTransfer = true)
        assertFalse(s.hasSession)
        assertFalse(s.onIncoming(1, "hello"))
    }

    @Test
    fun incomingMessageShowsAndSetsReplyTarget() {
        val s = ChatState()
        s.onAuthorized(7, isFileTransfer = false)
        assertTrue(s.onIncoming(7, "Hi, this is support"))
        assertEquals(listOf(ChatState.Message(true, "Hi, this is support")), s.messages)
        assertEquals(7, s.replyTarget)
    }

    @Test
    fun blankIncomingIsIgnored() {
        val s = ChatState()
        s.onAuthorized(7, false)
        assertFalse(s.onIncoming(7, "   "))
        assertTrue(s.messages.isEmpty())
    }

    @Test
    fun replyGoesToLastWriterAndIsTrimmed() {
        val s = ChatState()
        s.onAuthorized(1, false)
        s.onAuthorized(2, false)
        s.onIncoming(1, "from one")
        assertEquals(1, s.onReply("  ok  "))
        assertEquals(ChatState.Message(false, "ok"), s.messages.last())
    }

    @Test
    fun replyWithoutAnyMessageGoesToNewestSession() {
        val s = ChatState()
        s.onAuthorized(1, false)
        s.onAuthorized(2, false)
        assertEquals(2, s.onReply("hello"))
    }

    @Test
    fun blankReplyOrNoSessionSendsNothing() {
        val s = ChatState()
        assertNull(s.onReply("hello"))
        s.onAuthorized(1, false)
        assertNull(s.onReply("  "))
        assertTrue(s.messages.isEmpty())
    }

    @Test
    fun replyTargetFallsBackWhenWriterLeaves() {
        val s = ChatState()
        s.onAuthorized(1, false)
        s.onAuthorized(2, false)
        s.onIncoming(2, "x")
        assertFalse(s.onRemoved(2))
        assertNull(s.replyTarget)
        assertEquals(1, s.onReply("still there"))
    }

    @Test
    fun lastSessionEndClosesAndClears() {
        val s = ChatState()
        s.onAuthorized(1, false)
        s.onAuthorized(2, false)
        s.onIncoming(1, "a")
        assertFalse(s.onRemoved(1))
        assertEquals(1, s.messages.size)
        assertTrue(s.onRemoved(2))
        assertTrue(s.messages.isEmpty())
        assertNull(s.replyTarget)
        assertFalse(s.hasSession)
    }

    @Test
    fun removingUnknownSessionWithNoneLeftReportsEnd() {
        assertTrue(ChatState().onRemoved(99))
    }

    @Test
    fun messageListIsCapped() {
        val s = ChatState(maxMessages = 3)
        s.onAuthorized(1, false)
        for (i in 1..5) s.onIncoming(1, "m$i")
        assertEquals(listOf("m3", "m4", "m5"), s.messages.map { it.text })
    }

    @Test
    fun messagesIsASnapshot() {
        val s = ChatState()
        s.onAuthorized(1, false)
        s.onIncoming(1, "a")
        val snapshot = s.messages
        s.onIncoming(1, "b")
        assertEquals(1, snapshot.size)
    }

    @Test
    fun clearForgetsEverything() {
        val s = ChatState()
        s.onAuthorized(1, false)
        s.onIncoming(1, "a")
        s.clear()
        assertTrue(s.messages.isEmpty())
        assertFalse(s.hasSession)
        assertNull(s.replyTarget)
        assertNull(s.onReply("x"))
    }
}
