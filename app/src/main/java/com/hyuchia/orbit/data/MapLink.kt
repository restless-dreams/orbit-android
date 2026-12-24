package com.hyuchia.orbit.data

import java.net.URLDecoder
import java.security.SecureRandom
import kotlin.random.Random
import kotlin.random.asKotlinRandom

/** The scheme of a link to a map: `orbit:k7q2m9x4fd`, `orbit:k7q2m9x4fd#x3f9k2`. */
const val MAP_LINK_SCHEME = "orbit:"

/** The frontmatter key a map's link id is kept under (a YAML map's top-level key): `orbitId: k7q2m9x4fd`. Only Orbit writes it. */
const val ORBIT_ID_KEY = "orbitId"

/** The attribute an idea's anchor is kept in: `## Flights <!-- orbit anchor: x3f9k2 -->`, a YAML idea's `anchor:`. */
const val ANCHOR_KEY = "anchor"

/** The letters a new id or anchor starts with, so YAML never reads one as a number. */
private const val LETTERS = "abcdefghijklmnopqrstuvwxyz"

/** The characters after an id's or anchor's first letter. */
private const val LETTERS_AND_DIGITS = LETTERS + "0123456789"

/** How long a new map's link id is: a letter, then 9 letters or digits. */
private const val ORBIT_ID_LENGTH = 10

/** How long a new anchor is: a letter, then 5 letters or digits. */
private const val ANCHOR_LENGTH = 6

/** The most characters a link id or an anchor read from a file may have. */
private const val LONGEST_ID = 64

/** What a link id or an anchor read from a file may hold: letters, digits, `-` and `_`. */
private val ID_TEXT = Regex("""[A-Za-z0-9_-]{1,$LONGEST_ID}""")

/**
 * Plain YAML values Orbit reads as something other than text: nothing, true
 * or false, and numbers (whole, with a point, or with an exponent), as its
 * YAML reader types them. An id written so isn't one.
 */
private val TYPED_BY_YAML = Regex("""null|true|false|-?\d+|-?\d*\.\d+|-?(?:\d+\.?\d*|\.\d+)[eE][-+]?\d+""")

/** The frontmatter's or a YAML map's `orbitId:` line: the key, and what follows it. */
private val ORBIT_ID_LINE = Regex("""^$ORBIT_ID_KEY\s*:(?:\s|$)""")

/** A YAML map's list of ideas at the top: its own keys are the lines at the top beside it. */
private val YAML_NODES_ANYWHERE = Regex("""^\uFEFF?nodes\s*:""", RegexOption.MULTILINE)

/** The line that closes a frontmatter, as Orbit reads one: `---` at the start of a line. */
private val CLOSING_LINE = Regex("""^---\s*$""")

/**
 * A link to a map: the map's link id (its `orbitId`), and the idea in it the
 * link goes to, when it goes to one: its anchor, or, written by hand, its
 * Orbit id (`#flights`).
 */
data class MapLink(val orbitId: String, val fragment: String? = null) {
    /** The address as a link holds it: `orbit:k7q2m9x4fd`, or `orbit:k7q2m9x4fd#x3f9k2`. */
    val url: String get() = if (fragment == null) "$MAP_LINK_SCHEME$orbitId" else "$MAP_LINK_SCHEME$orbitId#$fragment"

    /** The link to the whole map. */
    val toMap: MapLink get() = if (fragment == null) this else MapLink(orbitId)

