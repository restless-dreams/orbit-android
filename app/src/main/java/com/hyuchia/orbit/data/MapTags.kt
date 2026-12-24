package com.hyuchia.orbit.data

import java.math.BigDecimal
import java.util.Locale

/**
 * A map's tags, kept in its file's frontmatter as `tags:`, where other apps
 * that read markdown (notes apps like Obsidian) look for them too:
 *
 *     tags: [work, japan trip]
 *
 * or, when a tag needs quotes, a tag a line, as Orbit writes them itself:
 *
 *     tags:
 *       - work
 *       - "2027"
 *
 * Words apart with commas (`tags: work, trip`) are read as well. A tag is
 * the same however it's capitalized; the first spelling is kept.
 */
object MapTags {
    /** The `tags:` key and what follows it on its line, read in one pass however long its runs of spaces ([TEXT_BEFORE_SPACES]). */
    private val ENTRY = Regex("""^tags:\s*+($TEXT_BEFORE_SPACES)\s*$""")

    /** The line that closes a frontmatter, as Orbit finds it: at the start of a line, so an indented one is part of a value. */
    private val CLOSING = Regex("""^---\s*$""")

    /** A plain YAML value Orbit reads as nothing, a boolean or a number, rather than as text (its YAML reader's `parseScalar`). */
    private val NOT_TEXT = Regex("""^(?:~|null|true|false)$|^-?\d+$|^-?\d*\.\d+$|^-?(?:\d+\.?\d*|\.\d+)[eE][-+]?\d+$""")

    private val NUMBER = Regex("""^-?(?:\d|\.\d)""")

    /** An item of the list under it (`- work`), read the same way. */
    private val LIST_ITEM = Regex("""^\s*-(?:\s++($TEXT_BEFORE_SPACES))?\s*$""")

    private val SPACES = Regex("""\s+""")

    /** Text other YAML readers take for a number, a boolean or nothing: written in quotes (as Orbit's `needsQuotes`). */
    private val NOT_TEXT_ELSEWHERE = Regex("""^(?:y|n|yes|no|on|off|true|false|null|~)$|^[-+]?(?:\.?\d|\.(?:inf|nan)$)|^0[xob]""", RegexOption.IGNORE_CASE)

    private val SPECIAL = Regex("""[:,#\[\]{}&*!|>'"%@`]""")
    private val CONTROL = Regex("""[\u0000-\u001F\u007F]""")

    /** What the escapes in a double-quoted YAML string stand for, as Orbit reads them; any other is the character itself (`\"`, `\\`, `\/`). */
    private val ESCAPES = mapOf('b' to '\b', 'f' to '\u000C', 'n' to '\n', 'r' to '\r', 't' to '\t', '0' to '\u0000')

    /** What a quote that opens a quoted value comes after, inside a value: a space, or the start of a list, a mapping, an item or a key's value. */
    private const val QUOTE_OPENERS = " \t[{,:"

    /**
     * The map's tags, each once, read as Orbit's YAML reads them: a comment
     * after a value (` # …`) isn't a tag, nor part of one; a quoted tag keeps
     * its commas, quotes and escapes (`"say \"hi\""`, `'it''s'`); and a list
     * on the key's line may go on over the next ones.
     */
    fun read(markdown: String): List<String> {
        val lines = Source(markdown).lines
        val entry = entry(lines) ?: return emptyList()
        val value = withoutComment(ENTRY.find(lines[entry.first])!!.groupValues[1])

        val tags = when {
            value.startsWith("[") -> flowItems(continuing(lines, entry).fold(value) { list, line -> "$list ${withoutComment(line)}" })
            // A mapping, or a value Orbit reads as nothing, a boolean or a number, is no tag (`tags: 42`).
            value.startsWith("{") || NOT_TEXT.matches(value) -> emptyList()
            // Words apart with commas, as Orbit reads a tag's text, quoted or not.
            value.isNotEmpty() -> scalar(value).split(',')
            else -> lines.subList(entry.first + 1, entry.last + 1).mapNotNull { LIST_ITEM.find(it)?.groupValues?.get(1) }.map { item(withoutComment(it)) }
        }

        return normalize(tags)
    }

