package com.hyuchia.orbit.map

import android.content.res.Resources
import android.graphics.BitmapFactory
import android.icu.text.PluralRules
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.hyuchia.orbit.R
import com.hyuchia.orbit.page.PictureRequest
import com.hyuchia.orbit.page.ViewMode
import com.hyuchia.orbit.theme.MapPalette
import com.hyuchia.orbit.theme.MapPalettes
import com.hyuchia.orbit.theme.MapStyle
import com.hyuchia.orbit.theme.MapStyles
import com.hyuchia.orbit.theme.hex
import com.hyuchia.orbit.ui.ChoiceChips
import com.hyuchia.orbit.ui.OrbitSlider
import com.hyuchia.orbit.ui.ToggleRow
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import java.text.NumberFormat
import java.util.Locale
import kotlin.math.roundToInt

/**
 * How the map looks and opens: Orbit's styles, each previewed with this very
 * map; color sets; and the layout options its frontmatter keeps. Changes show
 * on the map at once, and are saved with it.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun StylePanel(model: MapViewModel, ui: MapUi, sheet: Boolean) {
    val options = ui.map?.options
    fun set(key: String, value: JsonElement?) = model.setOptions(mapOf(key to value))

    PanelFrame(title = stringResource(R.string.common_style_and_layout), sheet = sheet, onDismiss = { model.show(null) }, partial = true, scrim = false) {
        Column(
            verticalArrangement = Arrangement.spacedBy(20.dp),
            modifier = Modifier
                .verticalScroll(rememberScrollState())
                .padding(bottom = 32.dp),
        ) {
            val isSelected = { style: MapStyle -> style.name == ui.map?.style || (style.name == null && ui.map?.style == null) }

            if (sheet) {
                LazyRow(contentPadding = PaddingValues(horizontal = 24.dp), horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.selectableGroup()) {
                    items(MapStyles, key = { it.name ?: "app" }) { style ->
                        StyleTile(model, ui, style, selected = isSelected(style)) { set("theme", style.name?.let(::JsonPrimitive)) }
                    }
                }
            } else {
                // Beside the map there's height to spare: every style at once, two to a row.
                FlowRow(
                    maxItemsInEachRow = 2,
                    horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterHorizontally),
                    verticalArrangement = Arrangement.spacedBy(16.dp),
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp).selectableGroup(),
                ) {
                    MapStyles.forEach { style ->
                        StyleTile(model, ui, style, selected = isSelected(style)) { set("theme", style.name?.let(::JsonPrimitive)) }
                    }
                }
            }

            PaletteRows(options?.palette) { palette -> set("palette", palette.colors?.map { it.hex() }?.let { hexes -> JsonArray(hexes.map(::JsonPrimitive)) }) }

            Column(Modifier.padding(horizontal = 24.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.map_layout), style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
                Text(stringResource(R.string.map_opens_in), style = MaterialTheme.typography.bodyMedium)
                val opensInOverview = options?.view == ViewMode.OVERVIEW

                SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                    SegmentedButton(
                        selected = !opensInOverview,
                        onClick = { set("view", null) },
                        shape = SegmentedButtonDefaults.itemShape(0, 2),
                    ) { Text(stringResource(R.string.map_focus)) }
                    SegmentedButton(
                        selected = opensInOverview,
                        onClick = { set("view", JsonPrimitive(ViewMode.OVERVIEW)) },
                        shape = SegmentedButtonDefaults.itemShape(1, 2),
                    ) { Text(stringResource(R.string.map_overview)) }
                }

                Setting(stringResource(R.string.map_orbit_rings), stringResource(R.string.map_orbit_rings_description), options?.showRings != false) { on ->
                    set("showRings", if (on) null else JsonPrimitive(false))
                }

                Setting(stringResource(R.string.map_progress_rings), stringResource(R.string.map_progress_rings_description), options?.progressRings != false) { on ->
                    // Saved only while off: on is how every map starts.
                    set("progressRings", if (on) null else JsonPrimitive(false))
                }

                val drifting = options?.animation == true

                Setting(stringResource(R.string.map_drift), stringResource(R.string.map_drift_description), drifting) { on ->
                    set("animation", if (on) JsonPrimitive(true) else null)
                }

                if (drifting) {
                    // The map's speed as it has it: Orbit takes any, so one the slider can't set (a fraction of a second,
                    // or past its ends) says what it is, and stays until the slider sets another.
                    val kept = options.speed?.takeIf { it.isFinite() && it > 0.0 } ?: DRIFT_SECONDS
                    var picked by remember(options.speed) { mutableStateOf<Float?>(null) }
                    val turn = turnEvery(LocalContext.current.resources, picked?.roundToInt()?.toDouble() ?: kept)
                    Text(turn, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    // Orbit's own slider: Material's throws in a panel beside the map on a tablet (see OrbitSlider). A tick each 10 seconds.
                    OrbitSlider(
                        value = picked ?: kept.toFloat().coerceIn(DRIFT_RANGE),
                        onValueChange = { picked = it },
                        valueRange = DRIFT_RANGE,
                        onValueChangeFinished = { picked?.let { set("speed", JsonPrimitive(it.roundToInt())) } },
                        label = stringResource(R.string.map_drift),
                        valueDescription = turn,
                        ticks = 16,
                    )
                }

                Text(stringResource(R.string.map_levels_to_show), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 8.dp))

                LevelChoices(options?.maxDepth) { depth -> set("maxDepth", depth?.let(::JsonPrimitive)) }
            }
        }
    }
}

/** One turn of a drifting orbit takes this many seconds where the map says none, as in Orbit. */
private const val DRIFT_SECONDS = 90.0

