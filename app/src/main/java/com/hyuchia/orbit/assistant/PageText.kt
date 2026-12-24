package com.hyuchia.orbit.assistant

import okhttp3.HttpUrl
import java.nio.charset.Charset
import java.nio.charset.IllegalCharsetNameException
import java.nio.charset.UnsupportedCharsetException
import java.util.Locale

/** Elements whose content is never text to read: code, styles, and what a page draws or asks for rather than says. */
private val DROPPED = setOf(
    "script", "style", "noscript", "template", "svg", "math", "canvas", "iframe", "object", "embed", "video", "audio",
    "nav", "form", "button", "select", "textarea", "dialog",
)

/** Elements read as raw text to their end tag, whatever looks like a tag in them. */
private val RAW = setOf("script", "style", "textarea", "title", "xmp", "noscript", "template", "iframe", "noembed", "noframes")

/** Elements that end a line of text, before and after. */
private val BLOCKS = setOf(
    "p", "div", "section", "article", "main", "header", "footer", "aside", "address", "blockquote", "figure", "figcaption",
    "ul", "ol", "dl", "dt", "dd", "table", "thead", "tbody", "tfoot", "tr", "pre", "hr", "details", "summary", "body", "html",
)

/** Elements that never have an end tag. */
private val VOID = setOf("area", "base", "br", "col", "embed", "hr", "img", "input", "link", "meta", "param", "source", "track", "wbr")

/** The named character references pages use most; any other is left as it's written, and numeric ones are all read. */
private val ENTITIES = mapOf(
    "amp" to "&", "lt" to "<", "gt" to ">", "quot" to "\"", "apos" to "'", "nbsp" to " ", "ndash" to "–", "mdash" to "—",
    "hellip" to "…", "lsquo" to "‘", "rsquo" to "’", "ldquo" to "“", "rdquo" to "”", "laquo" to "«", "raquo" to "»",
    "copy" to "©", "reg" to "®", "trade" to "™", "deg" to "°", "middot" to "·", "bull" to "•", "times" to "×", "divide" to "÷",
    "euro" to "€", "pound" to "£", "yen" to "¥", "cent" to "¢", "sect" to "§", "para" to "¶", "iexcl" to "¡", "iquest" to "¿",
    "aacute" to "á", "eacute" to "é", "iacute" to "í", "oacute" to "ó", "uacute" to "ú", "ntilde" to "ñ", "uuml" to "ü",
    "Aacute" to "Á", "Eacute" to "É", "Iacute" to "Í", "Oacute" to "Ó", "Uacute" to "Ú", "Ntilde" to "Ñ", "Uuml" to "Ü",
    "agrave" to "à", "egrave" to "è", "ccedil" to "ç", "atilde" to "ã", "otilde" to "õ", "acirc" to "â", "ecirc" to "ê", "ocirc" to "ô",
    "Ccedil" to "Ç", "Atilde" to "Ã", "Otilde" to "Õ", "ouml" to "ö", "auml" to "ä", "szlig" to "ß", "shy" to "", "zwj" to "", "zwnj" to "",
)

/** A charset a page names in its first bytes: `<meta charset="…">`, or one in a `content` type. */
private val META_CHARSET = Regex("""<meta[^>]+charset\s*=\s*["']?([A-Za-z0-9_.:-]+)""", RegexOption.IGNORE_CASE)

/** How many pictures a page's text names, at most. */
private const val PICTURES = 30

/** A page as the assistant reads it: its title, and its text as markdown, its links and pictures with their addresses made whole. */
internal class ReadPage(val title: String?, val text: String)

/**
 * A web page's readable text, for the assistant: what it says, without its
 * scripts, styles, navigation, forms or anything else it draws rather than
 * says; its headings, paragraphs, lists, quotes and tables as markdown
 * reads them, and its links and pictures with whole addresses, so each
 * comes into the conversation as the page has it. Where the page marks its
 * content (`main`, or else `article`), only that is read, unless it's
 * hardly anything. Never parsed into a document: read through once.
 */
