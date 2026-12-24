package com.hyuchia.orbit.ui

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateSetOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.UriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.Density
import coil3.compose.AsyncImagePainter
import com.hyuchia.orbit.R
import com.hyuchia.orbit.data.MapLink
import com.mikepenz.markdown.coil3.Coil3ImageTransformerImpl
import com.mikepenz.markdown.compose.components.markdownComponents
import com.mikepenz.markdown.m3.Markdown
import com.mikepenz.markdown.m3.markdownTypography
import com.mikepenz.markdown.model.ImageData
import com.mikepenz.markdown.model.ImageTransformer
import com.mikepenz.markdown.model.ImageWidth
import com.mikepenz.markdown.model.PlaceholderConfig
import com.mikepenz.markdown.model.rememberMarkdownState

/**
 * A node's note as people read it: markdown rendered natively, or plain text.
 * Links to other ideas (`#id`) call [onNodeLink], links to other maps
 * (`orbit:`) [onMapLink], which follows them (without it, they stay put);
 * web links open in a tab. Screen readers hear where each link to another
 * map goes as an action of the note, named by [mapLinkName] ("Go to 🌮 Trip
 * to Oaxaca"), as its words are the note's own.
 *
 * Its tables are Material tables that scroll sideways when they're wider
 * than the note (`NoteTable`), and its checklists have Material checkboxes
 * (`NoteChecklist`). [onCheck] checks or unchecks a box, by its line in the
 * note; without it the boxes show as they are, and don't change. [checks]
 * are boxes just checked or unchecked, by line, shown so until the note says
 * so itself.
 *
 * Without [webPictures], as for text an AI wrote, no picture loads: each
 * shows as a link to it, named by its words, which opens in a tab only when
 * tapped. A picture's address can carry anything in it to the site it
 * names, and loading it on its own would send that with no tap.
 */
@Composable
fun MarkdownNote(
    note: String,
    plain: Boolean,
    onNodeLink: (String) -> Unit,
    modifier: Modifier = Modifier,
    checks: Map<Int, Boolean> = emptyMap(),
    onCheck: ((NoteCheck) -> Unit)? = null,
    onMapLink: ((String) -> Unit)? = null,
    mapLinkName: ((String) -> String)? = null,
    webPictures: Boolean = true,
    style: TextStyle = MaterialTheme.typography.bodyLarge,
) {
    if (plain) {
        Text(note, style = style, modifier = modifier)
        return
    }

    val context = LocalContext.current

    val links = remember(onNodeLink, onMapLink) {
        object : UriHandler {
            override fun openUri(uri: String) {
                if (uri.startsWith("#")) {
                    onNodeLink(uri.removePrefix("#"))
                } else {
                    openLink(context, uri, onMapLink)
                }
            }
        }
    }

    // Where the note's links to other maps go, each an action screen readers offer on the note.
    val mapLinks = remember(note) { mapLinksIn(note) }

    val followed = if (onMapLink != null && mapLinkName != null && mapLinks.isNotEmpty()) {
        Modifier.semantics {
            customActions = mapLinks.map { url -> CustomAccessibilityAction(mapLinkName(url)) { onMapLink(url); true } }
        }
    } else {
        Modifier
    }

    val type = MaterialTheme.typography

    // The renderer draws the rest; tables and lists with boxes are the note's own.
    val components = remember {
        markdownComponents(
            table = { NoteTable(it) },
            orderedList = { NoteList(it, ordered = true) },
            unorderedList = { NoteList(it, ordered = false) },
        )
    }

    // A changed note, as a box checked in it, stays as it was while it's read again: an empty note for a moment would
    // scroll the details back to their top, and move a sheet.
    val picture = stringResource(R.string.ui_picture)
    val shown = if (webPictures) note else remember(note, picture) { picturesAsLinks(note, picture) }
    val state = rememberMarkdownState(shown, retainState = true)

    CompositionLocalProvider(LocalUriHandler provides links, LocalNoteChecklist provides NoteChecklist(note, checks, onCheck)) {
        Markdown(
            markdownState = state,
            typography = markdownTypography(
                h1 = type.headlineSmall,
                h2 = type.titleLarge,
                h3 = type.titleMedium,
                h4 = type.titleSmall,
                h5 = type.titleSmall,
                h6 = type.titleSmall,
                text = style,
                paragraph = style,
                bullet = style,
                list = style,
                ordered = style,
                table = type.bodyMedium,
            ),
            components = components,
            imageTransformer = remember(webPictures) { if (webPictures) NotePictures() else NoPictures },
            modifier = modifier.fillMaxWidth().then(followed),
        )
    }
}