/** The seconds a turn takes that the slider sets. */
private val DRIFT_RANGE = 20f..180f

/**
 * "One turn every 90 seconds", for a turn of `seconds`: as Orbit takes it, a
 * fraction of a second too (0.5) and in the plural the number's language
 * says it with, from `resources`' language.
 */
internal fun turnEvery(resources: Resources, seconds: Double): String {
    val locale = resources.configuration.locales[0]
    val number = NumberFormat.getNumberInstance(locale).apply { maximumFractionDigits = 2 }.format(seconds)
    return resources.getQuantityString(R.plurals.map_one_turn_every, pluralQuantity(seconds, locale), number)
}

/**
 * A whole number that takes the plural `value` takes in `locale`, for
 * Android's plurals, which take whole numbers alone: `value` itself when
 * it's whole, else the first that does (0.5 seconds in English, 0,5
 * segundo in Portuguese).
 */
private fun pluralQuantity(value: Double, locale: Locale): Int {
    if (value % 1.0 == 0.0 && value < Int.MAX_VALUE) {
        return value.toInt()
    }

    val rules = PluralRules.forLocale(locale)
    val plural = rules.select(value)
    return (0..1_000).firstOrNull { rules.select(it.toDouble()) == plural } ?: 0
}

/** How many levels of ideas the map shows: all of them, or 1 to 4, as chips that read as radio buttons. */
@Composable
internal fun LevelChoices(maxDepth: Int?, onPick: (Int?) -> Unit) {
    ChoiceChips(listOf(null, 1, 2, 3, 4), maxDepth, onPick, label = { depth -> depth?.toString() ?: stringResource(R.string.map_all_levels) })
}

/** A swatch of a color set at its full size, and the room between two. */
private val SwatchSize = 22.dp
private val SwatchGap = 6.dp

/** The least a swatch and the room between two come to on a narrow window, as a row's name takes what it needs. */
private val SmallestSwatch = 14.dp
private val SmallestSwatchGap = 3.dp

/** A row's room around what it holds, and between its name and its colors. */
private val RowPadding = 12.dp
private val NameGap = 12.dp

/** What the longest name gets beyond its measured width, so rounding never wraps it. */
private val NameSlack = 2.dp

/** What tells a swatch in tests. */
internal const val PALETTE_SWATCH = "palette-swatch"

/**
 * The map's color sets, to pick from (`picked` is the map's): a row each,
 * its name, then its colors as swatches at the row's end, in a column with
 * every other row's. On a narrow window (320 or 360 dp, or larger text),
 * the swatches come closer together, then get smaller, so every one shows,
 * leaving the names the room the longest takes; a name that still doesn't
 * fit goes over two lines.
 */
