package com.hyuchia.orbit.map

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.hyuchia.orbit.data.AppSettings
import com.hyuchia.orbit.page.MapNode
import com.hyuchia.orbit.page.MapState
import com.hyuchia.orbit.theme.LocalAppSettings
import com.hyuchia.orbit.theme.OrbitTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.time.Clock
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId

/**
 * The dates an open outline, idea's details and date editor show change as
 * the clock passes the moments they change at, with nothing else on screen
 * changing: an idea comes due, its reminder's moment goes by, the day ends,
 * and the year turns. The clock is the test's, and only moves when it says.
 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "en-rUS")
class DatesOnScreenTest {
    @get:Rule
    val compose = createComposeRule()

    /** A clock that tells the time it's set to. */
    private class SetClock(var now: Instant) : Clock() {
        override fun getZone(): ZoneId = ZoneId.systemDefault()

        override fun withZone(zone: ZoneId?): Clock = this

        override fun instant(): Instant = now
    }

    private val zone = ZoneId.systemDefault()

    private fun at(text: String): Instant = LocalDateTime.parse(text).atZone(zone).toInstant()

    private fun show(clock: SetClock, content: @Composable () -> Unit) {
        compose.setContent {
            OrbitTheme(dark = false) {
                CompositionLocalProvider(LocalClock provides clock, LocalAppSettings provides AppSettings(reminders = false)) { content() }
            }
        }
    }

    /** Moves the clock on to `time`, and lets the screen's time pass as long. */
    private fun passTo(clock: SetClock, time: String) {
        val then = at(time)
        val passed = then.toEpochMilli() - clock.now.toEpochMilli()
        clock.now = then
        compose.mainClock.advanceTimeBy(passed)
        compose.waitForIdle()
    }

    private fun shows(text: String): Boolean = compose.onAllNodes(hasText(text, substring = true), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()

    @Test
    fun `an open outline says an idea is overdue as it comes due`() {
        val clock = SetClock(at("2026-11-20T07:59:00"))
        val flight = MapNode("flight", "Flight", parentId = "trip", depth = 1, due = "2026-11-20 08:01")
        val ui = MapUi(map = MapState("Trip", listOf(MapNode("trip", "Trip", childCount = 1), flight)))
        val actions = OutlineActions(onDismiss = {}, onFocus = {}, onEdit = {}, onCheck = { _, _ -> }, onDragOut = { _, _ -> false })

        show(clock) { Box(Modifier.width(SidePanelWidth)) { OutlinePanel(ui, sheet = false, MapOutline(), actions) } }
        compose.onNodeWithText("Fri, Nov 20, 8:01 AM", substring = true, useUnmergedTree = true).assertExists()
        assertEquals(false, shows("Overdue"))

        // A minute short of it, nothing changes yet.
        passTo(clock, "2026-11-20T08:00:30")
        assertEquals(false, shows("Overdue"))

        passTo(clock, "2026-11-20T08:01:00")
        compose.onNodeWithText("Overdue: Fri, Nov 20, 8:01 AM", substring = true, useUnmergedTree = true).assertExists()
    }

    @Test
    fun `an idea's details write its date as this year's once the year turns`() {
        val clock = SetClock(at("2026-12-31T23:58:00"))
        val party = MapNode("party", "Party", due = "2027-01-05")

        show(clock) { IdeaFacts(party) }
        compose.onNodeWithText("Tue, Jan 5, 2027", useUnmergedTree = true).assertExists()

        passTo(clock, "2027-01-01T00:00:00")
        compose.onNodeWithText("Tue, Jan 5", useUnmergedTree = true).assertExists()
        assertEquals(false, shows("2027"))
    }

    @Test
    fun `an open date editor follows its reminder's moment, then the day's end`() {
        val clock = SetClock(at("2026-11-20T08:58:00"))
        val call = MapNode("call", "Call the bank", due = "2026-11-20")

        show(clock) { DateEditor(call, onPick = {}, onClear = {}) }
        compose.onNodeWithText("Reminders are off in Settings").assertExists()

        // Its reminder's moment, nine o'clock, gone by: nothing more will come of it today.
        passTo(clock, "2026-11-20T09:00:00")
        assertEquals(false, shows("Reminders are off"))
        assertEquals(false, shows("Overdue"))

        // The day over, and the idea not done.
        passTo(clock, "2026-11-21T00:00:00")
        compose.onNodeWithText("Overdue").assertExists()
    }

    @Test
    fun `the next change is the earliest reminder or end to come, or midnight`() {
        val now = at("2026-11-20T07:00:00")
        val nodes = listOf(
            MapNode("done-later", "Later", due = "2026-11-20 18:00"),
            MapNode("morning", "Morning", due = "2026-11-20 08:01"),
            MapNode("past", "Past", due = "2026-11-19 10:00"),
            MapNode("none", "No date"),
        )

        assertEquals(at("2026-11-20T08:01:00"), nextDateChange(nodes, now, zone))
        // A day without a time reminds at nine on its day.
        assertEquals(at("2026-11-20T09:00:00"), nextDateChange(listOf(MapNode("day", "Day", due = "2026-11-20")), now, zone))
        assertEquals(at("2026-11-21T00:00:00"), nextDateChange(listOf(MapNode("past", "Past", due = "2026-11-19 10:00")), now, zone))
    }
}
