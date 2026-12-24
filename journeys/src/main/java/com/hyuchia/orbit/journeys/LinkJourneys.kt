package com.hyuchia.orbit.journeys

import android.content.Intent
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.uiautomator.By
import com.hyuchia.orbit.journeys.Orbit.WELCOME
import com.hyuchia.orbit.journeys.Orbit.WELCOME_CARD
import com.hyuchia.orbit.journeys.Orbit.clear
import com.hyuchia.orbit.journeys.Orbit.closeWithBack
import com.hyuchia.orbit.journeys.Orbit.described
import com.hyuchia.orbit.journeys.Orbit.drawn
import com.hyuchia.orbit.journeys.Orbit.home
import com.hyuchia.orbit.journeys.Orbit.label
import com.hyuchia.orbit.journeys.Orbit.openMap
import com.hyuchia.orbit.journeys.Orbit.panelsBesideTheMap
import com.hyuchia.orbit.journeys.Orbit.start
import com.hyuchia.orbit.journeys.Phone.centerOf
import com.hyuchia.orbit.journeys.Phone.context
import com.hyuchia.orbit.journeys.Phone.device
import com.hyuchia.orbit.journeys.Phone.drag
import com.hyuchia.orbit.journeys.Phone.eventually
import com.hyuchia.orbit.journeys.Phone.forgetWhatWasSeen
import com.hyuchia.orbit.journeys.Phone.scrollDownTo
import com.hyuchia.orbit.journeys.Phone.shows
import com.hyuchia.orbit.journeys.Phone.still
import com.hyuchia.orbit.journeys.Phone.tapWhenStill
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Links between maps on the build installed, from a fresh install: an idea linked to an idea of another map, from
 * its editor's sheet of maps (the editor a sheet on a phone, a panel beside the map on a tablet); the link followed
 * from the toolbar's button, which says where it goes; and Back, which comes back to the map it was followed from.
 */
@RunWith(AndroidJUnit4::class)
class LinkJourneys {
    @get:Rule
    val captures = CapturesFailures()

    @Before
    fun startFresh() {
        clear()
        start()
        home()
    }

    @Test
    fun anIdeaLinkedToAnotherMapIsFollowedAndBackComesBack() {
        // Another map, from text another app shares with Orbit: its center and two ideas.
        val trip = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, "Trip to Oaxaca\n  Flights\n  Hotels")
        context.startActivity(trip.setClassName(ORBIT, "$ORBIT.MainActivity").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        drawn("Trip to Oaxaca")
        described("Back to your maps").click()

        // The welcome map's center, linked to the trip's flights from its editor.
        openMap(WELCOME_CARD)
        drawn(WELCOME)
        described("Edit $WELCOME").click()
        val editor = shows(By.pkg(ORBIT).scrollable(true).hasDescendant(By.text("Color")), "the editor")

        // On a phone the editor is a sheet, which opens partway up the screen: its handle, dragged to the top, opens
        // it all the way, as people do to reach its sections further down. Beside the map, on a tablet, it has the
        // screen's height already, without a handle.
        forgetWhatWasSeen()

        val handle = By.desc("Drag handle").pkg(ORBIT)
        val dragged = !panelsBesideTheMap()

        if (dragged) {
            val center = described("Drag handle").visibleCenter
            drag(center.x, center.y, center.x, device.displayHeight / 20)
        }

        scrollDownTo(editor, By.textContains("Link to another map").pkg(ORBIT), "the editor's Link to another map")
        tapWhenStill(By.textContains("Link to another map").pkg(ORBIT), "the editor's Link to another map")
        label("Link “👋 $WELCOME” to a map")
        tapWhenStill(By.text("Trip to Oaxaca").pkg(ORBIT), "the trip in the sheet of maps")
        tapWhenStill(By.text("Flights").pkg(ORBIT), "the trip's flights in the sheet")
        label("Goes to Trip to Oaxaca › Flights")

        // A sheet opened all the way goes back down partway with the first Back, as Material's sheets do, and closes
        // with the next.
        if (dragged) {
            val top = centerOf(handle, "the editor's handle").y
            device.pressBack()
            eventually("the editor to go down partway") { centerOf(handle, "the editor's handle").y > top }
            still("the editor to settle partway")
        }

        closeWithBack(By.text("The map's center").pkg(ORBIT), "the editor")

        // The toolbar's button says where the link goes, and goes there: the trip, at its flights.
        described("Go to Trip to Oaxaca › Flights").click()
        drawn("Flights")
        label("Trip to Oaxaca")

        // Back comes back to the welcome map, at its center, which held the link.
        device.pressBack()
        drawn(WELCOME)
        described("Go to Trip to Oaxaca › Flights")
    }
}