/** A line that opens or closes a fenced block of code. */
private val FENCE = Regex("""^ {0,3}(```|~~~)""")

/**
 * `note` with each picture as a link to it (`![words](address)` as
 * `[🖼 words](address)`, `picture` when it has no words), outside code, where
 * markdown shows `![` as it is. A reference's picture becomes a link to the
 * same reference.
 */
internal fun picturesAsLinks(note: String, picture: String): String {
    var fenced = false

    return note.lines().joinToString("\n") { line ->
        if (FENCE.containsMatchIn(line)) {
            fenced = !fenced
            return@joinToString line
        }

        if (fenced || "![" !in line) {
            return@joinToString line
        }

        val shown = StringBuilder()
        var index = 0
        // The backticks the code being read was opened with, if it's in code.
        var code: String? = null

        while (index < line.length) {
            // A run of backticks opens code, and the same run closes it.
            if (line[index] == '`') {
                val ticks = line.substring(index).takeWhile { it == '`' }

                code = when (code) {
                    null -> ticks
                    ticks -> null
                    else -> code
                }

                shown.append(ticks)
                index += ticks.length
                continue
            }

            val escaped = line.substring(0, index).takeLastWhile { it == '\\' }.length % 2 == 1

            if (code == null && !escaped && line.startsWith("![", index)) {
                val words = if (line.startsWith("![]", index)) picture else ""
                shown.append("[🖼 ").append(words)
                index += 2
                continue
            }

            shown.append(line[index])
            index += 1
        }

        shown.toString()
    }
}

/** No picture at all: each takes no room, and nothing loads. */
private object NoPictures : ImageTransformer {
    @Composable
    override fun transform(link: String): ImageData? = null

    override fun placeholderConfig(
        link: String,
        density: Density,
        containerSize: Size,
        imageWidth: ImageWidth,
        imageSize: Size,
        imageSizeChanged: ((String, Size) -> Unit)?,
    ): PlaceholderConfig = PlaceholderConfig(Size.Zero)
}

/** A link in a note's markdown: its address after `](`, or between `<` and `>`. */
private val NOTE_LINK = Regex("""\]\(\s*<?([^)\s>]+)>?(?:\s+"[^"]*")?\s*\)|<([A-Za-z][A-Za-z0-9+.-]*:[^>\s]+)>""")

/** The links to other maps (`orbit:`) a note's markdown holds, once each, in the order they come. */
internal fun mapLinksIn(note: String): List<String> =
    NOTE_LINK.findAll(note).mapNotNull { match -> match.groupValues.drop(1).firstOrNull { it.isNotEmpty() } }.filter(MapLink::isMapLink).distinct().toList()

/**
 * A note's pictures load from the web or the note itself, as on the map's
 * page: an address of any other kind shows nothing. One that shows nothing,
 * or can't load (a dead address), takes no room: the renderer would keep a
 * blank 200 dp tall above the text for it.
 */
private class NotePictures : ImageTransformer {
    /** The pictures that couldn't load, by their address: the renderer reads it as it lays the text out again. */
    private val failed = mutableStateSetOf<String>()

    @Composable
    override fun transform(link: String): ImageData? {
        if (!isWebPicture(link)) {
            return null
        }

        val data = Coil3ImageTransformerImpl.transform(pictureAddress(link))
        val painter = data.painter as? AsyncImagePainter ?: return data
        val state by painter.state.collectAsState()
        val broken = state is AsyncImagePainter.State.Error

        LaunchedEffect(link, broken) {
            if (broken) {
                failed.add(link)
            } else {
                failed.remove(link)
            }
        }

        return if (broken) null else data
    }

    @Composable
    override fun intrinsicSize(painter: Painter): Size = Coil3ImageTransformerImpl.intrinsicSize(painter)

    override fun placeholderConfig(
        link: String,
        density: Density,
        containerSize: Size,
        imageWidth: ImageWidth,
        imageSize: Size,
        imageSizeChanged: ((String, Size) -> Unit)?,
    ): PlaceholderConfig = if (link in failed || !isWebPicture(link)) {
        PlaceholderConfig(Size.Zero)
    } else {
        Coil3ImageTransformerImpl.placeholderConfig(link, density, containerSize, imageWidth, imageSize, imageSizeChanged)
    }
}
