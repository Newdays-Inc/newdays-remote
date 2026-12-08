// NEWDAYS: ReportText against PHASE3 Appendix A (binding): every golden vector, copied VERBATIM from the spec (the text
// between the markers, unchanged), its pinned SHA-256 (the same constant as the fleet's and the updater's tests),
// the idempotence rule, and the cell notation parser. Licence: AGPL-3.0.
package ca.newdays.remote.report

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.MessageDigest

class ReportTextTest {
    companion object {
        /**
         * SHA-256 of the UTF-8 text strictly between the marker lines, LF line endings, one LF after the last row
         * (Appendix A "Checksum"). Pinned by fleet wave 3.9 (fleet-service IssueTextTests.GoldenTableSha256).
         */
        const val GOLDEN_TABLE_SHA256 = "8899c6890c0ae8a39e9555067428ce3e8dd5952b92300ad594db79fa909824da"

        // <!-- golden:message-clean:begin --> (docs/PHASE3.md Appendix A; verbatim, do not edit: a change to this table
        // is a change to all three implementations, in one coordinated release)
        private val GOLDEN_TABLE = """
| ID | Input | Cleaned | Result |
|---|---|---|---|
| V01 | `"Hello"` | `"Hello"` | accept |
| V02 | `"  Hello  "` | `"Hello"` | accept |
| V03 | `"a\r\nb"` | `"a\nb"` | accept |
| V04 | `"a\rb"` | `"a\nb"` | accept |
| V05 | `"a\r\r\nb"` | `"a\n\nb"` | accept |
| V06 | `"a\tb"` | `"a b"` | accept |
| V07 | `"\tabc\t"` | `"abc"` | accept |
| V08 | `"a\t\n"` | `"a"` | accept |
| V09 | `"a\u0000b\u0007c\u007Fd\u0085e"` | `"abcde"` | accept |
| V10 | `"\u000Bx\u000C"` | `"x"` | accept |
| V11 | `"a\u200Bb"` | `"ab"` | accept |
| V12 | `"a\u202Eb\u2066c\u2069"` | `"abc"` | accept |
| V13 | `"\uFEFFabc"` | `"abc"` | accept |
| V14 | `"a\u00ADb"` | `"ab"` | accept |
| V15 | `"a\u200Db"` | `"a\u200Db"` | accept |
| V16 | `"\uD83D\uDC68\u200D\uD83D\uDC69"` | `"\uD83D\uDC68\u200D\uD83D\uDC69"` | accept |
| V17 | `"\u200D"` | `""` | reject:empty |
| V18 | `" \u200Dx\u200D "` | `"x"` | accept |
| V19 | `"a\u2028b\u2029c"` | `"abc"` | accept |
| V20 | `"a\uD800b"` | `"ab"` | accept |
| V21 | `"a\uDC00b"` | `"ab"` | accept |
| V22 | `"\uDC00\uD800"` | `""` | reject:empty |
| V23 | `"a"*999 + "\uD800"` | `"a"*999` | accept |
| V24 | `"\u200B \u00A0\n"` | `""` | reject:empty |
| V25 | `"\u200B x"` | `"x"` | accept |
| V26 | `"\u3000abc\u3000"` | `"abc"` | accept |
| V27 | `"\n\na"` | `"a"` | accept |
| V28 | `"a \n b"` | `"a \n b"` | accept |
| V29 | `"a\n\n\nb"` | `"a\n\n\nb"` | accept |
| V30 | `"x\n"*50` | `"x\n"*49 + "x"` | accept |
| V31 | `"x\r\n"*50` | `"x\n"*49 + "x"` | accept |
| V32 | `"x\n"*51` | `"x\n"*50 + "x"` | reject:too_many_lines |
| V33 | `"a"*1000` | `"a"*1000` | accept |
| V34 | `"a"*1001` | `"a"*1001` | reject:too_long |
| V35 | `"a"*998 + "\uD83D\uDE00"` | `"a"*998 + "\uD83D\uDE00"` | accept |
| V36 | `"a"*999 + "\uD83D\uDE00"` | `"a"*999 + "\uD83D\uDE00"` | reject:too_long |
| V37 | `"a"*1000 + "\u200B"` | `"a"*1000` | accept |
| V38 | `"\u00E9"*1000` | `"\u00E9"*1000` | accept |
| V39 | `"\u4E2D"*1000` | `"\u4E2D"*1000` | accept |
| V40 | `"\uD83D\uDE00"*500` | `"\uD83D\uDE00"*500` | accept |
| V41 | `"\uD83D\u200B\uDE00"` | `""` | reject:empty |
| V42 | `"a\r\u200B\nb"` | `"a\n\nb"` | accept |
| V43 | `"\u00A0x\u00A0"` | `"x"` | accept |
| V44 | `"\u0085x\u0085"` | `"x"` | accept |
| V45 | `"\u0085"` | `""` | reject:empty |
| V46 | `"x\u200B\n\u200B"` | `"x"` | accept |
""".trimStart('\n')
        // <!-- golden:message-clean:end -->

        private val ROW = Regex("""\| (V[0-9]{2}) \| `(.*)` \| `(.*)` \| (accept|reject:empty|reject:too_long|reject:too_many_lines) \|""")
    }

    private class Vector(val id: String, val input: String, val cleaned: String, val result: String)