    /**
     * The map with these tags in its frontmatter: in place of the ones it
     * had, or added to its frontmatter, or in a frontmatter of its own. No
     * tags takes the key out, and a frontmatter left empty goes too.
     */
    fun write(markdown: String, tags: List<String>): String {
        val clean = normalize(tags)
        val source = Source(markdown)
        val lines = source.lines.toMutableList()
        val entry = entry(lines)
        val written = if (clean.isEmpty()) emptyList() else written(clean)

        if (entry != null) {
            repeat(entry.last - entry.first + 1) { lines.removeAt(entry.first) }
            lines.addAll(entry.first, written)
            return source.text(dropEmptyFrontmatter(lines))
        }

        if (written.isEmpty()) {
            return markdown
        }

        val frontmatter = frontmatter(lines)

        when {
            frontmatter != null -> lines.addAll(frontmatter.last, written)
            // A YAML map keeps its tags among its own keys: frontmatter would make it markdown.
            isYaml(lines) -> lines.addAll(0, written)
            else -> lines.addAll(0, listOf("---") + written + listOf("---", ""))
        }

        return source.text(lines)
    }

    /**
     * A map's text as Orbit reads it (its `normalizeSource`): without a
     * byte-order mark at its start, and without the indentation all its lines
     * share, line for line, so tags are found where Orbit finds them. [text]
     * puts both back on lines written in their place.
     */
    private class Source(markdown: String) {
        private val bom = markdown.startsWith('\uFEFF')
        private val original = markdown.removePrefix("\uFEFF").lines()
        private val indent = sharedIndentation(original)

        val lines: List<String> = if (indent.isEmpty()) original else original.map { line -> if (line.startsWith(indent)) line.substring(indent.length) else line.substring(line.commonPrefixWith(indent).length) }

        fun text(lines: List<String>): String {
            val indented = if (indent.isEmpty()) lines else lines.map { line -> if (line.isBlank()) line else indent + line }
            return (if (bom) "\uFEFF" else "") + indented.joinToString("\n")
        }

        /**
         * The spaces and tabs every line with something on it starts with,
         * found without copying any line's: a map thousands of ideas deep is
         * mostly indentation, and it's read on every outline.
         */
        private fun sharedIndentation(lines: List<String>): String {
            var first: String? = null
            var length = 0

            for (line in lines) {
                if (line.isBlank()) {
                    continue
                }

                if (first == null) {
                    first = line
                    length = indentation(line)
                } else {
                    var shared = 0

                    while (shared < length && shared < line.length && line[shared] == first[shared]) {
                        shared++
                    }

                    length = shared
                }

                if (length == 0) {
                    return ""
                }
            }

            return first?.substring(0, length).orEmpty()
        }

        /** How many spaces and tabs [line] starts with. */
        private fun indentation(line: String): Int {
            var length = 0

            while (length < line.length && (line[length] == ' ' || line[length] == '\t')) {
                length++
            }

            return length
        }
    }

    /** Tags as the app keeps them: trimmed, single spaces, no leading `#`, each once whatever its capitals. */
    fun normalize(tags: List<String>): List<String> {
        val seen = mutableSetOf<String>()

        return tags.map { it.trim().removePrefix("#").trim().replace(SPACES, " ") }
            .filter { it.isNotEmpty() && seen.add(key(it)) }
    }

    /** What two spellings of the same tag have in common. */
    fun key(tag: String): String = tag.trim().removePrefix("#").trim().replace(SPACES, " ").lowercase(Locale.ROOT)

    /** As Orbit writes a list: on one line when no tag needs quotes, else a tag a line. */
    private fun written(tags: List<String>): List<String> {
        if (tags.none(::needsQuotes)) {
            return listOf("tags: [${tags.joinToString(", ")}]")
        }

        return listOf("tags:") + tags.map { "  - ${if (needsQuotes(it)) quote(it) else it}" }
    }

    private fun needsQuotes(tag: String): Boolean =
        tag.isEmpty() || NOT_TEXT_ELSEWHERE.containsMatchIn(tag) || SPECIAL.containsMatchIn(tag) || tag.startsWith("-") ||
            tag != tag.trim() || CONTROL.containsMatchIn(tag)

    private fun quote(text: String): String = buildString {
        append('"')

        for (character in text) {
            when (character) {
                '"' -> append("\\\"")
                '\\' -> append("\\\\")
                '\n' -> append("\\n")
                '\t' -> append("\\t")
                else -> append(character)
            }
        }

        append('"')
    }

    /**
     * An item of a list of tags, as Orbit gives one: a quoted one is its text,
     * and a plain one Orbit reads as nothing, a boolean or a number is that
     * written out as its JavaScript does (`null`, `true`, `1.5` for `1.50`).
     */
    private fun item(value: String): String {
        val trimmed = value.trim()

        return when {
            trimmed.isEmpty() || trimmed == "~" -> "null"
            NOT_TEXT.matches(trimmed) && NUMBER.containsMatchIn(trimmed) -> javaScriptNumber(trimmed.toDouble())
            else -> scalar(trimmed)
        }
    }

