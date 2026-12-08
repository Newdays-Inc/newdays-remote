// NEWDAYS: provider argument validation, reply shape (spec PHASE5 s4.5), the caller check and the status values.
// Licence: AGPL-3.0.
package ca.newdays.remote.control

import ca.newdays.remote.control.ControlContract as C
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

class ControlDispatcherTest {
    private val store = FakeStore()
    private val core = FakeCore()
    private val gen = SeqGenerator()
    private val controller = PasswordController(store, core, { gen.next() }, { 1_000L }, {})
    private var ensureCalls = 0

    private val status = object : StatusSource {
        override fun rustdeskId() = "123456789"
        override fun serverRunning() = true
        override fun sessions() = 2
        override fun captureMode() = "mirror"
        override fun inputMode() = "inject"
        override fun overlay() = "app_overlay"
        override fun versionCode() = 1_050_300L
    }

    private val d = ControlDispatcher(controller, status) {
        ensureCalls++
        Reply.ok(C.KEY_SERVER_RUNNING to true)
    }

    @Test
    fun `rotation methods refuse a missing or malformed rotationId with bad_argument`() {
        val bad = listOf(null, "", "a".repeat(65), "has space", "under_score", "ünïcode", "a\n", "id/1", "x;y")
        for (m in C.ROTATION_METHODS) for (arg in bad) {
            assertEquals("$m($arg)", C.ERR_BAD_ARGUMENT, d.dispatch(m, arg).error)
        }
        assertNull(store.state.rotation) // nothing changed
    }

    @Test
    fun `rotationId accepts 1 to 64 of A-Za-z0-9 and dash`() {
        assertTrue(C.isRotationId("a"))
        assertTrue(C.isRotationId("a".repeat(64)))
        assertTrue(C.isRotationId("3f2b8c1e-5d4a-4e6f-9a7b-1c2d3e4f5a6b"))
        assertTrue(C.isRotationId("ABC-xyz-019"))
        assertFalse(C.isRotationId("a".repeat(65)))
        assertFalse(C.isRotationId(""))
        assertFalse(C.isRotationId(null))
    }

    @Test
    fun `unknown or missing method is bad_argument`() {
        assertEquals(C.ERR_BAD_ARGUMENT, d.dispatch("rotate", null).error)
        assertEquals(C.ERR_BAD_ARGUMENT, d.dispatch(null, null).error)
        assertEquals(C.ERR_BAD_ARGUMENT, d.dispatch("GETSTATUS", null).error)
    }

    @Test
    fun `methods without an argument ignore any arg`() {
        core.ready = false
        assertTrue(d.dispatch(C.GET_STATUS, "whatever").ok)
        assertTrue(d.dispatch(C.ENSURE_RUNNING, "x y").ok)
        assertEquals(1, ensureCalls)
        assertEquals(C.ERR_NOT_READY, d.dispatch(C.GET_PASSWORD, "!").error)
    }

    @Test
    fun `getStatus carries every s4_5 field with the right types`() {
        controller.onCoreReady()
        d.dispatch(C.PREPARE_ROTATION, "r1")
        val m = d.dispatch(C.GET_STATUS, null).toMap()
        assertEquals(1, m[C.KEY_API_VERSION])
        assertEquals(true, m[C.KEY_OK])
        assertFalse(m.containsKey(C.KEY_ERROR))
        assertEquals("123456789", m[C.KEY_RUSTDESK_ID])
        assertEquals(true, m[C.KEY_PASSWORD_READY])
        assertEquals(true, m[C.KEY_SERVER_RUNNING])
        assertEquals(2, m[C.KEY_SESSIONS])
        assertEquals("mirror", m[C.KEY_CAPTURE_MODE])
        assertEquals("inject", m[C.KEY_INPUT_MODE])
        assertEquals("app_overlay", m[C.KEY_OVERLAY])
        assertEquals("r1", m[C.KEY_ROTATION_ID])
        assertEquals("prepared", m[C.KEY_ROTATION_PHASE])
        assertEquals(1_050_300L, m[C.KEY_VERSION_CODE])
        assertEquals(
            setOf("apiVersion", "ok", "rustdeskId", "passwordReady", "serverRunning", "sessions", "captureMode",
                "inputMode", "overlay", "rotationId", "rotationPhase", "versionCode"),
            m.keys,
        )
    }