    /** The table text as the checksum defines it: LF line endings, one LF after the last row. */
    private fun tableText(): String = GOLDEN_TABLE.replace("\r\n", "\n")

    private fun vectors(): List<Vector> {
        val lines = tableText().split('\n').dropLastWhile { it.isEmpty() }
        assertEquals("| ID | Input | Cleaned | Result |", lines[0])
        assertEquals("|---|---|---|---|", lines[1])
        return lines.drop(2).map { line ->
            val m = ROW.matchEntire(line) ?: throw AssertionError("unparsable golden row: $line")
            Vector(m.groupValues[1], parseCell(m.groupValues[2]), parseCell(m.groupValues[3]), m.groupValues[4])
        }
    }

    /**
     * Appendix A notation: double-quoted literals joined by " + ", each optionally followed by *N; escapes \n \r \t
     * \\ \" and \uXXXX (4 uppercase hex digits = one UTF-16 code unit).
     */
    private fun parseCell(cell: String): String {
        val out = StringBuilder()
        var i = 0
        while (true) {
            assertTrue("literal expected at $i in $cell", i < cell.length && cell[i] == '"')
            i++
            val lit = StringBuilder()
            while (true) {
                assertTrue("unterminated literal in $cell", i < cell.length)
                val c = cell[i++]
                if (c == '"') break
                assertTrue("non-printable-ASCII character in a literal", c in ' '..'~')
                if (c != '\\') {
                    lit.append(c)
                    continue
                }
                when (val e = cell[i++]) {
                    'n' -> lit.append('\n')
                    'r' -> lit.append('\r')
                    't' -> lit.append('\t')
                    '\\' -> lit.append('\\')
                    '"' -> lit.append('"')
                    'u' -> {
                        val hex = cell.substring(i, i + 4)
                        assertTrue("bad \\u escape in $cell", hex.matches(Regex("[0-9A-F]{4}")))
                        lit.append(hex.toInt(16).toChar())
                        i += 4
                    }
                    else -> throw AssertionError("unknown escape \\$e in $cell")
                }
            }
            var count = 1
            if (i < cell.length && cell[i] == '*') {
                val start = ++i
                while (i < cell.length && cell[i].isDigit()) i++
                count = cell.substring(start, i).toInt()
            }
            repeat(count) { out.append(lit) }
            if (i == cell.length) return out.toString()
            assertEquals(" + ", cell.substring(i, i + 3))
            i += 3
        }
    }

    @Test
    fun `the golden table is pure ascii and its checksum is pinned`() {
        val text = tableText()
        text.forEach { assertTrue("non-ASCII U+%04X in the golden table".format(it.code), it.code < 0x80) }
        val sha = MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
        assertEquals(
            "The Appendix A golden table changed: a change is a change to all three implementations",
            GOLDEN_TABLE_SHA256,
            sha,
        )
    }

    @Test
    fun `every golden vector gives its cleaned value and result`() {
        val vectors = vectors()
        assertEquals(46, vectors.size)
        assertEquals((1..46).map { "V%02d".format(it) }, vectors.map { it.id })
        for (v in vectors) {
            val r = ReportText.clean(v.input)
            assertTrue("${v.id}: cleaned value differs", r.cleaned == v.cleaned)
            assertEquals("${v.id}: result", v.result, r.check.wire)
        }
    }

    @Test
    fun `cleaning is idempotent for every vector input and cleaned value`() {
        for (v in vectors()) {
            assertTrue("${v.id}: clean(Cleaned) != Cleaned", ReportText.clean(v.cleaned).cleaned == v.cleaned)
            val once = ReportText.clean(v.input).cleaned
            assertTrue("${v.id}: clean(clean(x)) != clean(x)", ReportText.clean(once).cleaned == once)
        }
    }

    @Test
    fun `the cell parser reads the notation`() {
        assertEquals("", parseCell("\"\""))
        assertEquals("ab\uD83D\uDE00\uD83D\uDE00", parseCell("\"ab\" + \"\\uD83D\\uDE00\"*2"))
        assertEquals("\"\\\n\r\t", parseCell("\"\\\"\\\\\\n\\r\\t\""))
    }

    @Test
    fun `length and lines are what the report screen shows`() {
        val r = ReportText.clean("  a\r\nbc\t")
        assertEquals("a\nbc", r.cleaned)
        assertEquals(4, r.length)
        assertEquals(2, r.lines)
        assertTrue(r.accepted)
        assertEquals(1, ReportText.clean("").lines)
        assertEquals(ReportText.Check.EMPTY, ReportText.clean(" \n\t ").check)
        assertEquals(1000, ReportText.MAX_LENGTH)
        assertEquals(50, ReportText.MAX_LINES)
    }

    @Test
    fun `raw input over 100k units is too_long without cleaning, up to 100k is cleaned`() {
        val huge = ReportText.check("a".repeat(ReportText.MAX_RAW_INPUT + 1))
        assertEquals(ReportText.Check.TOO_LONG, huge.check)
        assertEquals("", huge.cleaned)
        // At the cap it is cleaned as usual (here: only spaces -> empty).
        assertEquals(ReportText.Check.EMPTY, ReportText.check(" ".repeat(ReportText.MAX_RAW_INPUT)).check)
        assertEquals(ReportText.Check.ACCEPT, ReportText.check("  ok  ").check)
        assertEquals("ok", ReportText.check("  ok  ").cleaned)
    }
}
