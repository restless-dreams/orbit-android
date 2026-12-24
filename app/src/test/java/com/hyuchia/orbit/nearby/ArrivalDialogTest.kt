package com.hyuchia.orbit.nearby

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.hyuchia.orbit.OrbitApplication
import com.hyuchia.orbit.data.MapBundle
import com.hyuchia.orbit.data.MediaSummary
import com.hyuchia.orbit.theme.OrbitTheme
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** What the dialog for a map arriving from another device says of it, while private maps hide and once they show. */
@RunWith(AndroidJUnit4::class)
@Config(application = OrbitApplication::class, qualifiers = "en-rUS")
class ArrivalDialogTest {
    @get:Rule
    val compose = createComposeRule()

    private fun shows(text: String): Boolean = compose.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty()

    @Test
    fun `while private maps hide, no map asked about as new says its name, another version of a private one or not`() {
        val journal = MapBundle("# Dream journal\n- Flying\n", "Dream journal", emptyMap(), "an-identity", null, null, media = MediaSummary(pictures = 2))
        var alreadyHere by mutableStateOf(true)
        var hidden by mutableStateOf(true)
        var concealed by mutableStateOf(true)

        compose.setContent {
            OrbitTheme(dark = false) {
                ArrivalDialog("Ana", journal, alreadyHere = alreadyHere, hidden = hidden, concealed = concealed) {}
            }
        }

        // Another version of a private map, while they hide: asked about as a new map, by what comes with it alone.
        compose.waitUntil(10_000) { shows("Ana sent you a map") }
        assertTrue(shows("It comes with 2 pictures."))
        assertFalse(shows("Dream journal"))

        // A new map, while they hide, looks just the same.
        alreadyHere = false
        hidden = false
        compose.waitForIdle()
        assertTrue(shows("Ana sent you a map"))
        assertTrue(shows("It comes with 2 pictures."))
        assertFalse(shows("Dream journal"))

        // Once they show, a new map says its name, and so does another version of one here.
        concealed = false
        compose.waitUntil(10_000) { shows("“Dream journal” with 2 pictures.") }
        alreadyHere = true
        compose.waitUntil(10_000) { shows("A newer “Dream journal” from Ana") }
    }
}
