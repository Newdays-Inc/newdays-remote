// NEWDAYS: JVM unit tests of the Rust -> MainService event parsing (spec PHASE5 s14.5). The JSON shapes are the ones
// src/newdays.rs builds ({"id":N,"text":"..."} and {"id":N}) and upstream's add_connection client JSON.
// Licence: AGPL-3.0.
package ca.newdays.remote

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PosEventsTest {
    @Test
    fun chatMessage() {
        assertEquals(PosEvent.Chat(3, "hello"), PosEvents.parse("newdays_chat", """{"id":3,"text":"hello"}"""))
        // Unicode and quotes survive.
        assertEquals(PosEvent.Chat(0, "café \"ok\""), PosEvents.parse("newdays_chat", """{"id":0,"text":"café \"ok\""}"""))
    }

    @Test
    fun chatWithoutTextOrIdIsDropped() {
        assertNull(PosEvents.parse("newdays_chat", """{"id":3,"text":""}"""))
        assertNull(PosEvents.parse("newdays_chat", """{"id":3}"""))
        assertNull(PosEvents.parse("newdays_chat", """{"text":"hi"}"""))
        assertNull(PosEvents.parse("newdays_chat", """{"id":-1,"text":"hi"}"""))
        // Wrong key names (e.g. "msg", "conn_id") are not accepted.
        assertNull(PosEvents.parse("newdays_chat", """{"conn_id":3,"msg":"hi"}"""))
    }

    @Test
    fun sessionEnd() {
        assertEquals(PosEvent.Removed(7), PosEvents.parse("newdays_remove_connection", """{"id":7}"""))
        assertNull(PosEvents.parse("newdays_remove_connection", """{}"""))
    }

    @Test
    fun addConnectionCountsOnlyWhenAuthorized() {
        assertEquals(
            PosEvent.Authorized(5, false),
            PosEvents.parse("add_connection", """{"id":5,"authorized":true,"is_file_transfer":false,"name":"x"}""")
        )
        assertEquals(
            PosEvent.Authorized(5, true),
            PosEvents.parse("add_connection", """{"id":5,"authorized":true,"is_file_transfer":true}""")
        )
        assertNull(PosEvents.parse("add_connection", """{"id":5,"authorized":false}"""))
        assertNull(PosEvents.parse("add_connection", """{"id":5}"""))
    }

    @Test
    fun badJsonAndOtherEventsAreIgnored() {
        assertNull(PosEvents.parse("newdays_chat", "not json"))
        assertNull(PosEvents.parse("newdays_chat", ""))
        assertNull(PosEvents.parse("newdays_chat", null))
        assertNull(PosEvents.parse("newdays_chat", "[1,2]"))
        assertNull(PosEvents.parse("on_state_changed", """{"id":1}"""))
        assertNull(PosEvents.parse("start_capture", """{"id":1,"text":"x"}"""))
    }

    @Test
    fun onlyOurEventsAreConsumed() {
        assertTrue(PosEvents.isOurs("newdays_chat"))
        // The session end and add_connection are observed only: MainService's own handler must still run (the
        // session end releases that session's injected input, wave 5.5).
        assertFalse(PosEvents.isOurs("newdays_remove_connection"))
        assertFalse(PosEvents.isOurs("add_connection"))
        assertFalse(PosEvents.isOurs("on_client_remove"))
    }
}