    companion object {
        private val secure: Random by lazy { SecureRandom().asKotlinRandom() }

        /**
         * Whether `url` is a link to a map: any `orbit:` address, whatever its
         * capitals, so none is ever handed to other apps, though only those
         * [parse] reads lead anywhere.
         */
        fun isMapLink(url: String?): Boolean = url != null && url.trimStart().regionMatches(0, MAP_LINK_SCHEME, 0, MAP_LINK_SCHEME.length, ignoreCase = true)

        /**
         * The link `url` is, or null when it isn't one to a map, or names no
         * link id Orbit reads ([isOrbitId]). Its scheme is lowercase, as Orbit
         * writes it and as the light reading finds links, so a link that's
         * followed is one that's counted among a map's links. A fragment
         * written with escapes (`%C3%AD`) is read without them; an empty one is
         * none.
         */
        fun parse(url: String?): MapLink? {
            val text = url?.trim()?.takeIf { it.startsWith(MAP_LINK_SCHEME) } ?: return null
            val address = text.substring(MAP_LINK_SCHEME.length)
            val orbitId = address.substringBefore('#')
            val fragment = address.substringAfter('#', "").takeIf { it.isNotEmpty() }?.let(::decoded)
            return if (isOrbitId(orbitId)) MapLink(orbitId, fragment) else null
        }

        /**
         * Whether `text`, a map's `orbitId` or an idea's anchor as written,
         * is one: letters, digits, `-` and `_`, at most 64, and not one Orbit's
         * YAML reads as anything but text (`0123456789`, `1e5`, `true`).
         */
        fun isOrbitId(text: String?): Boolean = text != null && ID_TEXT.matches(text) && !TYPED_BY_YAML.matches(text)

        /**
         * An id or anchor as a file writes it (`raw`, the value after its key):
         * a quoted one's text, a plain one's only when Orbit's YAML reads it
         * as text, and null when it isn't one at all ([isOrbitId]).
         */
        fun readId(raw: String?): String? {
            val value = raw?.trim() ?: return null
            val quoted = value.length >= 2 && (value.first() == '"' && value.last() == '"' || value.first() == '\'' && value.last() == '\'')

            if (!quoted) {
                return value.takeIf(::isOrbitId)
            }

            val text = value.substring(1, value.length - 1)
            return text.takeIf { ID_TEXT.matches(it) }
        }

        /** A new map's link id: a letter, then 9 letters or digits, random. */
        fun newOrbitId(random: Random = secure): String = made(ORBIT_ID_LENGTH, random)

        /** A new anchor for an idea of a map whose ideas have `taken`: a letter, then 5 letters or digits, random, and none of them. */
        fun newAnchor(taken: Set<String> = emptySet(), random: Random = secure): String {
            while (true) {
                val anchor = made(ANCHOR_LENGTH, random)

                if (anchor !in taken) {
                    return anchor
                }
            }
        }

        /**
         * A markdown link to an idea, as "Copy link to this idea" puts it on
         * the clipboard: `[Flights](orbit:k7q2m9x4fd#x3f9k2)`, with `[`, `]`
         * and `\` in its text escaped, and the text on one line.
         */
        fun markdown(text: String, link: MapLink): String {
            val escaped = text.replace(Regex("""\s+"""), " ").trim().replace(Regex("""[\\\[\]]"""), """\\$0""")
            return "[$escaped](${link.url})"
        }

        private fun made(length: Int, random: Random): String = buildString {
            append(LETTERS[random.nextInt(LETTERS.length)])
            repeat(length - 1) { append(LETTERS_AND_DIGITS[random.nextInt(LETTERS_AND_DIGITS.length)]) }
        }

        private fun decoded(fragment: String): String = try {
            // The charset by its name: the overload that takes a Charset is only on Android 13 and later.
            URLDecoder.decode(fragment.replace("+", "%2B"), "UTF-8")
        } catch (malformed: IllegalArgumentException) {
            fragment
        }
    }
}

/**
 * A map's link id in its text, read and written line by line, as [MapTags]
 * reads and writes its tags: in its frontmatter, or among a YAML map's keys
 * at the top. Writing one changes that line alone, so whatever else the text
 * holds stays exactly as it was, its line endings and byte order mark too.
 * The frontmatter is found where Orbit finds it: on the first line that isn't
 * blank, after a byte order mark, closed by a line that's `---` alone.
 */
object MapOrbitId {
    /** The byte order mark a text may start with, which Orbit reads past. */
    private const val BOM = '\uFEFF'

    /** The map's link id, as [MapText.outline] reads it: null when it has none, or one Orbit doesn't read ([MapLink.isOrbitId]). */
    fun read(markdown: String): String? {
        val lines = markdown.split('\n')
        return read(lines, isYamlMap(markdown))
    }

    /** The link id in a map's `lines`, a YAML map's when `yaml`: as [read] reads it, for a light reading that has them split already. */
    internal fun read(lines: List<String>, yaml: Boolean): String? {
        val index = line(lines, yaml) ?: return null
        return MapLink.readId(withoutComment(plain(lines[index]).substringAfter(':')))
    }

    /**
     * The map with `orbitId` as its link id: in place of the one it has, or
     * added to its frontmatter, or among a YAML map's keys (after the `---`
     * a YAML document may start with), or in a frontmatter of its own.
     */
    fun write(markdown: String, orbitId: String): String {
        val lines = markdown.split('\n').toMutableList()
        val ending = if (lines.size > 1 && lines.first().endsWith('\r')) "\r" else ""
        val written = "$ORBIT_ID_KEY: $orbitId$ending"
        val yaml = isYamlMap(markdown)
        val index = line(lines, yaml)

        if (index != null) {
            lines[index] = if (index == 0 && lines[0].startsWith(BOM)) "$BOM$written" else written
            return lines.joinToString("\n")
        }

        val frontmatter = frontmatter(lines)
        val first = firstContent(lines)

        when {
            frontmatter != null -> lines.add(frontmatter.last, written)
            // A YAML map keeps its id among its own keys: frontmatter would make it markdown.
            yaml && first != null && plain(lines[first]).trim() == "---" -> lines.add(first + 1, written)
            yaml -> insertAtTop(lines, first ?: 0, listOf(written))
            else -> insertAtTop(lines, 0, listOf("---$ending", written, "---$ending", ending))
        }

        return lines.joinToString("\n")
    }

