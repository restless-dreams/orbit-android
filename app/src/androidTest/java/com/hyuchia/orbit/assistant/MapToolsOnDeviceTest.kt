package com.hyuchia.orbit.assistant

import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.hyuchia.orbit.CapturesFailures
import com.hyuchia.orbit.MainActivity
import com.hyuchia.orbit.OnDevice.addMap
import com.hyuchia.orbit.OnDevice.app
import com.hyuchia.orbit.OnDevice.deleteMap
import com.hyuchia.orbit.OnDevice.eventually
import com.hyuchia.orbit.OnDevice.mapDrawn
import com.hyuchia.orbit.OnDevice.mapHolds
import com.hyuchia.orbit.OnDevice.mapPage
import com.hyuchia.orbit.OnDevice.mapText
import com.hyuchia.orbit.OnDevice.openMap
import com.hyuchia.orbit.data.VersionReason
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.Timeout
import org.junit.runner.RunWith

private const val TITLE = "Oaxaca"

private const val MAP = "# $TITLE\n\n## Food\n\n- Tlayudas\n\n## Markets\n"

/**
 * Orbit's map tools for the assistant on the phone's own WebView: a call on the map on screen goes through the
 * map's page, where the new ideas fly out and are saved to the map's file, with the map as it was kept first in
 * its history; and show_node flies the map to an idea. The engine runs them as these do, through the app's
 * MapTools, with a turn on the map.
 */
@RunWith(AndroidJUnit4::class)
class MapToolsOnDeviceTest {
    @get:Rule
    val captures = CapturesFailures()

    /** A test that waits for something that never comes fails, rather than holding up the rest. */
    @get:Rule
    val timeout: Timeout = Timeout.seconds(300)

    private lateinit var id: String
    private var scenario: ActivityScenario<MainActivity>? = null

    @Before
    fun addTheMap() {
        id = addMap(MAP)
    }

    @After
    fun removeTheMap() {
        scenario?.close()
        deleteMap(id)
    }

    /** A turn on the map, as the engine gives one. */
    private inner class Turn : ToolCallContext {
        override val place = TurnPlace(id, null, null)
        override val allowances = Allowances(readOtherMaps = false, changeOtherMaps = false, web = false, privateMaps = false)
        val versions = TurnVersions(app.mapTools::keepVersion)

        override suspend fun beforeChanging(mapId: String): BeforeChange = versions.beforeChanging(mapId)

        override fun touched(mapId: String, changed: Boolean, private: Boolean) = Unit

        override fun seen(address: String): Boolean = false

        fun run(name: String, vararg fields: Pair<String, String>): ToolOutcome = runBlocking {
            app.mapTools.tools(place, allowances).first { it.definition.name == name }.run(JsonObject(fields.associate { (key, value) -> key to JsonPrimitive(value) }), this@Turn)
        }
    }

    @Test
    fun ideasTheAssistantAddsFlyOutOnTheMapAndAreSavedWithTheMapAsItWasKeptFirst() {
        val opened = openMap(id).also { scenario = it }
        val page = opened.mapPage()
        mapDrawn(page, TITLE)
        val turn = Turn()

        val added = turn.run("add_nodes", "parent_id" to "markets", "outline" to "- Benito Juárez\n- 20 de Noviembre")

        assertTrue(added.text, added.ok)
        assertEquals(listOf("benito-juarez", "20-de-noviembre"), added.step.nodeIds)
        eventually("the new ideas on the map") { mapHolds(page, "Benito Juárez") && mapHolds(page, "20 de Noviembre") }
        eventually("the new ideas saved to the map's file") { "- 20 de Noviembre" in mapText(id) }
        // The change names the text it was made on, the map as it was, so the turn's Undo can tell whether it's still unbroken.
        assertEquals(listOf(MapChange(id, revisionOf(mapText(id)), before = revisionOf(MAP))), added.changes)

        // The map as it was is in its history, before the assistant's changes.
        val before = runBlocking { app.maps.versions(id) }.single { it.reason == VersionReason.Assistant }
        assertEquals(MAP, runBlocking { app.maps.readVersion(id, before.time) })

        val shown = turn.run(SHOW_NODE, "node_id" to "tlayudas")

        assertTrue(shown.text, shown.ok)
        mapDrawn(page, "Tlayudas")
    }
}