    @Test
    fun `getStatus before anything has null rotation fields (keys present)`() {
        core.ready = false
        val m = d.dispatch(C.GET_STATUS, null).toMap()
        assertTrue(m.containsKey(C.KEY_ROTATION_ID))
        assertNull(m[C.KEY_ROTATION_ID])
        assertNull(m[C.KEY_ROTATION_PHASE])
        assertEquals(false, m[C.KEY_PASSWORD_READY])
    }

    @Test
    fun `getStatus is busy while the store is unavailable`() {
        store.unavailable = true
        assertEquals(C.ERR_BUSY, d.dispatch(C.GET_STATUS, null).error)
    }

    @Test
    fun `error replies have apiVersion, ok false and the code only`() {
        val m = d.dispatch(C.COMMIT_ROTATION, "r1").toMap()
        assertEquals(mapOf("apiVersion" to 1, "ok" to false, "error" to C.ERR_NO_PENDING), m)
    }

    @Test
    fun `the whole rotation through the dispatcher`() {
        controller.onCoreReady()
        val p2 = d.dispatch(C.PREPARE_ROTATION, "r1").fields[C.KEY_PASSWORD]
        assertEquals(1_000L, d.dispatch(C.COMMIT_ROTATION, "r1").fields[C.KEY_COMMITTED_AT_MS])
        assertEquals(p2, d.dispatch(C.GET_PASSWORD, null).fields[C.KEY_PASSWORD])
        assertTrue(d.dispatch(C.FINISH_ROTATION, "r1").ok)
        assertTrue(d.dispatch(C.ABORT_ROTATION, "r1").ok)
    }

    // ---- caller check

    private val updater = arrayOf(C.UPDATER_PACKAGE)
    private val pin = ByteArray(32) { 1 }

    private fun check(
        perm: Boolean = true,
        pkgs: Array<String>? = updater,
        allowHarness: Boolean = false,
        sig: Boolean = true,
        pin: ByteArray? = this.pin,
        signer: Boolean = true,
    ) = ControlCallers.check(perm, pkgs, C.allowedCallers(allowHarness), { sig }, pin, { signer })

    @Test
    fun `the updater with the permission, same key and the pinned cert is allowed`() {
        assertNull(check())
    }

    @Test
    fun `every failing check refuses, in order`() {
        assertEquals(CallerRefusal.NO_PERMISSION, check(perm = false))
        assertEquals(CallerRefusal.PACKAGE_NOT_ALLOWED, check(pkgs = null))
        assertEquals(CallerRefusal.PACKAGE_NOT_ALLOWED, check(pkgs = arrayOf("com.example.other")))
        assertEquals(CallerRefusal.SIGNATURE_MISMATCH, check(sig = false))
        assertEquals(CallerRefusal.NO_PIN, check(pin = null))
        assertEquals(CallerRefusal.WRONG_SIGNER, check(signer = false))
        assertEquals(CallerRefusal.NO_PERMISSION, check(perm = false, pkgs = null, sig = false))
    }

    @Test
    fun `the harness only when the build allows it (dev), never in pos`() {
        val harness = arrayOf(C.HARNESS_PACKAGE)
        assertEquals(CallerRefusal.PACKAGE_NOT_ALLOWED, check(pkgs = harness, allowHarness = false))
        assertNull(check(pkgs = harness, allowHarness = true))
        assertEquals(setOf(C.UPDATER_PACKAGE), C.allowedCallers(false))
    }

    @Test
    fun `a shared uid with an allowed package passes the package step`() {
        assertNull(check(pkgs = arrayOf("com.example.other", C.UPDATER_PACKAGE)))
    }

    @Test
    fun `signature and pin are not checked when an earlier step failed`() {
        var asked = false
        val r = ControlCallers.check(true, arrayOf("x"), C.allowedCallers(false), { asked = true; true }, pin, { asked = true; true })
        assertEquals(CallerRefusal.PACKAGE_NOT_ALLOWED, r)
        assertFalse(asked)
    }

    // ---- status values

    @Test
    fun `mode is the path in use during a session, else the prediction`() {
        assertEquals("mirror", StatusPolicy.mode(1, "mirror", "none"))
        assertEquals("none", StatusPolicy.mode(0, "mirror", "none"))
    }