internal object PageText {
    /** The text of `bytes`, in the charset `declared` (the response's), else the page's own, else UTF-8. */
    fun decode(bytes: ByteArray, declared: Charset?): String {
        val charset = declared ?: META_CHARSET.find(String(bytes, 0, minOf(bytes.size, SNIFFED), Charsets.ISO_8859_1))?.groupValues?.get(1)?.let(::charsetNamed) ?: Charsets.UTF_8
        return String(bytes, charset).removePrefix("\uFEFF")
    }

    /**
     * The page `html`, at `base`, read once through, in time linear in its
     * length; `keepGoing` is heard every so many tags, and throws to stop it
     * (a turn's Stop).
     */
    fun of(html: String, base: HttpUrl, keepGoing: () -> Unit = {}): ReadPage {
        val reading = Reading(base, keepGoing)
        reading.read(html)
        return reading.page()
    }

    /** Plain text, as it came, without a title. */
    fun plain(text: String): ReadPage = ReadPage(null, text.replace("\r\n", "\n").trim())

    private fun charsetNamed(name: String): Charset? = try {
        Charset.forName(name)
    } catch (unknown: IllegalCharsetNameException) {
        null
    } catch (unsupported: UnsupportedCharsetException) {
        null
    }

    /** Character references decoded: numeric ones, and the named ones in [ENTITIES]. */
    fun unescape(text: String): String {
        if ('&' !in text) {
            return text
        }

        return Regex("""&(#[0-9]{1,7}|#[xX][0-9a-fA-F]{1,6}|[A-Za-z][A-Za-z0-9]{1,31});""").replace(text) { match ->
            val name = match.groupValues[1]

            when {
                name.startsWith("#x") || name.startsWith("#X") -> name.drop(2).toIntOrNull(16)?.let(::character) ?: match.value
                name.startsWith("#") -> name.drop(1).toIntOrNull()?.let(::character) ?: match.value
                else -> ENTITIES[name] ?: match.value
            }
        }
    }

    private fun character(code: Int): String = if (code in 1..0x10FFFF && code !in 0xD800..0xDFFF) String(Character.toChars(code)) else "�"

    private const val SNIFFED = 2048

    /** One reading of a page: the text so far, the page's and its content's, and the tags it's in. */
    private class Reading(private val base: HttpUrl, private val keepGoing: () -> Unit) {
        private val whole = Text()
        private val content = Text()
        private var title: String? = null
        private var dropping = 0
        private var inContent = 0
        private var contentSeen = false
        private var pictures = 0

        /** The main and article elements open, each with whether it opened the content. */
        private val contentTags = ArrayDeque<Boolean>()

        /** The links being read: their address and where their text starts in each text. */
        private val links = ArrayDeque<Triple<String?, Int, Int>>()

        private var preformatted = 0
        private var listDepth = 0

        fun page(): ReadPage {
            val main = content.done()
            val all = whole.done()
            val text = if (contentSeen && main.length >= minOf(MIN_CONTENT, all.length / 4)) main else all
            return ReadPage(title?.let { unescape(it).replace(Regex("""\s+"""), " ").trim() }?.takeIf { it.isNotEmpty() }, text)
        }

        fun read(html: String) {
            var at = 0
            var tags = 0

            while (at < html.length) {
                if (++tags % TAGS_BETWEEN_CHECKS == 0) {
                    keepGoing()
                }

                val open = html.indexOf('<', at)

                if (open < 0) {
                    text(html.substring(at))
                    break
                }

                text(html.substring(at, open))
                at = tag(html, open)
            }
        }