    /** A number as JavaScript writes it (`String(1.5)`), shortest digits first: `7` for `007`, `1000` for `1e3`, `1e+21`. */
    private fun javaScriptNumber(number: Double): String {
        if (number.isInfinite()) {
            return if (number > 0) "Infinity" else "-Infinity"
        }

        if (number == 0.0) {
            return "0"
        }

        val decimal = BigDecimal(Math.abs(number).toString()).stripTrailingZeros()
        val digits = decimal.unscaledValue().toString()
        // The number is 0.digits times ten to the `point`.
        val point = digits.length - decimal.scale()

        val written = when {
            point in digits.length..21 -> digits + "0".repeat(point - digits.length)
            point in 1..21 -> digits.substring(0, point) + "." + digits.substring(point)
            point in -5..0 -> "0." + "0".repeat(-point) + digits
            else -> {
                val exponent = point - 1
                val mantissa = if (digits.length > 1) "${digits[0]}.${digits.substring(1)}" else digits
                "${mantissa}e${if (exponent < 0) "-" else "+"}${Math.abs(exponent)}"
            }
        }

        return if (number < 0) "-$written" else written
    }

    /**
     * A YAML scalar's text: a double-quoted one with its escapes read
     * (`\"`, `\\`, `\n`, `é`…), a single-quoted one with its `''` as one
     * quote, and a plain one as it's written, as Orbit reads each.
     */
    private fun scalar(value: String): String {
        val trimmed = value.trim()

        return when {
            trimmed.length >= 2 && trimmed.startsWith('"') && trimmed.endsWith('"') -> unescaped(trimmed.substring(1, trimmed.length - 1))
            trimmed.length >= 2 && trimmed.startsWith('\'') && trimmed.endsWith('\'') -> trimmed.substring(1, trimmed.length - 1).replace("''", "'")
            else -> trimmed
        }
    }

    /** A double-quoted YAML string's text with its escapes read, as Orbit reads them: one it doesn't know is the character after the `\`. */
    private fun unescaped(text: String): String = buildString {
        var index = 0

        while (index < text.length) {
            val character = text[index]

            if (character != '\\' || index + 1 >= text.length) {
                append(character)
                index += 1
                continue
            }

            val escape = text[index + 1]
            val hex = text.substring(index + 2, minOf(index + 6, text.length))

            if (escape == 'u' && hex.length == 4 && hex.all { it.isDigit() || it.lowercaseChar() in 'a'..'f' }) {
                append(hex.toInt(16).toChar())
                index += 6
                continue
            }

            append(ESCAPES[escape] ?: escape)
            index += 2
        }
    }

    /**
     * A YAML list written on one line or several (`[work, "japan trip"]`),
     * as its items' text: each quoted, or plain up to the next comma or the
     * list's end, as Orbit reads one.
     */
    private fun flowItems(text: String): List<String> {
        val items = mutableListOf<String>()
        var index = 1

        while (index < text.length) {
            val character = text[index]

            when {
                character.isWhitespace() || character == ',' -> index += 1
                character == ']' -> break
                else -> {
                    val end = if (character == '"' || character == '\'') quoteEnd(text, index) else plainEnd(text, index)
                    items += item(text.substring(index, end))
                    index = end
                }
            }
        }

        return items
    }

    /** Where a quoted string starting at `start` ends: past its closing quote (not an escaped one, nor `''`), or at the text's end. */
    private fun quoteEnd(text: String, start: Int): Int {
        val quote = text[start]
        var index = start + 1

        while (index < text.length) {
            when {
                quote == '"' && text[index] == '\\' -> index += 2
                quote == '\'' && text[index] == '\'' && text.getOrNull(index + 1) == '\'' -> index += 2
                text[index] == quote -> return index + 1
                else -> index += 1
            }
        }

        return text.length
    }

    /** Where a plain item of a list starting at `start` ends: at a comma or the list's end. */
    private fun plainEnd(text: String, start: Int): Int {
        var index = start

        while (index < text.length && text[index] != ',' && text[index] != ']' && text[index] != '}') {
            index += 1
        }

        return index
    }

