package com.hyuchia.orbit.widget

import android.app.Activity
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProviderInfo
import android.content.ComponentName
import android.content.Intent
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.hyuchia.orbit.OrbitApplication
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File

/**
 * A widget given its map while the store that keeps which map each widget
 * shows refuses to write, as a full phone makes it: its settings say so and
 * stay, to try again or close, rather than closing Orbit or saying the widget
 * shows a map it doesn't.
 */
@RunWith(AndroidJUnit4::class)
@Config(application = OrbitApplication::class, qualifiers = "w411dp-h891dp-port-mdpi")
class WidgetSetupFailureTest {
    @get:Rule
    val compose = createEmptyComposeRule()

    private val app: OrbitApplication get() = ApplicationProvider.getApplicationContext()

    private val widget = 42

    private fun shows(text: String): Boolean = compose.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty()

    /** A widget of Orbit's on the home screen, with two maps to choose from. */
    private fun placed() {
        val info = AppWidgetProviderInfo().apply { provider = ComponentName(app, MapWidgetReceiver::class.java) }
        shadowOf(AppWidgetManager.getInstance(app)).addBoundWidget(widget, info)

        runBlocking {
            app.container.maps.load()
            app.container.maps.create("Garden")
            app.container.maps.create("Trip")
        }
    }

    /** The store's file for the widget's state, made a folder with something in it: nothing can take its place. */
    private fun storeRefuses() {
        val file = File(app.filesDir, "datastore/appWidget-$widget.preferences_pb")
        file.mkdirs()
        File(file, "in the way").writeText("")
    }

    private fun settings(): ActivityScenario<MapWidgetConfigureActivity> {
        val intent = Intent(app, MapWidgetConfigureActivity::class.java).putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, widget)
        return ActivityScenario.launchActivityForResult(intent)
    }

    @Test
    fun `a store that can't be read still offers the maps`() {
        placed()
        storeRefuses()
        val scenario = settings()

        compose.waitUntil(timeoutMillis = 20_000) { shows("Trip") }
        assertNotEquals(Lifecycle.State.DESTROYED, scenario.state)
        scenario.close()
    }

    @Test
    fun `a map the store won't keep leaves the widget's settings open, saying so`() {
        placed()
        val scenario = settings()
        compose.waitUntil(timeoutMillis = 20_000) { shows("Trip") }
        storeRefuses()

        compose.onNodeWithText("Trip").performClick()
        compose.waitUntil(timeoutMillis = 20_000) { shows("couldn't save which map this widget shows") }

        // Still there to try again or close; closed, the widget never says it shows a map it doesn't.
        assertNotEquals(Lifecycle.State.DESTROYED, scenario.state)
        scenario.close()
        assertEquals(Activity.RESULT_CANCELED, scenario.result.resultCode)
    }
}
