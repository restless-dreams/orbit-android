package com.hyuchia.orbit.journeys

import android.content.Intent
import androidx.core.content.FileProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.uiautomator.By
import com.hyuchia.orbit.journeys.Orbit.ADD_TO
import com.hyuchia.orbit.journeys.Orbit.clear
import com.hyuchia.orbit.journeys.Orbit.described
import com.hyuchia.orbit.journeys.Orbit.drawn
import com.hyuchia.orbit.journeys.Orbit.home
import com.hyuchia.orbit.journeys.Orbit.label
import com.hyuchia.orbit.journeys.Orbit.start
import com.hyuchia.orbit.journeys.Orbit.stopInTheBackground
import com.hyuchia.orbit.journeys.Phone.context
import com.hyuchia.orbit.journeys.Phone.device
import com.hyuchia.orbit.journeys.Phone.eventually
import com.hyuchia.orbit.journeys.Phone.gone
import com.hyuchia.orbit.journeys.Phone.onThePage
import com.hyuchia.orbit.journeys.Phone.orbitProcess
import com.hyuchia.orbit.journeys.Phone.shell
import com.hyuchia.orbit.journeys.Phone.shows
import org.junit.Assert.assertNotEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit

/**
 * A reminder tapped once Android has stopped Orbit's process in the background, its task kept for it to come back
 * to: Orbit comes back in a new process, and its map opens at the idea.
 */
@RunWith(AndroidJUnit4::class)
class ReminderJourney {
    @get:Rule
    val captures = CapturesFailures { shell("cmd statusbar collapse") }

    @Before
    fun startFresh() {
        clear()
        shell("pm grant $ORBIT android.permission.POST_NOTIFICATIONS")
        start()
        home()
    }

    @Test
    fun aReminderTappedAfterAndroidStoppedOrbitOpensItsIdea() {
        // An idea due in a minute or two, in a map opened with Orbit: its reminder is seen before its moment, so it comes.
        val due = LocalDateTime.now().truncatedTo(ChronoUnit.MINUTES).plusMinutes(2)
        val text = "# Trip\n\n## Book the flights <!-- orbit due: \"${due.format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm"))}\" -->\n"

        val file = File(context.cacheDir, "handed/trip.md").apply {
            parentFile?.mkdirs()
            writeText(text)
        }

        val address = FileProvider.getUriForFile(context, "${context.packageName}.files", file)
        context.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(address, "text/markdown").setClassName(ORBIT, "$ORBIT.MainActivity").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK))
        drawn("Trip")

        // Its moment comes; Orbit started again then rings what came meanwhile, as its alarm would within minutes.
        val moment = due.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
        eventually("the reminder's moment", timeout = 4 * 60_000L) { System.currentTimeMillis() >= moment }
        stopInTheBackground()
        start()
        drawn("Trip")

        device.openNotification()
        shows(By.textContains("Book the flights"), "the reminder's notification")
        shell("cmd statusbar collapse")

        // Back on Home, away, and stopped as Android does to free memory, then the reminder tapped.
        // Once the reminder's own heads-up, over the top bar, has gone.
        gone(By.textContains("Book the flights").pkg("com.android.systemui"), "the reminder's heads-up")
        described("Back to your maps").click()
        home()
        // The map closed, not only Home beside it, as on a tablet: nothing of its page shows.
        eventually("the map to close") { onThePage("$ADD_TO Trip") == null && onThePage("$ADD_TO Book the flights") == null }
        val before = stopInTheBackground()
        device.openNotification()
        shows(By.textContains("Book the flights"), "the reminder's notification").click()

        // Its map opens, at the idea: the idea in the middle, the map's title above, and the toolbar's buttons for the
        // idea, which are the whole map's until it has flown to one.
        drawn("Book the flights")
        label("Trip")
        described("Edit Book the flights")
        assertNotEquals(before, orbitProcess())
    }
}