@Composable
internal fun PaletteRows(picked: List<String>?, onPick: (MapPalette) -> Unit) {
    val measurer = rememberTextMeasurer()
    val style = MaterialTheme.typography.bodyLarge
    val density = LocalDensity.current
    val names = MapPalettes.associateWith { stringResource(it.nameResource) }
    val slots = MapPalettes.maxOf { it.colors?.size ?: 0 }
    // With a little to spare: a pixel lost to rounding would break the longest name before its last letter.
    val longest = with(density) { names.filterKeys { it.colors != null }.values.maxOfOrNull { measurer.measure(it, style).size.width.toDp() } ?: 0.dp } + NameSlack

    BoxWithConstraints(Modifier.padding(horizontal = 24.dp)) {
        // The swatches' strip: as wide as they are at full size, less on a narrow window, never under the smallest.
        val natural = SwatchSize * slots + SwatchGap * (slots - 1)
        val smallest = SmallestSwatch * slots + SmallestSwatchGap * (slots - 1)
        val strip = (maxWidth - RowPadding * 2 - NameGap - longest).coerceIn(smallest, natural)
        val gap = ((strip - SwatchSize * slots) / (slots - 1)).coerceIn(SmallestSwatchGap, SwatchGap)
        val swatch = ((strip - gap * (slots - 1)) / slots).coerceAtMost(SwatchSize)

        Column(Modifier.selectableGroup(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(stringResource(R.string.map_colors), style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)

            MapPalettes.forEach { palette ->
                val selected = picked?.map { it.uppercase() } == palette.colors?.map { it.hex() }

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(NameGap),
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(16.dp))
                        .border(2.dp, if (selected) MaterialTheme.colorScheme.primary else Color.Transparent, RoundedCornerShape(16.dp))
                        .selectable(selected = selected, role = Role.RadioButton) { onPick(palette) }
                        .padding(horizontal = RowPadding, vertical = 10.dp),
                ) {
                    Text(names.getValue(palette), style = style, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))

                    palette.colors?.let { colors ->
                        // A set of fewer colors keeps its swatches in the others' columns.
                        Row(horizontalArrangement = Arrangement.spacedBy(gap), modifier = Modifier.width(strip)) {
                            colors.forEach { color ->
                                Box(
                                    Modifier
                                        .size(swatch)
                                        .background(color, CircleShape)
                                        .border(1.dp, MaterialTheme.colorScheme.outlineVariant, CircleShape)
                                        .testTag(PALETTE_SWATCH),
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun Setting(title: String, description: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    ToggleRow(title, description, checked, onChange)
}

/** This map drawn in `style`, by Orbit, to pick from. */
@Composable
private fun StyleTile(model: MapViewModel, ui: MapUi, style: MapStyle, selected: Boolean, onPick: () -> Unit) {
    val preview by produceState<ImageBitmap?>(null, ui.revision, style.name, MaterialTheme.colorScheme) {
        val markdown = model.currentMarkdown()
        val bytes = model.picture(
            PictureRequest(markdown = markdown, format = "webp", width = 420, height = 280, scale = 1.0, style = style.name ?: ""),
        ) ?: return@produceState
        value = withContext(Dispatchers.Default) { BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap() }
    }

    val background = if (style.name == null) MaterialTheme.colorScheme.surfaceContainerHighest else style.background

    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp),
        modifier = Modifier
            .width(132.dp)
            .selectable(selected = selected, role = Role.RadioButton, onClick = onPick),
    ) {
        Box(
            Modifier
                .fillMaxWidth()
                .aspectRatio(3f / 2f)
                .border(if (selected) 3.dp else 1.dp, if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(18.dp))
                .padding(if (selected) 4.dp else 1.dp)
                .clip(RoundedCornerShape(15.dp))
                .background(background),
        ) {
            preview?.let { Image(it, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxWidth().aspectRatio(3f / 2f)) }
        }

        Text(stringResource(style.labelResource), style = MaterialTheme.typography.labelLarge, textAlign = TextAlign.Center, maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
}