        /** Reads the tag, comment or declaration at `open`: where reading goes on after it. */
        private fun tag(html: String, open: Int): Int {
            if (html.startsWith("<!--", open)) {
                return html.indexOf("-->", open + 4).let { if (it < 0) html.length else it + 3 }
            }

            if (html.startsWith("<!", open) || html.startsWith("<?", open)) {
                return html.indexOf('>', open).let { if (it < 0) html.length else it + 1 }
            }

            val closing = html.getOrNull(open + 1) == '/'
            val nameStart = open + if (closing) 2 else 1
            var nameEnd = nameStart

            while (nameEnd < html.length && (html[nameEnd].isLetterOrDigit() || html[nameEnd] == '-')) {
                nameEnd++
            }

            // Not a tag: a "<" in text.
            if (nameEnd == nameStart || !html[nameStart].isLetter()) {
                text("<")
                return open + 1
            }

            val name = html.substring(nameStart, nameEnd).lowercase(Locale.ROOT)
            val end = tagEnd(html, nameEnd)
            val attributes = if (closing) emptyMap() else attributes(html.substring(nameEnd, maxOf(nameEnd, end - 1)))

            if (closing) {
                close(name)
                return end
            }

            if (name in RAW) {
                val closer = Regex("</$name\\s*>", RegexOption.IGNORE_CASE).find(html, end)
                val inside = html.substring(end, closer?.range?.first ?: html.length)

                if (name == "title" && title == null) {
                    title = inside
                }

                return closer?.range?.last?.plus(1) ?: html.length
            }

            open(name, attributes, selfClosing = html.getOrNull(end - 2) == '/')
            return end
        }

        /** Where the tag whose name ends at `from` ends: after its `>`, quoted values read past. */
        private fun tagEnd(html: String, from: Int): Int {
            var at = from
            var quote: Char? = null

            while (at < html.length) {
                val char = html[at]

                when {
                    quote != null -> if (char == quote) {
                        quote = null
                    }
                    char == '"' || char == '\'' -> quote = char
                    char == '>' -> return at + 1
                }

                at++
            }

            return html.length
        }

        private fun attributes(text: String): Map<String, String> =
            Regex("""([^\s"'>/=]+)(?:\s*=\s*(?:"([^"]*)"|'([^']*)'|([^\s"'>]+)))?""").findAll(text).associate { match ->
                match.groupValues[1].lowercase(Locale.ROOT) to unescape(match.groupValues[2].ifEmpty { match.groupValues[3].ifEmpty { match.groupValues[4] } })
            }

        private fun open(name: String, attributes: Map<String, String>, selfClosing: Boolean) {
            if (name in DROPPED) {
                if (name !in VOID && !selfClosing) {
                    dropping++
                }

                return
            }

            if (dropping > 0) {
                return
            }

            // The page's content: its main, or else its first article.
            if (name == "main" || name == "article") {
                val opens = name == "main" || !contentSeen
                contentTags.addLast(opens)

                if (opens) {
                    inContent++
                    contentSeen = true
                }
            }

            when (name) {
                "br" -> write("\n")
                "hr" -> write("\n\n---\n\n")
                "p", "div", "section", "blockquote", "figure", "figcaption", "tr", "dt", "dd", "table", "details", "summary" -> write("\n\n")
                "h1", "h2", "h3", "h4", "h5", "h6" -> write("\n\n" + "#".repeat(name[1].digitToInt()) + " ")
                "ul", "ol" -> {
                    listDepth++
                    write("\n")
                }
                "li" -> {
                    write("\n")
                    write("  ".repeat((listDepth - 1).coerceAtLeast(0)), raw = true)
                    write("- ")
                }
                "td", "th" -> write(" | ")
                "pre" -> {
                    preformatted++
                    write("\n\n```\n")
                }
                "a" -> {
                    // Links left open, page after page of them, are let go past a few: none is waited for again.
                    if (links.size >= OPEN_LINKS) {
                        links.removeFirst()
                    }

                    links.addLast(Triple(attributes["href"]?.let(::whole), whole.length, content.length))
                }
                "img" -> picture(attributes)
                else -> if (name in BLOCKS) {
                    write("\n")
                }
            }
        }

