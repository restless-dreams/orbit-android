package com.hyuchia.orbit.journeys

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.uiautomator.By
import com.hyuchia.orbit.journeys.Orbit.clear
import com.hyuchia.orbit.journeys.Orbit.described
import com.hyuchia.orbit.journeys.Orbit.home
import com.hyuchia.orbit.journeys.Orbit.label
import com.hyuchia.orbit.journeys.Orbit.start
import com.hyuchia.orbit.journeys.Orbit.stopInTheBackground
import com.hyuchia.orbit.journeys.Phone.device
import com.hyuchia.orbit.journeys.Phone.eventually
import com.hyuchia.orbit.journeys.Phone.gone
import com.hyuchia.orbit.journeys.Phone.scrollDownTo
import com.hyuchia.orbit.journeys.Phone.shows
import com.hyuchia.orbit.journeys.Phone.tapWhenStill
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CountDownLatch
import java.util.regex.Pattern

/**
 * Export all maps, on the build installed, from a fresh install, saved through Android's save screen into the
 * journeys' own place for documents ([JourneyDocuments]): once whole, and once caught in the middle of writing it,
 * when Android stops Orbit. A new document a save stopped in may hold part of a zip, which nothing should take for a
 * whole one, so Orbit deletes it, or empties it, as it starts again.
 */
@RunWith(AndroidJUnit4::class)
class ExportJourney {
    @get:Rule
    val captures = CapturesFailures {
        JourneyDocuments.hold?.countDown()
        JourneyDocuments.hold = null
    }

    @Before
    fun startFresh() {
        clear()
        start()
        home()
    }

    /** Settings, Export all maps, and Android's save screen, which saves it as `name` in the journeys' place. */
    private fun exportAllInto(name: String): JourneyDocuments.Saved {
        val before = JourneyDocuments.documents.keys.toSet()
        // Settings first, in place of Home, whose list of maps a tablet shows beside the map.
        label("Settings")
        val settings = shows(By.scrollable(true).pkg(ORBIT), "Settings' list")
        val exportAll = scrollDownTo(settings, By.text("Export all maps").pkg(ORBIT), "Settings' Export all maps")
        // It takes a tap once no export is under way, as TalkBack hears: while one is, it isn't enabled. Its own words
        // under it, in place of the busy ones, may be under the phone's bars.
        shows(By.clickable(true).enabled(true).hasChild(By.text("Export all maps").pkg(ORBIT)), "Export all maps to take taps again")
        exportAll.click()

        // The save screen's places: behind Show roots, or listed beside its files where it has room for them. The
        // journeys' is the last of them, below the place the screen opened in, its name on top.
        val zip = By.clazz("android.widget.EditText").textEndsWith(".zip")
        shows(zip, "the save screen")
        val behindAButton = device.hasObject(By.desc("Show roots"))

        if (behindAButton) {
            tapWhenStill(By.desc("Show roots"), "the save screen's places")
            shows(By.text("Save to"), "the save screen's places")
        }

        val place = device.findObjects(By.text(JourneyDocuments.TITLE)).maxByOrNull { it.visibleBounds.top } ?: throw AssertionError("The save screen has no place called ${JourneyDocuments.TITLE}")
        place.click()

        if (behindAButton) {
            gone(By.text("Save to"), "the save screen's places")
        }

        shows(By.text(JourneyDocuments.TITLE), "the journeys' place, open")

        // The name the zip goes by there.
        shows(zip, "the zip's name").text = name
        shows(By.clazz("android.widget.EditText").text(name), "the zip's name, \"$name\"")
        tapWhenStill(By.text(Pattern.compile("save", Pattern.CASE_INSENSITIVE)).clickable(true), "the save screen's Save")

        var made: JourneyDocuments.Saved? = null

        eventually("Orbit to make $name") {
            made = JourneyDocuments.documents.filterKeys { it !in before }.values.singleOrNull { it.name == name }
            made != null
        }

        return made!!
    }

    @Test
    fun anExportAllAndroidStopsOrbitInTheMiddleOfLeavesNoPartOfAZip() {
        described("Settings").click()

        // Whole, the first time: a zip, as Orbit wrote it.
        val whole = exportAllInto("Whole.zip")
        eventually("the whole zip") { whole.writes.size == 1 }

        if (!whole.bytes.copyOfRange(0, 2).contentEquals(byteArrayOf('P'.code.toByte(), 'K'.code.toByte()))) {
            throw AssertionError("The export isn't a zip: it starts with ${whole.bytes.take(4)}")
        }

        gone(By.clazz("android.widget.EditText").textEndsWith(".zip"), "the save screen")

        // Orbit says so once it's done with it, over the foot of Settings, where Export all maps is: read, it goes.
        val done = By.text(Pattern.compile("Exported \\d+ maps?\\.")).pkg(ORBIT)
        shows(done, "Orbit saying the export is done")
        gone(done, "Orbit's word that the export is done")

        // Then held up as Orbit writes it, a pipe's worth in, and Android stops Orbit in the middle.
        val hold = CountDownLatch(1).also { JourneyDocuments.hold = it }
        val part = exportAllInto("Part.zip")
        eventually("Orbit to start writing Part.zip") { part.opened == 1 }
        stopInTheBackground()
        hold.countDown()
        JourneyDocuments.hold = null

        // As Orbit starts again, the document it was writing, part of a zip at most, is deleted or emptied.
        start()
        eventually("Orbit to delete or empty the part of a zip it left") { part.deleted || (part.opened > 1 && part.writes.lastOrNull()?.isEmpty() == true) }
        device.waitForIdle()

        if (whole.deleted || whole.writes.size != 1) {
            throw AssertionError("The whole zip was touched as Orbit started again")
        }
    }
}