    @Test
    fun `overlay - the wave 5_4 choice - accessibility first in dev, else app overlay when granted, else none`() {
        assertEquals(C.OVERLAY_APP, StatusPolicy.overlay(pos = true, canDrawOverlays = true, accessibilityConnected = false))
        assertEquals(C.OVERLAY_APP, StatusPolicy.overlay(pos = true, canDrawOverlays = true, accessibilityConnected = true))
        assertEquals(C.OVERLAY_NONE, StatusPolicy.overlay(pos = true, canDrawOverlays = false, accessibilityConnected = true))
        assertEquals(C.OVERLAY_ACCESSIBILITY, StatusPolicy.overlay(pos = false, canDrawOverlays = false, accessibilityConnected = true))
        assertEquals(C.OVERLAY_ACCESSIBILITY, StatusPolicy.overlay(pos = false, canDrawOverlays = true, accessibilityConnected = true))
        assertEquals(C.OVERLAY_APP, StatusPolicy.overlay(pos = false, canDrawOverlays = true, accessibilityConnected = false))
        assertEquals(C.OVERLAY_NONE, StatusPolicy.overlay(pos = false, canDrawOverlays = false, accessibilityConnected = false))
    }

    // ---- 5 s budget (ControlCalls) and the Bundle types (ReplyTypes)

    @Test
    fun `a call queued behind a slow one is busy and never runs afterwards`() {
        val executor = Executors.newSingleThreadExecutor()
        try {
            val started = CountDownLatch(1)
            val release = CountDownLatch(1)
            val slowDone = CountDownLatch(1)
            val queuedRan = AtomicBoolean(false)
            // the slow call occupies the worker (its own caller already got busy and moved on)
            assertEquals(C.ERR_BUSY, ControlCalls.run(executor, 500) {
                started.countDown(); release.await(); slowDone.countDown(); Reply.ok()
            }.error)
            assertTrue(started.await(2, TimeUnit.SECONDS))
            val r = ControlCalls.run(executor, 100) { queuedRan.set(true); Reply.ok() }
            assertEquals(C.ERR_BUSY, r.error)
            release.countDown()
            assertTrue(slowDone.await(2, TimeUnit.SECONDS)) // the running call finishes
            executor.submit {}.get(2, TimeUnit.SECONDS) // drain the queue
            assertFalse(queuedRan.get())
        } finally {
            executor.shutdownNow()
        }
    }

    @Test
    fun `a call within the budget returns its reply`() {
        val executor = Executors.newSingleThreadExecutor()
        try {
            assertEquals(C.ERR_NO_PENDING, ControlCalls.run(executor, 2_000) { Reply.error(C.ERR_NO_PENDING) }.error)
        } finally {
            executor.shutdownNow()
        }
    }

    @Test
    fun `every reply value maps to a Bundle type, with the types the updater reads`() {
        controller.onCoreReady()
        val replies = listOf(
            d.dispatch(C.GET_STATUS, null), d.dispatch(C.GET_PASSWORD, null), d.dispatch(C.ENSURE_RUNNING, null),
            d.dispatch(C.PREPARE_ROTATION, "r1"), d.dispatch(C.COMMIT_ROTATION, "r1"), d.dispatch(C.FINISH_ROTATION, "r1"),
            d.dispatch(C.ABORT_ROTATION, "r1"), d.dispatch(C.COMMIT_ROTATION, "r2"), d.dispatch("nope", null),
        )
        val kinds = HashMap<String, ReplyTypes.Kind>()
        for (r in replies) for ((k, v) in r.toMap()) {
            val kind = ReplyTypes.kindOf(v)
            assertTrue("$k has no Bundle type", kind != null)
            if (v != null) kinds[k] = kind!!
        }
        assertEquals(ReplyTypes.Kind.INT, kinds[C.KEY_API_VERSION])
        assertEquals(ReplyTypes.Kind.BOOLEAN, kinds[C.KEY_OK])
        assertEquals(ReplyTypes.Kind.STRING, kinds[C.KEY_ERROR])
        assertEquals(ReplyTypes.Kind.STRING, kinds[C.KEY_PASSWORD])
        assertEquals(ReplyTypes.Kind.LONG, kinds[C.KEY_COMMITTED_AT_MS])
        assertEquals(ReplyTypes.Kind.INT, kinds[C.KEY_SESSIONS])
        assertEquals(ReplyTypes.Kind.LONG, kinds[C.KEY_VERSION_CODE])
        assertEquals(ReplyTypes.Kind.BOOLEAN, kinds[C.KEY_SERVER_RUNNING])
        assertEquals(ReplyTypes.Kind.NULL, ReplyTypes.kindOf(null))
        assertNull(ReplyTypes.kindOf(1.5))
        assertNull(ReplyTypes.kindOf(listOf("x")))
    }
}