    /**
     * The map without a link id, as a copy is made: its lines go (every one,
     * when it says it more than once), and a frontmatter left empty goes with
     * the blank line after it.
     */
    fun remove(markdown: String): String {
        val lines = markdown.split('\n').toMutableList()
        val yaml = isYamlMap(markdown)

        if (line(lines, yaml) == null) {
            return markdown
        }

        while (true) {
            val index = line(lines, yaml) ?: break
            val bom = index == 0 && lines[0].startsWith(BOM)
            lines.removeAt(index)

            if (bom && lines.isNotEmpty()) {
                lines[0] = "$BOM${lines[0]}"
            }
        }

        val frontmatter = frontmatter(lines) ?: return lines.joinToString("\n")

        if ((frontmatter.first + 1 until frontmatter.last).none { plain(lines[it]).isNotBlank() }) {
            val bom = lines[frontmatter.first].startsWith(BOM)
            repeat(frontmatter.last - frontmatter.first + 1) { lines.removeAt(frontmatter.first) }

            if (frontmatter.first < lines.size && plain(lines[frontmatter.first]).isBlank() && lines.size > frontmatter.first + 1) {
                lines.removeAt(frontmatter.first)
            }

            if (bom && lines.isNotEmpty()) {
                lines[0] = "$BOM${lines[0].removePrefix(BOM.toString())}"
            }
        }

        return lines.joinToString("\n")
    }

    /**
     * `markdown`, text about to be written over `current` (the map as it is),
     * with the link id `current` has when it has none of its own: undoing
     * past a link's making, a version from before it, or text typed by hand
     * never takes it away, nor does an `orbitId:` line whose value isn't one
     * Orbit reads ([MapLink.isOrbitId]): the id goes back on that line. With
     * `replacing`, as an Update of a map from a zip and the screen's own undo,
     * redo and versions restored, the id here takes the place of another it
     * has too, as a map given a new id keeps it. The id goes back only when
     * the text then reads as it did but for its id: text whose frontmatter or
     * keys this can't tell is left as it is.
     */
    fun kept(markdown: String, current: String, replacing: Boolean = false): String {
        // Most maps have none: told at a glance, as every save asks.
        if (!current.contains(ORBIT_ID_KEY)) {
            return markdown
        }

        val here = read(current) ?: return markdown
        val lines = markdown.split('\n')
        val own = read(lines, isYamlMap(markdown))

        if (own != null && (!replacing || own == here)) {
            return markdown
        }

        val written = write(markdown, here)
        return written.takeIf { read(it) == here && MapText.readsAlike(it, markdown) } ?: markdown
    }

    /** The line of the map's `orbitId:` (the last, as Orbit reads one said twice), among its frontmatter or a YAML map's keys at the top. */
    private fun line(lines: List<String>, yaml: Boolean): Int? {
        val frontmatter = frontmatter(lines)

        if (frontmatter != null) {
            return (frontmatter.first + 1 until frontmatter.last).lastOrNull { ORBIT_ID_LINE.containsMatchIn(plain(lines[it])) }
        }

        if (!yaml) {
            return null
        }

        return lines.indices.lastOrNull { plain(lines[it]).startsWith(ORBIT_ID_KEY) && ORBIT_ID_LINE.containsMatchIn(plain(lines[it])) }
    }

    /** The frontmatter, from its opening `---` (the first line that isn't blank) to its closing one, as Orbit finds it. */
    private fun frontmatter(lines: List<String>): IntRange? {
        val open = firstContent(lines) ?: return null

        if (plain(lines[open]).trim() != "---") {
            return null
        }

        val close = (open + 1 until lines.size).firstOrNull { CLOSING_LINE.matches(plain(lines[it])) } ?: return null
        return open..close
    }

    /** The first line that isn't blank, past a byte order mark. */
    private fun firstContent(lines: List<String>): Int? = lines.indices.firstOrNull { plain(lines[it]).isNotBlank() }

    /** `added` put in at line `index`, the byte order mark staying at the very start. */
    private fun insertAtTop(lines: MutableList<String>, index: Int, added: List<String>) {
        if (index == 0 && lines.firstOrNull()?.startsWith(BOM) == true) {
            lines[0] = lines[0].removePrefix(BOM.toString())
            lines.addAll(0, added)
            lines[0] = "$BOM${lines[0]}"
            return
        }

        lines.addAll(index, added)
    }

    /** A line as it reads: without the byte order mark the text may start with, nor the carriage return a Windows line ends with. */
    private fun plain(line: String): String = line.removePrefix(BOM.toString()).removeSuffix("\r")

    /** Whether the text is a YAML map, whose own keys are at its top, beside its `nodes:`. */
    private fun isYamlMap(markdown: String): Boolean = YAML_NODES_ANYWHERE.containsMatchIn(markdown) && MapText.isYaml(markdown.removePrefix(BOM.toString()))

    /** A value without the comment after it (` # …`): a `#` inside quotes is the value's own. */
    private fun withoutComment(value: String): String {
        var quote: Char? = null

        for ((index, character) in value.withIndex()) {
            when {
                quote != null -> {
                    if (character == quote) {
                        quote = null
                    }
                }
                character == '"' || character == '\'' -> quote = character
                character == '#' && index > 0 && value[index - 1].isWhitespace() -> return value.substring(0, index).trim()
            }
        }

        return value.trim()
    }
}
