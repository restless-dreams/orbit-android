package com.hyuchia.orbit.present

import com.hyuchia.orbit.map.MapUi
import com.hyuchia.orbit.map.Presentation
import com.hyuchia.orbit.map.PresentationControl
import com.hyuchia.orbit.page.AppTheme
import com.hyuchia.orbit.page.AudienceCommand
import com.hyuchia.orbit.page.PageWords
import com.hyuchia.orbit.page.protocolJson
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** An audience on a TV, over a stand-in for the Cast session's channel, on one thread as on the phone's main one. */
class CastAudienceTest {
    private val main = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
    private val scope = CoroutineScope(SupervisorJob() + main)
    private val words = PageWords.from("en") { "" }
    private val theme = AppTheme(dark = false, tokens = emptyMap())

    /** The TV's end of the channel: everything sent to it, in order, but what Cast says didn't reach it. */
    private class Tv : TvChannel {
        val sent = CopyOnWriteArrayList<String>()

        /** Whether what's sent now doesn't reach the TV, as on a Wi-Fi that drops it: Cast says so, with this status. */
        @Volatile
        var failing: Int? = null

        override val name: String = "Living room TV"

        /** Whether Cast says what didn't reach the TV only later, as it does once the message has had its time to go. */
        @Volatile
        var late = false

        /** What Cast will say didn't reach the TV, when it's [late]. */
        private val unheard = CopyOnWriteArrayList<() -> Unit>()

        /** Whether the phone is connected to the TV: not while Cast has the session suspended, as on a Wi-Fi that drops for a moment. */
        @Volatile
        override var connected = true

        /** Whether Cast has the session suspended, as on a Wi-Fi that drops for a moment, rather than ended. */
        @Volatile
        override var suspended = false

        /** What runs as Cast resumes the session it suspended. */
        val reconnected = CopyOnWriteArrayList<() -> Unit>()

        override fun whenReconnected(action: () -> Unit) {
            reconnected += action
        }

        /** Cast suspends the session, as on a Wi-Fi that drops for a moment. */
        fun suspend() {
            connected = false
            suspended = true
        }

        /** Cast resumes the session it suspended. */
        fun resume() {
            connected = true
            suspended = false
            val waiting = reconnected.toList()
            reconnected.clear()
            waiting.forEach { it() }
        }

        /** How many times the phone stopped casting to the TV. */
        @Volatile
        var disconnected = 0

        override fun send(message: String, failed: (Int) -> Unit) {
            val status = failing

            if (status == null) {
                sent += message
            } else if (late) {
                unheard += { failed(status) }
            } else {
                failed(status)
            }
        }

        override fun listen(listener: ((String) -> Unit)?) = Unit

        override fun disconnect() {
            disconnected += 1
        }

        /** Cast says, now, what didn't reach the TV. */
        fun sayUnheard() {
            val said = unheard.toList()
            unheard.clear()
            said.forEach { it() }
        }

        /** What the TV heard, by type, and a map's text where one came. */
        fun heard(): List<String> = sent.map { message ->
            val json = protocolJson.parseToJsonElement(message).jsonObject
            val type = (json["type"] as JsonPrimitive).content
            (json["markdown"] as? JsonPrimitive)?.let { "$type ${it.content}" } ?: type
        }
    }

    @After
    fun stop() {
        scope.cancel()
        main.close()
    }

    /** Waits up to five seconds for `condition`. */
    private fun eventually(condition: () -> Boolean): Boolean {
        val until = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)

        while (System.nanoTime() < until) {
            if (condition()) {
                return true
            }

            Thread.sleep(10)
        }

