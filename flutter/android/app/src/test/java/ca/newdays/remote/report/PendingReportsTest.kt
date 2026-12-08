// NEWDAYS: PendingReports (spec PHASE5 s14.4 step 2, "Pending hand-offs"): cap and order, survives a kill
// (write-ahead, atomic temp + rename: a kill between write and rename leaves the old file intact), corrupt file moved
// aside, the text never logged. Licence: AGPL-3.0.
package ca.newdays.remote.report

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class PendingReportsTest {
    @get:Rule
    val dir = TemporaryFolder()

    private val logs = mutableListOf<String>()
    private val file: File get() = File(dir.root, "pending.json")

    /** A fresh store on the same file = the process was killed and restarted. */
    private fun store(rename: (File, File) -> Boolean = { a, b -> a.renameTo(b) }) = PendingReports(file, { logs += it }, rename)

    @Test
    fun `empty when no file`() {
        assertEquals(emptyList<PendingReport>(), store().all())
    }

    @Test
    fun `oldest first, survives a restart, fields kept exactly`() {
        val s = store()
        val a = report("a", "first\nline two é 😀", 10L, null)
        assertTrue(s.add(a))
        assertTrue(s.add(report("b", at = 20L)))
        assertTrue(s.add(report("c", at = 30L)))
        val reloaded = store().all()
        assertEquals(listOf("a", "b", "c"), reloaded.map { it.reportId })
        assertEquals(a, reloaded[0])
    }

    @Test
    fun `cap 20, a 21st drops the oldest, logged without the text`() {
        val s = store()
        for (i in 1..21) s.add(report("r$i", "secret $i"))
        assertEquals((2..21).map { "r$it" }, s.all().map { it.reportId })
        assertEquals((2..21).map { "r$it" }, store().all().map { it.reportId })
        assertTrue(logs.any { it.contains("r1") && it.contains("dropped") })
        assertTrue(logs.none { it.contains("secret") })
    }

    @Test
    fun `remove deletes only that report, also after a restart`() {
        val s = store()
        s.add(report("a"))
        s.add(report("b"))
        assertTrue(s.remove("a"))
        assertTrue(s.remove("missing"))
        assertEquals(listOf("b"), store().all().map { it.reportId })
        assertFalse(store().contains("a"))
    }

    @Test
    fun `the same reportId twice is stored once`() {
        val s = store()
        s.add(report("a", "one"))
        s.add(report("a", "two"))
        assertEquals(listOf("one"), store().all().map { it.message })
    }

    @Test
    fun `write-ahead - the entry is on disk when add returns`() {
        store().add(report("a"))
        assertTrue(file.exists())
        assertTrue(file.readText().contains("\"a\""))
    }

    @Test
    fun `a kill between write and rename leaves the old file intact`() {
        store().add(report("a"))
        val before = file.readText()
        // Simulated kill: the temp file is fully written, the rename never happens.
        val killed = store { _, _ -> false }
        assertFalse(killed.add(report("b")))
        assertEquals(before, file.readText())
        assertTrue(File(file.path + ".tmp").exists())
        // Restart: the old file is read; the stale temp file is ignored and removed.
        val restarted = store()
        assertEquals(listOf("a"), restarted.all().map { it.reportId })
        assertFalse(File(file.path + ".tmp").exists())
        restarted.add(report("c"))
        assertEquals(listOf("a", "c"), store().all().map { it.reportId })
    }

    @Test
    fun `a torn temp file from a kill mid-write is never read`() {
        store().add(report("a"))
        File(file.path + ".tmp").writeText("{\"schemaVersion\":1,\"reports\":[{\"repo")
        assertEquals(listOf("a"), store().all().map { it.reportId })
    }

    @Test
    fun `a corrupt file is moved aside and a fresh store starts`() {
        for (garbage in listOf(
            "{not json",
            "",
            "[]",
            "{\"schemaVersion\":2,\"reports\":[]}",
            "{\"schemaVersion\":1,\"reports\":[{\"reportId\":\"bad id\",\"message\":\"x\",\"createdAtMs\":1,\"rustdeskId\":null}]}",
            "{\"schemaVersion\":1,\"reports\":[{\"reportId\":\"a\",\"createdAtMs\":1}]}",
        )) {
            file.writeText(garbage)
            logs.clear()
            val s = store()
            assertEquals(garbage, emptyList<PendingReport>(), s.all())
            val bad = File(file.path + ".bad")
            assertTrue(garbage, bad.exists())
            assertEquals(garbage, bad.readText())
            assertFalse(file.exists())
            assertTrue(logs.single().startsWith("pending store unreadable"))
            // The fresh store works.
            assertTrue(s.add(report("n")))
            assertEquals(listOf("n"), store().all().map { it.reportId })
            file.delete()
        }
    }

    @Test
    fun `file holds UTF-8, non-ASCII round-trips`() {
        val text = "café 中 😀 \u200D"
        store().add(report("a", text))
        assertEquals(text, store().all().single().message)
    }

    @Test
    fun `an invalid reportId is never stored`() {
        val s = store()
        assertFalse(s.add(report("bad id")))
        assertTrue(s.add(report("ok")))
        assertEquals(listOf("ok"), store().all().map { it.reportId })
    }

    @Test
    fun `toString never shows the text`() {
        assertFalse(report("a", "secret").toString().contains("secret"))
    }

    @Test
    fun `a file that cannot be read now is kept, not cached, and read again next time`() {
        // A directory in the file's place: exists, but reading it is an IOException (not a parse error).
        file.mkdirs()
        val s = store()
        assertEquals(emptyList<PendingReport>(), s.all())
        assertFalse(s.contains("a"))
        assertFalse(s.add(report("a"))) // nothing written over it
        assertFalse(s.contains("a")) // not even in memory
        assertFalse(s.remove("a"))
        assertTrue(file.isDirectory)
        assertFalse(File(file.path + ".bad").exists())
        assertTrue(logs.any { it.startsWith("pending store not readable now") })
        // Readable again: the same instance reads it (the empty answer was not cached).
        file.delete()
        store().add(report("b"))
        assertEquals(listOf("b"), s.all().map { it.reportId })
    }

    @Test
    fun `only parse errors move the file aside`() {
        file.writeText("{\"schemaVersion\":1,\"reports\":[]}")
        assertEquals(emptyList<PendingReport>(), store().all())
        assertTrue(file.exists())
        assertFalse(File(file.path + ".bad").exists())
    }

    @Test
    fun `the directory is synced after every rename, not when the rename fails`() {
        val synced = mutableListOf<File>()
        val s = PendingReports(file, { logs += it }, { a, b -> a.renameTo(b) }) { synced += it }
        s.add(report("a"))
        s.remove("a")
        assertEquals(listOf(dir.root, dir.root), synced.map { it.absoluteFile })
        val failing = PendingReports(file, { logs += it }, { _, _ -> false }) { synced += it }
        assertFalse(failing.add(report("b")))
        assertTrue(failing.contains("b")) // the in-memory copy
        assertEquals(2, synced.size)
    }
}
