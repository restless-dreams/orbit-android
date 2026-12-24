package com.hyuchia.orbit.ui

/** A line that opens or closes a fenced block of code, in a list's item too. */
private val CODE_FENCE = Regex("""^\s*(```|~~~)""")

/**
 * A link or picture at the very end, cut before it closed: its words, then
 * perhaps `](` and the start of its address, which may hold parentheses of
 * its own ("…/Oaxaca_(city)"). Words in brackets that closed with nothing
 * after them are text that ends so ("[1, 2, 3]", a task's box), never a link.
 */
private val CUT_LINK = Regex("""!?\[([^\[\]\n]*)(]\((?:[^()\n]|\([^()\n]*\))*(?:\([^()\n]*)?)?$""")

/** A line that starts a block of its own, in which emphasis begins again: a list's item or a heading. */
private val BLOCK_START = Regex("""^\s*([-*+]|\d{1,9}[.)]|#{1,6})\s""")

/** A line left with nothing, or only a list's marker. */
private val BARE_LINE = Regex("""^\s*([-*+]|\d{1,9}[.)])?\s*$""")

/** The characters that open and close emphasis: `*` and `_`, and `~` for strikethrough. */
private const val EMPHASIS = "*_~"

/** ASCII punctuation, as CommonMark's flanking rules count it beside Unicode's. */
private const val ASCII_PUNCTUATION = "!\"#$%&'()*+,-./:;<=>?@[\\]^_`{|}~"

/** Unicode's general categories of punctuation and symbols. */
private val PUNCTUATION_TYPES = setOf(
    Character.CONNECTOR_PUNCTUATION,
    Character.DASH_PUNCTUATION,
    Character.START_PUNCTUATION,
    Character.END_PUNCTUATION,
    Character.INITIAL_QUOTE_PUNCTUATION,
    Character.FINAL_QUOTE_PUNCTUATION,
    Character.OTHER_PUNCTUATION,
    Character.MATH_SYMBOL,
    Character.CURRENCY_SYMBOL,
    Character.MODIFIER_SYMBOL,
    Character.OTHER_SYMBOL,
)

/** A run of one emphasis character in a text, and what it may do there, as CommonMark tells. */
private class DelimiterRun(
    val character: Char,
    val start: Int,
    val length: Int,
    val opens: Boolean,
    val closes: Boolean,

    /** Inside a word, a letter or digit on each side ("a*b", "2**3"): more likely written as it is than emphasis cut short. */
    val inWord: Boolean,
) {
    /** What's left of it once it opened or closed emphasis. */
    var left = length

    val end: Int get() = start + length
}

/**
 * An answer's `markdown` as it's shown once it was cut short (stopped, its
 * connection dropped, or out of room), without markdown left open where it
 * stops, which would show its markers as they are ("**2. Day 1: Check off
 * your first to-d"): emphasis and code left open close there, a link or
 * picture cut before it closed shows its words, and markers with nothing
 * after them go. Only its last paragraph changes, as what came before it
 * ended as the AI wrote it, and a block of code left open shows as code
 * anyway. It's only what's shown: the answer stays as it came, as it goes
 * back to the AI.
 */
fun closedWhereCut(markdown: String): String {
    val text = markdown.trimEnd()
    var fenced = false
    var start = 0
    var offset = 0

    // The last paragraph starts after the last blank line or fence, or at the last list item or heading, outside code.
    for (line in text.split('\n')) {
        if (CODE_FENCE.containsMatchIn(line)) {
            fenced = !fenced
            start = offset + line.length + 1
        } else if (line.isBlank() && !fenced) {
            start = offset + line.length + 1
        } else if (BLOCK_START.containsMatchIn(line) && !fenced) {
            start = offset
        }

        offset += line.length + 1
    }

    if (fenced || start >= text.length) {
        return text
    }

    return (text.substring(0, start) + closedParagraph(text.substring(start))).trimEnd()
}

/** `paragraph`, a cut answer's last, with what it left open closed, and its markers with nothing after them gone. */
private fun closedParagraph(paragraph: String): String {
    var text = withoutCutLink(paragraph)
    val (spans, openCode) = codeSpans(text)
    val runs = delimiterRuns(text, spans, until = openCode ?: text.length)
    // A marker inside a word stays as it was written: closing it would make the rest of the answer emphasis.
    val open = unclosed(runs).filterNot { it.inWord }
    val removed = mutableListOf<IntRange>()
    val closing = StringBuilder()
    var contentEnd = text.length

    // Code cut short closes, unless nothing came after its backticks.
    if (openCode != null) {
        val ticks = runLength(text, openCode)

        if (text.substring(openCode + ticks).isBlank()) {
            removed += openCode until text.length
            contentEnd = openCode
        } else {
            closing.append("`".repeat(ticks))
        }
    }

    // Emphasis cut short closes where it stops, the latest first; one with nothing after it goes.
    for (run in open.asReversed()) {
        if (text.substring(run.end, contentEnd).isBlank()) {
            removed += run.start until run.end
            contentEnd = run.start
        } else {
            closing.append(run.character.toString().repeat(run.left))
        }
    }

    // A marker at the very end that neither opens nor closes anything would show as it is: it goes too.
    runs.lastOrNull()?.takeIf { it.end == text.length && it.left == it.length && it !in open }?.let { removed += it.start until it.end }

    for (range in removed.sortedByDescending { it.first }) {
        text = text.removeRange(range)
    }

    val lines = (text.trimEnd() + closing).split('\n')

    // A line left with nothing, or only a list's marker, goes.
    return (if (BARE_LINE.matches(lines.last())) lines.dropLast(1) else lines).joinToString("\n").trimEnd()
}