        return condition()
    }

    @Test
    fun `the TV hears the end at once, even while a map is still on its way and the screen's work stops with it`() = runBlocking<Unit> {
        val tv = Tv()
        val shrinking = CountDownLatch(1)
        val shrunk = CountDownLatch(1)

        val audience = withContext(main) {
            CastAudience(tv, scope, words) { markdown ->
                if (markdown.contains("Museums")) {
                    shrinking.countDown()
                    shrunk.await()
                }

                markdown
            }
        }

        audience.send(AudienceCommand.Show("# Trip", theme))
        audience.send(AudienceCommand.Step("trip", 0, 1))
        assertTrue(eventually { tv.heard().size == 4 })
        // A map whose pictures take a while to shrink, then the presentation ends: the screen closes its audience, and its work stops.
        audience.send(AudienceCommand.Show("# Museums", theme))
        assertTrue(shrinking.await(5, TimeUnit.SECONDS))

        withContext(main) {
            audience.close()
            scope.cancel()
        }

        shrunk.countDown()
        Thread.sleep(200)
        assertEquals(listOf("hello", "language", "show # Trip", "step", "end"), tv.heard())
    }

    @Test
    fun `an end goes to the TV at once, a map still being made ready never after it, and the TV stays for the next presentation`() = runBlocking<Unit> {
        val tv = Tv()
        val shrinking = CountDownLatch(1)
        val shrunk = CountDownLatch(1)

        val audience = withContext(main) {
            CastAudience(tv, scope, words) { markdown ->
                if (markdown.contains("Journal")) {
                    shrinking.countDown()
                    shrunk.await()
                }

                markdown
            }
        }

        withContext(main) { audience.send(AudienceCommand.Show("# Trip", theme)) }
        assertTrue(eventually { tv.heard().size == 3 })

        // A private map whose pictures take a while to shrink, and it locks: the presentation stops, its screen stays.
        withContext(main) {
            audience.send(AudienceCommand.Show("# Journal", theme))
            audience.send(AudienceCommand.Step("journal", 0, 1))
        }

        assertTrue(shrinking.await(5, TimeUnit.SECONDS))
        withContext(main) { audience.send(AudienceCommand.End) }
        assertEquals(listOf("hello", "language", "show # Trip", "end"), tv.heard())

        // What was made ready meanwhile, and the step behind it, never go.
        shrunk.countDown()
        Thread.sleep(200)
        assertEquals(listOf("hello", "language", "show # Trip", "end"), tv.heard())

        // Still connected, the TV shows the next presentation.
        withContext(main) { audience.send(AudienceCommand.Show("# Garden", theme)) }
        assertTrue(eventually { tv.heard().size == 5 })
        assertEquals(listOf("hello", "language", "show # Trip", "end", "show # Garden"), tv.heard())
    }

    @Test
    fun `an end as soon as the TV is there still comes after the hello`() = runBlocking<Unit> {
        val tv = Tv()

        withContext(main) {
            CastAudience(tv, scope, words) { it }.send(AudienceCommand.End)
        }

        assertTrue(eventually { tv.heard().size == 3 })
        assertEquals(listOf("hello", "language", "end"), tv.heard())
    }

    @Test
    fun `a message that doesn't reach the TV is said, and sending the presentation again mends it`() = runBlocking<Unit> {
        val tv = Tv()
        val audience = withContext(main) { CastAudience(tv, scope, words) { it } }
        withContext(main) { audience.send(AudienceCommand.Show("# Trip", theme)) }
        assertTrue(eventually { tv.heard().size == 3 })
        assertNull(audience.trouble.value)

        // A step the Wi-Fi drops: Cast says it didn't go (a network error, 7), and the presenter hears it.
        tv.failing = 7
        withContext(main) { audience.send(AudienceCommand.Step("lisbon", 1, 3)) }
        assertTrue(eventually { audience.trouble.value == ScreenTrouble.Missed })
        assertEquals(listOf("hello", "language", "show # Trip"), tv.heard())

        // Back on the network, the presentation goes to the TV again, the hello and language first.
        tv.failing = null

        withContext(main) {
            audience.loadAgain()
            audience.send(AudienceCommand.Show("# Trip", theme))
            audience.send(AudienceCommand.Step("lisbon", 1, 3))
        }

        assertTrue(eventually { tv.heard().size == 7 })
        assertEquals(listOf("hello", "language", "show # Trip", "hello", "language", "show # Trip", "step"), tv.heard())
        assertNull(audience.trouble.value)
    }

    @Test
    fun `once the presentation is over on the TV, what doesn't reach it is no trouble`() = runBlocking<Unit> {
        val tv = Tv()
        val audience = withContext(main) { CastAudience(tv, scope, words) { it } }
        assertTrue(eventually { tv.heard().size == 2 })
        // The TV went away: the session's last messages can't reach it.
        tv.failing = 15

        withContext(main) {
            audience.close()
            scope.cancel()
        }

        assertNull(audience.trouble.value)
    }

    /** A private map presented on the TV, as `control` presents it, with the audience on it caught up. */
    private suspend fun presenting(tv: Tv): Triple<PresentationControl, MutableStateFlow<MapUi>, CastAudience> {
        val ui = MutableStateFlow(MapUi(presentation = Presentation(listOf("journal", "lisbon"), 0, startedAt = 0)))
        val control = PresentationControl(scope, ui, clock = { 0 }, focus = {}, map = { presentation -> AudienceCommand.Show("# Journal\n- Lisbon", theme, focus = presentation.current) })
        val audience = withContext(main) { CastAudience(tv, scope, words) { it } }

        withContext(main) {
            control.begin(0)
            control.setScreen(audience)
        }

        assertTrue(eventually { tv.heard().size == 4 })
        assertEquals(listOf("hello", "language", "show # Journal\n- Lisbon", "step"), tv.heard())
        return Triple(control, ui, audience)
    }

    /** The private map locks, as the map's view model stops its presentation and the presentation's screen goes, closing its audience. */
    private suspend fun lock(control: PresentationControl, ui: MutableStateFlow<MapUi>, audience: CastAudience) = withContext(main) {
        control.stop()
        ui.value = ui.value.copy(presentation = null)
        audience.close()
        control.setScreen(null)
    }

    @Test
    fun `a private map that locks as neither of the presentation's ends reaches the TV stops the casting, so the TV can't go on showing it`() = runBlocking<Unit> {
        val tv = Tv()
        val (control, ui, audience) = presenting(tv)
        // The Wi-Fi drops both ends, and Cast says so only after the presentation's screen has gone.
        tv.failing = 7
        tv.late = true
        lock(control, ui, audience)
        assertEquals(0, tv.disconnected)

        withContext(main) { tv.sayUnheard() }
        assertEquals(1, tv.disconnected)
        assertEquals(listOf("hello", "language", "show # Journal\n- Lisbon", "step"), tv.heard())
    }

    @Test
    fun `a TV that hears the presentation's end stays connected for the next one`() = runBlocking<Unit> {
        val tv = Tv()
        val (control, ui, audience) = presenting(tv)
        lock(control, ui, audience)
        assertTrue(eventually { tv.heard().size == 6 })
        assertEquals(listOf("hello", "language", "show # Journal\n- Lisbon", "step", "end", "end"), tv.heard())
        assertEquals(0, tv.disconnected)
    }

    @Test
    fun `a private map that locks with the screen off stops the casting as its end doesn't reach the TV, before the phone is woken`() = runBlocking<Unit> {
        val tv = Tv()
        val (control, ui, _) = presenting(tv)
        tv.failing = 7
        tv.late = true

        // The screen went off and the map locked: the presentation stops, but its screen, stopped, closes its audience only once the phone is woken.
        withContext(main) {
            control.stop()
            ui.value = ui.value.copy(presentation = null)
            tv.sayUnheard()
        }

        assertEquals(1, tv.disconnected)
        assertEquals(listOf("hello", "language", "show # Journal\n- Lisbon", "step"), tv.heard())
    }

    @Test
    fun `an end that doesn't reach a TV Cast has suspended keeps the casting, and goes again as the session resumes`() = runBlocking<Unit> {
        val tv = Tv()
        val (control, ui, audience) = presenting(tv)
        // A private map locks with the screen off during a Wi-Fi that drops for a moment: Cast suspends the session, and both ends can't go.
        tv.failing = 7
        tv.late = true
        tv.suspend()
        lock(control, ui, audience)
        withContext(main) { tv.sayUnheard() }
        assertEquals(0, tv.disconnected)

        // Back on the Wi-Fi, Cast resumes the session: the TV, which may still show the map, hears the end once, and the phone still casts to it.
        tv.failing = null
        withContext(main) { tv.resume() }
        assertEquals(listOf("hello", "language", "show # Journal\n- Lisbon", "step", "end"), tv.heard())
        assertEquals(0, tv.disconnected)
    }

    @Test
    fun `an end that doesn't reach a TV whose session has ended owes it nothing`() = runBlocking<Unit> {
        val tv = Tv()
        val (control, ui, audience) = presenting(tv)
        // The presenter stops casting, or the TV goes: Cast ends the session, and the presentation's ends fail with it.
        tv.connected = false
        tv.failing = 17
        lock(control, ui, audience)
        assertTrue(tv.reconnected.isEmpty())
        assertEquals(0, tv.disconnected)
    }

    @Test
    fun `an end owed to a TV Cast resumed that doesn't reach it either stops the casting`() = runBlocking<Unit> {
        val tv = Tv()
        val (control, ui, audience) = presenting(tv)
        tv.failing = 7
        tv.late = true
        tv.suspend()
        lock(control, ui, audience)
        withContext(main) { tv.sayUnheard() }

        withContext(main) {
            tv.resume()
            tv.sayUnheard()
        }

        assertEquals(1, tv.disconnected)
        assertEquals(listOf("hello", "language", "show # Journal\n- Lisbon", "step"), tv.heard())
    }

    @Test
    fun `a map whose pictures can't be read reaches the TV without them, and the presentation goes on`() = runBlocking<Unit> {
        val tv = Tv()
        val audience = withContext(main) { CastAudience(tv, scope, words) { markdown -> if (markdown.contains("gone")) throw IOException("gone") else "$markdown, pictures inside" } }
        audience.send(AudienceCommand.Show("# Trip ![](media/gone.jpg)", theme))
        audience.send(AudienceCommand.Step("trip", 0, 2))
        audience.send(AudienceCommand.Show("# Trip ![](media/here.jpg)", theme))
        assertTrue(eventually { tv.heard().size == 5 })
        assertEquals(listOf("hello", "language", "show # Trip ![](media/gone.jpg)", "step", "show # Trip ![](media/here.jpg), pictures inside"), tv.heard())
    }
}
