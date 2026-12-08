// NEWDAYS: state of the native in-session chat window (pos flavor, spec PHASE5 s14.5, fallback A).
// Pure Kotlin, unit-tested on the JVM. Not thread-safe: the caller confines it to the main thread.
// Licence: AGPL-3.0, as the rest of this repository (newdays/MODIFICATIONS.md).
package ca.newdays.remote.chat

/**
 * Tracks the authorized support sessions and the messages of the current chat.
 *
 * Rules (s14.5): only upstream's in-session chat; shown only while an authorized session exists; closed and cleared
 * when the last session ends; no history after the session.
 */
class ChatState(private val maxMessages: Int = DEFAULT_MAX_MESSAGES) {
    data class Message(val fromSupporter: Boolean, val text: String)

    // Authorized remote-control sessions (not file transfer), oldest first.
    private val sessions = LinkedHashSet<Int>()
    private val messageList = ArrayList<Message>()

    /** The session the merchant's replies go to: the last one that wrote, else the newest session. */
    var replyTarget: Int? = null
        private set

    val messages: List<Message> get() = messageList.toList()

    val hasSession: Boolean get() = sessions.isNotEmpty()

    fun onAuthorized(connId: Int, isFileTransfer: Boolean) {
        if (!isFileTransfer) sessions.add(connId)
    }

    /** A message from the supporter. Returns true when the chat window should be shown. */
    fun onIncoming(connId: Int, text: String): Boolean {
        if (connId !in sessions || text.isBlank()) return false
        add(Message(fromSupporter = true, text = text))
        replyTarget = connId
        return true
    }

    /**
     * The merchant sends [text]. Returns the session id to send it to, or null when there is nothing to send
     * (blank text or no session). The message is added to the list only when it will be sent.
     */
    fun onReply(text: String): Int? {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return null
        val target = replyTarget?.takeIf { it in sessions } ?: sessions.lastOrNull() ?: return null
        add(Message(fromSupporter = false, text = trimmed))
        return target
    }

    /** A session ended. Returns true when it was the last one: the window must close and the chat is cleared. */
    /** Forget every session and message (the service is going away). */
    fun clear() {
        sessions.clear()
        messageList.clear()
        replyTarget = null
    }

    fun onRemoved(connId: Int): Boolean {
        sessions.remove(connId)
        if (replyTarget == connId) replyTarget = null
        if (sessions.isNotEmpty()) return false
        messageList.clear()
        replyTarget = null
        return true
    }

    private fun add(message: Message) {
        messageList.add(message)
        while (messageList.size > maxMessages) messageList.removeAt(0)
    }

    companion object {
        const val DEFAULT_MAX_MESSAGES = 200
    }
}