    /**
     * A YAML value without the comment after it (` # …`), as Orbit reads one:
     * a `#` that starts the value, or comes inside its quotes, is the value's
     * own (`C#`, `"#1 # first"`), and a quote opens only at the value's start
     * or after a space or `[`, `{`, `,`, `:`, so `it's` is plain text.
     */
    private fun withoutComment(value: String): String {
        var index = 0

        while (index < value.length) {
            val character = value[index]

            when {
                (character == '"' || character == '\'') && (index == 0 || value[index - 1] in QUOTE_OPENERS) -> index = quoteEnd(value, index)
                character == '#' && index > 0 && value[index - 1].isWhitespace() -> return value.substring(0, index).trimEnd()
                else -> index += 1
            }
        }

        return value
    }

    /** How many more `[` than `]` a list's line opens, outside its quotes and comment: a list that hasn't closed goes on over the next line. */
    private fun opened(line: String): Int {
        val text = withoutComment(line)
        var open = 0
        var index = 0

        while (index < text.length) {
            val character = text[index]

            when {
                (character == '"' || character == '\'') && (index == 0 || text[index - 1] in QUOTE_OPENERS) -> index = quoteEnd(text, index)
                else -> {
                    if (character == '[') {
                        open += 1
                    } else if (character == ']') {
                        open -= 1
                    }

                    index += 1
                }
            }
        }

        return open
    }

    /** The lines a list on the `tags:` line goes on over, trimmed, without the comments on lines of their own. */
    private fun continuing(lines: List<String>, entry: IntRange): List<String> =
        lines.subList(entry.first + 1, entry.last + 1).map { it.trim() }.filterNot { it.startsWith("#") }

    /**
     * The frontmatter, from its opening line to its closing one, as Orbit
     * finds it: opening on the first line with something on it, and closing
     * at a `---` at the start of a line.
     */
    private fun frontmatter(lines: List<String>): IntRange? {
        val opening = lines.indexOfFirst { it.isNotBlank() }

        if (opening < 0 || lines[opening].trim() != "---") {
            return null
        }

        return (opening + 1 until lines.size).firstOrNull { CLOSING.matches(lines[it]) }?.let { opening..it }
    }

    /** Whether the map is YAML rather than markdown, as Orbit tells them apart ([MapText.isYaml]). */
    private fun isYaml(lines: List<String>): Boolean = MapText.isYaml(lines)

    /**
     * Where the map's own keys are, `tags:` among them: a YAML map's are at
     * its top, its frontmatter's included, and markdown's in its frontmatter.
     * Markdown without one has none, a note that starts with "nodes:" or not.
     */
    private fun keys(lines: List<String>): IntRange? {
        val frontmatter = frontmatter(lines)

        return when {
            isYaml(lines) -> lines.indices
            frontmatter != null -> frontmatter.first + 1 until frontmatter.last
            else -> null
        }
    }

    /** The lines of the `tags:` entry in the frontmatter: its own, then its list's. */
    private fun entry(lines: List<String>): IntRange? {
        val keys = keys(lines) ?: return null
        val closing = keys.last + 1
        val start = keys.firstOrNull { ENTRY.matches(lines[it]) } ?: return null
        val value = ENTRY.find(lines[start])!!.groupValues[1]
        var end = start

        // A list written on the key's own line has nothing under it, but may go on over the next lines until it closes.
        if (value.isNotEmpty()) {
            if (withoutComment(value).startsWith("[")) {
                var open = opened(value)

                while (open > 0 && end + 1 < closing) {
                    end += 1
                    open += lines[end].trim().takeUnless { it.startsWith("#") }?.let(::opened) ?: 0
                }
            }

            return start..end
        }

        // A list under it: its items, as deep as the key or deeper, with comments and blank lines among them.
        while (end + 1 < closing && (LIST_ITEM.matches(lines[end + 1]) || lines[end + 1].isBlank() || lines[end + 1].trimStart().startsWith("#"))) {
            end += 1
        }

        while (end > start && (lines[end].isBlank() || lines[end].trimStart().startsWith("#"))) {
            end -= 1
        }

        return start..end
    }

    /** Without its frontmatter when nothing's left in it, and the blank line after it. */
    private fun dropEmptyFrontmatter(lines: MutableList<String>): List<String> {
        val frontmatter = frontmatter(lines) ?: return lines

        if ((frontmatter.first + 1 until frontmatter.last).any { lines[it].isNotBlank() }) {
            return lines
        }

        repeat(frontmatter.last - frontmatter.first + 1) { lines.removeAt(frontmatter.first) }

        if (lines.getOrNull(frontmatter.first)?.isBlank() == true) {
            lines.removeAt(frontmatter.first)
        }

        return lines
    }
}
