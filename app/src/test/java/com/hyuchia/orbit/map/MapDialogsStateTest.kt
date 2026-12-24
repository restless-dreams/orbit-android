package com.hyuchia.orbit.map

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.hyuchia.orbit.page.MapNode
import com.hyuchia.orbit.page.MapState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * What the map's screen has open over itself: the date being picked and the
 * question about notifications survive a screen made again, and what's open
 * for an idea that's gone, or a goal that's no goal now, closes with it, so
 * nothing unseen keeps the map from making room for the keyboard.
 */
@RunWith(AndroidJUnit4::class)
class MapDialogsStateTest {
    @get:Rule
    val compose = createComposeRule()

    private val restoration = StateRestorationTester(compose)

    private val savings = MapNode("savings", "Savings", parentId = "plans", depth = 1, type = "goal")
    private val trip = MapNode("trip", "Trip", parentId = "plans", depth = 1, due = "2026-11-20")

    private fun ui(vararg ideas: MapNode): MapUi = MapUi(map = MapState("Plans", listOf(MapNode("plans", "Plans", childCount = ideas.size)) + ideas))

    @Test
    fun `the date being picked, and the question about notifications, survive a screen made again`() {
        lateinit var dialogs: MapDialogsState
        restoration.setContent { dialogs = rememberMapDialogs() }

        compose.runOnIdle {
            dialogs.pickingDate = DatePick("trip", DatePart.Time)
            dialogs.askingNotifications = true
        }

        restoration.emulateSavedInstanceStateRestore()

        compose.runOnIdle {
            assertEquals(DatePick("trip", DatePart.Time), dialogs.pickingDate)
            assertTrue(dialogs.askingNotifications)
            // Another idea's day picked instead, then the question answered.
            dialogs.pickingDate = DatePick("flight", DatePart.Day)
            dialogs.askingNotifications = false
        }

        restoration.emulateSavedInstanceStateRestore()

        compose.runOnIdle {
            assertEquals(DatePick("flight", DatePart.Day), dialogs.pickingDate)
            assertFalse(dialogs.askingNotifications)
            // Cancelled.
            dialogs.pickingDate = null
        }

        restoration.emulateSavedInstanceStateRestore()
        compose.runOnIdle { assertNull(dialogs.pickingDate) }
    }

    @Test
    fun `a goal that's no goal now closes its amount, and the map makes room for the keyboard again`() {
        var ui by mutableStateOf(ui(savings, trip))
        lateinit var dialogs: MapDialogsState

        compose.setContent {
            dialogs = rememberMapDialogs()
            ForgetGone(ui, dialogs)
        }

        compose.runOnIdle {
            dialogs.changingGoal = "savings"
            dialogs.goalChange = GoalChange.Add
        }

        compose.runOnIdle { assertFalse(mapLayout(400.dp, 800.dp, ui, dialogs.fieldOver).roomForKeyboard) }

        // Its kind changed elsewhere, as by its text in the editor: the amount's dialog shows no more.
        ui = ui(savings.copy(type = null), trip)

        compose.runOnIdle {
            assertNull(dialogs.changingGoal)
            assertNull(dialogs.goalChange)
            assertFalse(dialogs.fieldOver)
            assertTrue(mapLayout(400.dp, 800.dp, ui, dialogs.fieldOver).roomForKeyboard)
        }
    }

    @Test
    fun `an idea taken off the map closes what was open for it`() {
        var ui by mutableStateOf(ui(savings, trip))
        lateinit var dialogs: MapDialogsState

        compose.setContent {
            dialogs = rememberMapDialogs()
            ForgetGone(ui, dialogs)
        }

        compose.runOnIdle {
            dialogs.pickingDate = DatePick("trip", DatePart.Day)
            dialogs.pickingIcon = "trip"
            dialogs.pickingColor = "trip"
            dialogs.linkingToMap = "trip"
            dialogs.changingGoal = "savings"
            dialogs.goalChange = GoalChange.Paid
        }

        // The trip taken off, as by Undo or on another device: only the savings' amount stays open.
        ui = ui(savings)

        compose.runOnIdle {
            assertNull(dialogs.pickingDate)
            assertNull(dialogs.pickingIcon)
            assertNull(dialogs.pickingColor)
            assertNull(dialogs.linkingToMap)
            assertEquals("savings", dialogs.changingGoal)
        }

        ui = ui()
        compose.runOnIdle { assertFalse(dialogs.fieldOver) }
    }

    @Test
    fun `a screen made again keeps what's open until its map is read`() {
        var ui by mutableStateOf(MapUi())
        lateinit var dialogs: MapDialogsState

        compose.setContent {
            dialogs = rememberMapDialogs()
            ForgetGone(ui, dialogs)
        }

        compose.runOnIdle { dialogs.pickingDate = DatePick("trip", DatePart.Time) }
        compose.runOnIdle { assertEquals(DatePick("trip", DatePart.Time), dialogs.pickingDate) }

        ui = ui(savings, trip)
        compose.runOnIdle { assertEquals(DatePick("trip", DatePart.Time), dialogs.pickingDate) }
    }
}
