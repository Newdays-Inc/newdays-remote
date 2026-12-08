// NEWDAYS: issue message cleaning and limits (spec PHASE5 s14.4 step 1; PHASE3 Appendix A, binding). Pure Kotlin, no
// Android types, unit-tested on the JVM with every Appendix A golden vector (ReportTextTest).
// The ONE implementation in this app: the Flutter report screen never cleans or counts in Dart, it calls this code
// through the platform channel (ReportChannel, method `reportText.check`) for the live counter, the field limits and
// Send. The fleet (TextSafety.CleanMessage) and the updater (IssueText.clean) implement the same 8 steps.
// Licence: AGPL-3.0, as the rest of this repository (newdays/MODIFICATIONS.md).
package ca.newdays.remote.report

object ReportText {
    /** At most this many UTF-16 code units after cleaning (Appendix A step 8). */
    const val MAX_LENGTH = 1000

    /** At most this many lines after cleaning (lines = 1 + the number of LF). */
    const val MAX_LINES = 50

    /**
     * Raw input longer than this (UTF-16 code units) is `reject:too_long` without being cleaned (a paste of megabytes
     * must not cost a full cleaning pass on every keystroke). Far above anything cleaning could bring under
     * [MAX_LENGTH] in practice; not part of Appendix A, which has no raw-input limit.
     */
    const val MAX_RAW_INPUT = 100_000

    /** Appendix A step 8 results, in the order they are checked; [wire] is the golden table's spelling. */
    enum class Check(val wire: String) {
        ACCEPT("accept"),
        EMPTY("reject:empty"),
        TOO_LONG("reject:too_long"),
        TOO_MANY_LINES("reject:too_many_lines"),
    }

    class Result(val cleaned: String, val check: Check) {
        /** UTF-16 code units of the cleaned text (the counter's n). */
        val length: Int get() = cleaned.length

        /** 1 + the number of LF in the cleaned text. */
        val lines: Int get() = 1 + cleaned.count { it == '\n' }

        val accepted: Boolean get() = check == Check.ACCEPT
    }

    /** [clean], except raw input over [MAX_RAW_INPUT] is `reject:too_long` at once (cleaned text empty). Used by the
     * platform channel and Send. */
    fun check(input: String): Result =
        if (input.length > MAX_RAW_INPUT) Result("", Check.TOO_LONG) else clean(input)

    /**
     * Appendix A, steps in this order: (1) remove unpaired surrogates; (2) CR LF -> LF in one left-to-right pass, then
     * every remaining CR -> LF; (3) TAB -> SPACE; (4) remove Cc except LF; (5) remove Cf except U+200D; (6) remove
     * U+2028/U+2029; (7) trim LF, U+200D and Zs from both ends (never String.trim); (8) check. Idempotent:
     * clean(clean(x).cleaned).cleaned == clean(x).cleaned.
     */
    fun clean(input: String): Result {
        // 1. Unpaired surrogates. First, so removing a format character later can never join two halves (V41).
        val paired = StringBuilder(input.length)
        var i = 0
        while (i < input.length) {
            val c = input[i]
            if (Character.isHighSurrogate(c)) {
                if (i + 1 < input.length && Character.isLowSurrogate(input[i + 1])) {
                    paired.append(c).append(input[i + 1])
                    i += 2
                    continue
                }
            } else if (!Character.isLowSurrogate(c)) {
                paired.append(c)
            }
            i++
        }

        // 2. CR LF -> LF (no re-scan), any other CR -> LF. 3. TAB -> SPACE.
        val lines = StringBuilder(paired.length)
        i = 0
        while (i < paired.length) {
            val c = paired[i]
            when (c) {
                '\r' -> {
                    lines.append('\n')
                    if (i + 1 < paired.length && paired[i + 1] == '\n') i++
                }
                '\t' -> lines.append(' ')
                else -> lines.append(c)
            }
            i++
        }

        // 4-6. By code point (every surrogate is paired now): keep LF and U+200D, drop U+2028/U+2029, Cc and Cf.
        val kept = StringBuilder(lines.length)
        i = 0
        while (i < lines.length) {
            val cp = Character.codePointAt(lines, i)
            val n = Character.charCount(cp)
            val keep = when (cp) {
                0x0A, 0x200D -> true
                0x2028, 0x2029 -> false
                else -> {
                    val type = Character.getType(cp)
                    type != Character.CONTROL.toInt() && type != Character.FORMAT.toInt()
                }
            }
            if (keep) kept.appendCodePoint(cp)
            i += n
        }

        // 7. Trim exactly LF, U+200D and Zs (all in the BMP, so a char-level scan never splits a pair).
        var start = 0
        var end = kept.length
        while (start < end && isTrim(kept[start])) start++
        while (end > start && isTrim(kept[end - 1])) end--
        val cleaned = kept.substring(start, end)

        // 8. Checks, in this order.
        val check = when {
            cleaned.isEmpty() -> Check.EMPTY
            cleaned.length > MAX_LENGTH -> Check.TOO_LONG
            1 + cleaned.count { it == '\n' } > MAX_LINES -> Check.TOO_MANY_LINES
            else -> Check.ACCEPT
        }
        return Result(cleaned, check)
    }

    private fun isTrim(c: Char): Boolean =
        c == '\n' || c == '\u200D' || Character.getType(c) == Character.SPACE_SEPARATOR.toInt()
}