/** `text` with a link or picture cut before it closed, at its very end, as its words. */
private fun withoutCutLink(text: String): String {
    val cut = CUT_LINK.find(text) ?: return text
    val before = text.substring(0, cut.range.first)
    val words = cut.groupValues[1]

    // Not one that's escaped, or inside code left open.
    if (before.endsWith('\\') || codeSpans(before).second != null) {
        return text
    }

    return before + words
}

/**
 * The code spans in `text`, as CommonMark finds them, and where a run of
 * backticks that opens none starts, when no span comes after it: code cut
 * short.
 */
private fun codeSpans(text: String): Pair<List<IntRange>, Int?> {
    val spans = mutableListOf<IntRange>()
    var unclosed: Int? = null
    var index = 0

    while (index < text.length) {
        when (text[index]) {
            '\\' -> index += 2
            '`' -> {
                val ticks = runLength(text, index)
                val closer = closingTicks(text, index + ticks, ticks)

                if (closer == null) {
                    unclosed = index
                    index += ticks
                } else {
                    spans += index until closer + ticks
                    unclosed = null
                    index = closer + ticks
                }
            }
            else -> index += 1
        }
    }

    return spans to unclosed
}

/** Where a run of exactly `ticks` backticks starts in `text` from `from`, which closes a code span; null when none does. */
private fun closingTicks(text: String, from: Int, ticks: Int): Int? {
    var index = from

    while (index < text.length) {
        if (text[index] != '`') {
            index += 1
            continue
        }

        val run = runLength(text, index)

        if (run == ticks) {
            return index
        }

        index += run
    }

    return null
}

/** How many times the character at `index` comes one after another in `text` from there. */
private fun runLength(text: String, index: Int): Int {
    var end = index

    while (end < text.length && text[end] == text[index]) {
        end += 1
    }

    return end - index
}

/** The runs of emphasis characters in `text` before `until`, outside code spans and escapes, each with what it may do there. */
private fun delimiterRuns(text: String, spans: List<IntRange>, until: Int): List<DelimiterRun> {
    val runs = mutableListOf<DelimiterRun>()
    var index = 0

    while (index < until) {
        val character = text[index]
        val span = spans.firstOrNull { index in it }

        if (span != null) {
            index = span.last + 1
            continue
        }

        if (character == '\\') {
            index += 2
            continue
        }

        if (character !in EMPHASIS) {
            index += 1
            continue
        }

        val length = runLength(text, index)
        val before = text.getOrNull(index - 1) ?: ' '
        val after = text.getOrNull(index + length) ?: ' '
        val leftFlanking = !after.isWhitespace() && (!after.isPunctuation() || before.isWhitespace() || before.isPunctuation())
        val rightFlanking = !before.isWhitespace() && (!before.isPunctuation() || after.isWhitespace() || after.isPunctuation())

        // An underscore inside a word opens and closes nothing; a strikethrough is two tildes, as the panel's markdown draws one ("~2 hours" is about).
        val (opens, closes) = when (character) {
            '_' -> (leftFlanking && (!rightFlanking || before.isPunctuation())) to (rightFlanking && (!leftFlanking || after.isPunctuation()))
            '~' -> (leftFlanking && length == 2) to (rightFlanking && length == 2)
            else -> leftFlanking to rightFlanking
        }

        val inWord = leftFlanking && rightFlanking && !before.isWhitespace() && !before.isPunctuation()
        runs += DelimiterRun(character, index, length, opens, closes, inWord)
        index += length
    }

    return runs
}

/** The runs in `runs` that open emphasis nothing closes, as CommonMark matches openers and closers, the first first. */
private fun unclosed(runs: List<DelimiterRun>): List<DelimiterRun> {
    val openers = mutableListOf<DelimiterRun>()

    for (run in runs) {
        while (run.closes && run.left > 0) {
            val opener = openers.lastOrNull { it.character == run.character && (it.character != '~' || it.length == run.length) } ?: break
            val used = minOf(opener.left, run.left)
            opener.left -= used
            run.left -= used

            // The openers between them open nothing any more, and the opener goes once it's used up.
            openers.subList(openers.indexOf(opener) + 1, openers.size).clear()

            if (opener.left == 0) {
                openers.remove(opener)
            }
        }

        if (run.opens && run.left > 0) {
            openers += run
        }
    }

    return openers
}

/** Whether this is punctuation, as CommonMark's flanking rules count it: ASCII's, and Unicode's punctuation and symbols. */
private fun Char.isPunctuation(): Boolean = this in ASCII_PUNCTUATION || Character.getType(this).toByte() in PUNCTUATION_TYPES