        private fun close(name: String) {
            if (name in DROPPED) {
                dropping = (dropping - 1).coerceAtLeast(0)
                return
            }

            if (dropping > 0) {
                return
            }

            when (name) {
                "a" -> links.removeLastOrNull()?.let { (href, fromWhole, fromContent) ->
                    if (href != null) {
                        whole.link(fromWhole, href)

                        if (inContent > 0) {
                            content.link(fromContent, href)
                        }
                    }
                }
                "ul", "ol" -> {
                    listDepth = (listDepth - 1).coerceAtLeast(0)
                    write("\n")
                }
                "pre" -> {
                    preformatted = (preformatted - 1).coerceAtLeast(0)
                    write("\n```\n\n")
                }
                "main", "article" -> if (contentTags.removeLastOrNull() == true) {
                    inContent = (inContent - 1).coerceAtLeast(0)
                }
                else -> if (name in BLOCKS || name.length == 2 && name[0] == 'h' && name[1].isDigit()) {
                    write("\n\n")
                }
            }
        }

        /** A picture the page shows, with its whole address, as markdown writes one; past [PICTURES], its words alone. */
        private fun picture(attributes: Map<String, String>) {
            val alt = attributes["alt"]?.replace(Regex("""\s+"""), " ")?.trim().orEmpty()
            val src = attributes["src"]?.let(::whole)

            if (src == null || pictures >= PICTURES) {
                if (alt.isNotEmpty()) {
                    write(" [$alt] ")
                }

                return
            }

            pictures++
            write(" ![${alt.replace("]", "")}]($src) ")
        }

        /** `href` made whole against the page's address, when it's a page or picture on the web. */
        private fun whole(href: String): String? = base.resolve(href.trim())?.takeIf { it.scheme == "http" || it.scheme == "https" }?.toString()

        private fun text(raw: String) {
            if (dropping > 0 || raw.isEmpty()) {
                return
            }

            val text = unescape(raw).replace('\u00A0', ' ')

            if (preformatted > 0) {
                write(text, raw = true)
            } else {
                write(text.replace(Regex("""\s+"""), " "))
            }
        }

        /** Writes `text`, its spaces kept to one unless it's `raw`, as preformatted text and a list's indent are. */
        private fun write(text: String, raw: Boolean = false) {
            whole.append(text, raw)

            if (inContent > 0) {
                content.append(text, raw)
            }
        }

        private companion object {
            /** Fewer characters than this in a page's marked content, and the whole page is read instead. */
            const val MIN_CONTENT = 200

            /** How many links may be open at once: more are let go, oldest first. */
            const val OPEN_LINKS = 8

            /** How many tags are read between hearing whether to stop. */
            const val TAGS_BETWEEN_CHECKS = 512
        }
    }

    /** Text being written: spaces and blank lines kept to one, as markdown reads them. */
    private class Text {
        private val built = StringBuilder()
        val length: Int get() = built.length

        fun append(text: String, raw: Boolean = false) {
            if (raw) {
                built.append(text)
                return
            }

            for (char in text) {
                val last = built.lastOrNull()

                when {
                    char == ' ' && (last == null || last == ' ' || last == '\n') -> Unit
                    char == '\n' && last == ' ' -> {
                        built.setLength(built.length - 1)
                        append("\n")
                    }
                    char == '\n' && built.endsWith("\n\n") -> Unit
                    char == '\n' && last == null -> Unit
                    else -> built.append(char)
                }
            }
        }

        /** The text from `from` on, as a link's words, made a markdown link to `href`; nothing for a link without words. */
        fun link(from: Int, href: String) {
            // Words too long for a link's are left as text, never copied: so reading stays linear, however links nest.
            if (from > built.length || built.length - from > LINK_WORDS) {
                return
            }

            val words = built.substring(from).trim()

            if (words.isEmpty() || words.contains("](")) {
                return
            }

            built.setLength(from)

            if (built.isNotEmpty() && built.last() != ' ' && built.last() != '\n') {
                built.append(' ')
            }

            built.append('[').append(words.replace("[", "").replace("]", "")).append("](").append(href).append(") ")
        }

        private companion object {
            /** The most characters a link's words may come to. */
            const val LINK_WORDS = 500
        }

        fun done(): String = built.toString().lines().joinToString("\n") { it.trimEnd() }.replace(Regex("\n{3,}"), "\n\n").trim()
    }
}
