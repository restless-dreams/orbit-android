package com.hyuchia.orbit.reminders

import com.hyuchia.orbit.data.MapMetadata
import com.hyuchia.orbit.data.MapOutline
import com.hyuchia.orbit.data.MapSummary
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId

/**
 * Reminders as they come, with a clock, alarms and notifications of the
 * test's own: once each, at their moment or as the phone starts again, never
 * for a date first seen after its moment, a done idea or a map that's gone,
 * and only while they're on.
 */
class RemindersTest {
    private val folder: File = Files.createTempDirectory("orbit-reminders").toFile()
    private val file = File(folder, "reminders.json")
    private var zone: ZoneId = ZoneId.of("America/Mexico_City")
    private var now: Long = at("2026-11-18T08:00")

    /** The next alarm set, or null once cancelled. */
    private var alarm: Long? = null

    /** What showed, as "map: idea", in order. */
    private val shown = mutableListOf<String>()

    private val shownReminders = mutableListOf<Reminder>()

    /** Whether Android shows Orbit's reminders: not while its notifications, or its reminders' own, are off. */
    private var showing = true

    /** The maps whose reminders showing were made to say nothing of them, as each reading of the maps asked. */
    private val keptPrivate = mutableListOf<Pair<Set<String>, List<Reminder>>>()

    /** How many times each map's text was read. */
    private val reads = mutableMapOf<String, Int>()

    private val texts = mutableMapOf(
        "trip" to """
            # Trip
            ## Book the flights <!-- orbit due: "2026-11-18 18:30" -->
            ## Pack the bags <!-- orbit due: 2026-11-19 -->
            ## Visa photos <!-- orbit due: 2026-11-16 -->
            - [x] Insurance <!-- orbit due: 2026-11-20 -->
        """.trimIndent(),
    )

    private val reminders = Reminders(
        file,
        alarms = object : ReminderAlarms {
            override fun set(at: Long) {
                alarm = at
            }

            override fun cancel() {
                alarm = null
            }
        },
        notices = object : ReminderNotices {
            override fun post(reminder: Reminder, at: Instant): Boolean {
                if (!showing) {
                    return false
                }

                shown += "${reminder.mapTitle}: ${reminder.idea}"
                shownReminders += reminder
                return true
            }

            override fun keepPrivate(private: Set<String>, reminders: List<Reminder>) {
                keptPrivate += private to reminders
            }
        },
        clock = { now },
        zone = { zone },
    )

    @After
    fun cleanUp() {
        folder.deleteRecursively()
    }

    private fun at(local: String): Long = LocalDateTime.parse(local).atZone(zone).toInstant().toEpochMilli()

    private fun quoted(text: String): String = JsonPrimitive(text).toString()

    private fun reminderJson(reminder: Reminder): String =
        """{"mapId":"${reminder.mapId}","mapTitle":"${reminder.mapTitle}","private":false,"idea":"${reminder.idea}","path":${reminder.path},"due":"${reminder.due}"}"""

    private fun map(id: String, title: String = id.replaceFirstChar(Char::titlecase), private: Boolean = false, key: String = texts[id].hashCode().toString(), unreadable: Boolean = false) =
        MapSummary(id, MapOutline(title, 0, 0), modified = 0, metadata = MapMetadata(isPrivate = private), searchText = "", contentKey = key, unreadable = unreadable)

    private suspend fun follow(vararg maps: MapSummary, on: Boolean = true, showWaiting: Boolean = false) =
        reminders.follow(maps.toList(), { id -> reads.merge(id, 1, Int::plus); texts[id] }, on, showWaiting)

    @Test
    fun `a date reminds when it comes, once, and the next one is set`() = runTest {
        follow(map("trip"))
        // Seen now, before the moment: the flights at 18:30 today come first.
        assertEquals(emptyList<String>(), shown)
        assertEquals(at("2026-11-18T18:30"), alarm)

        now = at("2026-11-18T18:31")
        reminders.ring(on = true)
        assertEquals(listOf("Trip: Book the flights"), shown)
        // A date alone reminds at 9:00 on its day.
        assertEquals(at("2026-11-19T09:00"), alarm)

        // The other alarm, or a restart, rings again: nothing comes twice.
        reminders.ring(on = true)
        assertEquals(listOf("Trip: Book the flights"), shown)

        now = at("2026-11-19T09:04")
        reminders.ring(on = true)
        assertEquals(listOf("Trip: Book the flights", "Trip: Pack the bags"), shown)
        // Done ideas don't remind, and the past ones are past: nothing more to set.
        assertNull(alarm)
    }

    @Test
    fun `a reminder whose moment passed while the phone was off comes as it starts again`() = runTest {
        follow(map("trip"))
        now = at("2026-11-19T10:30")
        reminders.ring(on = true)
        assertEquals(listOf("Trip: Book the flights", "Trip: Pack the bags"), shown)
    }

    @Test
    fun `a date first seen after its moment never comes`() = runTest {
        // A date set in the past, or a map arriving with past dates: the visa photos (the 16th) never remind.
        follow(map("trip"))
        texts["trip"] = texts.getValue("trip") + "\n## Call the embassy <!-- orbit due: \"2026-11-18 07:00\" -->"
        now = at("2026-11-18T08:30")
        follow(map("trip"))
        reminders.ring(on = true)
        assertEquals(emptyList<String>(), shown)
    }

    @Test
    fun `a changed date is a new reminder, and a map read again only when its text changes`() = runTest {
        follow(map("trip"))
        follow(map("trip"))
        assertEquals(1, reads["trip"])

        texts["trip"] = texts.getValue("trip").replace("2026-11-18 18:30", "2026-11-18 12:00")
        follow(map("trip"))
        assertEquals(2, reads["trip"])
        assertEquals(at("2026-11-18T12:00"), alarm)
    }

    @Test
    fun `a map that can't be read just now keeps its reminders, and is read again next time`() = runTest {
        follow(map("trip"))
        val text = texts.remove("trip")
        follow(map("trip", key = "changed"))
        assertEquals(at("2026-11-18T18:30"), alarm)

        texts["trip"] = text.orEmpty().replace("2026-11-18 18:30", "2026-11-18 12:00")
        follow(map("trip", key = "changed"))
        assertEquals(3, reads["trip"])
        assertEquals(at("2026-11-18T12:00"), alarm)
    }

    @Test
    fun `a private map's reminder is marked private, and its title comes from the map's details as they are now`() = runTest {
        follow(map("trip", private = true))
        now = at("2026-11-18T18:30")
        reminders.ring(on = true)
        assertEquals(listOf(true), shownReminders.map { it.private })

        // Made private later, without its text changing: its next reminder is private too.
        shownReminders.clear()
        follow(map("trip", title = "Lisbon", private = false))
        follow(map("trip", title = "Lisbon", private = true))
        now = at("2026-11-19T09:00")
        reminders.ring(on = true)
        assertEquals(listOf(true), shownReminders.map { it.private })
        assertEquals("Lisbon", shownReminders.single().mapTitle)
    }

    @Test
    fun `a map that's gone, or can't be read, reminds of nothing`() = runTest {
        follow(map("trip"))
        follow()
        assertNull(alarm)

        follow(map("trip", unreadable = true))
        now = at("2026-11-19T10:00")
        reminders.ring(on = true)
        assertEquals(emptyList<String>(), shown)
    }

    @Test
    fun `turned off, none come, and turned on again, only those still to come`() = runTest {
        follow(map("trip"), on = false)
        assertNull(alarm)

        now = at("2026-11-18T20:00")
        reminders.ring(on = false)
        assertEquals(emptyList<String>(), shown)

        // The flights came while reminders were off: they stay away.
        follow(map("trip"), on = true)
        assertEquals(emptyList<String>(), shown)
        assertEquals(at("2026-11-19T09:00"), alarm)
    }

    @Test
    fun `a date is local time, so in a new time zone it reminds at that zone's hour`() = runTest {
        follow(map("trip"))
        // Flown to Madrid, landing at four in the afternoon there: the flights' 18:30 is Madrid's now.
        zone = ZoneId.of("Europe/Madrid")
        now = LocalDateTime.parse("2026-11-18T16:00").atZone(zone).toInstant().toEpochMilli()
        reminders.ring(on = true)
        assertEquals(LocalDateTime.parse("2026-11-18T18:30").atZone(zone).toInstant().toEpochMilli(), alarm)
    }

    @Test
    fun `a reminder already delivered doesn't come again after traveling west`() = runTest {
        zone = ZoneId.of("Europe/Madrid")
        now = at("2026-11-18T08:00")
        follow(map("trip"))
        now = at("2026-11-18T18:31")
        reminders.ring(on = true)
        assertEquals(listOf("Trip: Book the flights"), shown)

        zone = ZoneId.of("America/Mexico_City")
        reminders.ring(on = true)
        now = at("2026-11-18T18:30")
        reminders.ring(on = true)

        assertEquals(listOf("Trip: Book the flights"), shown)
    }

    @Test
    fun `a reminder not delivered yet still comes after traveling east`() = runTest {
        follow(map("trip"))
        now = at("2026-11-18T12:00")
        reminders.ring(on = true)
        assertEquals(emptyList<String>(), shown)

        zone = ZoneId.of("Europe/Madrid")
        now = at("2026-11-18T19:00")
        reminders.ring(on = true)

        assertEquals(listOf("Trip: Book the flights"), shown)
    }

    @Test
    fun `a reminder that came stays come through any time zone, back and forth, and a restart`() = runTest {
        follow(map("trip"))
        now = at("2026-11-18T18:31")
        reminders.ring(on = true)
        assertEquals(listOf("Trip: Book the flights"), shown)

        // To Madrid and back, the flights' 18:30 is ahead again in each: it came already.
        zone = ZoneId.of("Europe/Madrid")
        reminders.ring(on = true)
        zone = ZoneId.of("America/Los_Angeles")
        now = at("2026-11-18T18:45")
        reminders.ring(on = true)
        follow(map("trip"))
        assertEquals(listOf("Trip: Book the flights"), shown)
        assertEquals(at("2026-11-19T09:00"), alarm)
    }

    @Test
    fun `Orbit 0_5_0's reminders, which said what came by a moment alone, come once each`() = runTest {
        // As 0.5.0 left the file: the flights came at 18:31, and the bags and the visa photos are still to come.
        val flights = Reminder("trip", "Trip", private = false, idea = "Book the flights", path = listOf(0), due = "2026-11-18 18:30")
        val bags = Reminder("trip", "Trip", private = false, idea = "Pack the bags", path = listOf(1), due = "2026-11-19")
        val photos = Reminder("trip", "Trip", private = false, idea = "Photos", path = listOf(2), due = "2026-11-19 07:00")
        val seen = at("2026-11-18T08:00")
        file.writeText(
            """{"reminders":${listOf(flights, bags, photos).joinToString(",", "[", "]") { reminderJson(it) }},""" +
                """"seen":{${listOf(flights, bags, photos).joinToString(",") { "${quoted(it.key)}:$seen" }}},""" +
                """"handledUpTo":${at("2026-11-18T18:31")},"read":{},"on":true}""",
        )

        // Updated, Orbit rings as it starts again, where 0.5.0 left the file: the flights came already.
        now = at("2026-11-18T18:40")
        reminders.ring(on = true)
        assertEquals(emptyList<String>(), shown)

        // Flown west: the flights' 18:30 comes round again in Los Angeles, and comes no more.
        zone = ZoneId.of("America/Los_Angeles")
        now = at("2026-11-19T08:00")
        reminders.ring(on = true)
        assertEquals(listOf("Trip: Photos"), shown)
        now = at("2026-11-19T09:00")
        reminders.ring(on = true)
        assertEquals(listOf("Trip: Photos", "Trip: Pack the bags"), shown)

        // What 0.5.0 reads is still written, for going back to it: the moment reminders were handled up to, and each first sighting.
        val written = Json.parseToJsonElement(file.readText()).jsonObject
        assertEquals(now, written.getValue("handledUpTo").jsonPrimitive.long)
        assertEquals(seen, written.getValue("seen").jsonObject.getValue(flights.key).jsonPrimitive.long)
    }

    @Test
    fun `a done idea opened again never hands what came of its reminder to another with its name and date`() = runTest {
        // Two ideas called Bags for 18:30, the first done: the second's reminder comes, in Madrid.
        texts["trip"] = bags(firstStatus = "done")
        zone = ZoneId.of("Europe/Madrid")
        now = at("2026-11-18T08:00")
        follow(map("trip"))
        now = at("2026-11-18T18:31")
        reminders.ring(on = true)
        assertEquals(listOf(listOf(1)), shownReminders.map { it.path })

        // Flown west, where 18:30 is ahead again, the first is opened again: its own reminder comes then, and the
        // second's, which came, doesn't come again.
        zone = ZoneId.of("America/Mexico_City")
        now = at("2026-11-18T11:31")
        texts["trip"] = bags(firstStatus = "todo")
        follow(map("trip"))
        now = at("2026-11-18T18:30")
        reminders.ring(on = true)

        assertEquals(listOf(listOf(1), listOf(0)), shownReminders.map { it.path })
    }

    @Test
    fun `an idea with an anchor keeps its reminder as the ideas with its name and date move`() = runTest {
        texts["trip"] = "# Trip\n## Bags <!-- orbit due: \"2026-11-18 18:30\" -->\n## Bags <!-- orbit due: \"2026-11-18 18:30\", anchor: k3j2m1 -->"
        follow(map("trip"))
        now = at("2026-11-18T18:31")
        reminders.ring(on = true)
        assertEquals(listOf(listOf(0) to null, listOf(1) to "k3j2m1"), shownReminders.map { it.path to it.anchor })

        // Swapped, and the anchored one copied by hand, anchor and all, as the phone flies west, where 18:30 is ahead
        // again: the two that came don't come again, and the copy, a new idea, does.
        texts["trip"] = "# Trip\n## Bags <!-- orbit due: \"2026-11-18 18:30\", anchor: k3j2m1 -->\n## Bags <!-- orbit due: \"2026-11-18 18:30\" -->\n" +
            "## Bags <!-- orbit due: \"2026-11-18 18:30\", anchor: k3j2m1 -->"
        zone = ZoneId.of("America/Los_Angeles")
        now = at("2026-11-18T12:00")
        follow(map("trip"))
        now = at("2026-11-18T18:31")
        reminders.ring(on = true)

        // An anchor names one idea: a second with it is told apart as the ideas without one are.
        assertEquals(listOf(listOf(0) to null, listOf(1) to "k3j2m1", listOf(2) to null), shownReminders.map { it.path to it.anchor })
    }

    @Test
    fun `a reminder Android won't show now stays to come, and shows once it can`() = runTest {
        follow(map("trip"))

        // Orbit's reminders are turned off in Android's settings as the flights' moment comes: nothing shows, and it's
        // not let go.
        showing = false
        now = at("2026-11-18T18:31")
        reminders.ring(on = true)
        assertEquals(emptyList<String>(), shown)
        assertEquals(at("2026-11-19T09:00"), alarm)

        // On again, an alarm rings from what was read before: it waits still, as its idea may be done since.
        showing = true
        now = at("2026-11-18T20:00")
        reminders.ring(on = true)
        assertEquals(emptyList<String>(), shown)

        // Orbit back on screen reads the maps as their folder has them: it shows then, once.
        follow(map("trip"), showWaiting = true)
        follow(map("trip"), showWaiting = true)
        reminders.ring(on = true)
        assertEquals(listOf("Trip: Book the flights"), shown)

        // Orbit's own Reminders setting turned off lets them go instead: turned on again, they stay away.
        follow(map("trip"), on = false)
        now = at("2026-11-19T09:30")
        reminders.ring(on = false)
        reminders.ring(on = true)
        assertEquals(listOf("Trip: Book the flights"), shown)
    }

    @Test
    fun `a reminder that waited for Android never shows once its idea is done elsewhere`() = runTest {
        follow(map("trip"))
        showing = false
        now = at("2026-11-18T18:31")
        reminders.ring(on = true)
        assertEquals(emptyList<String>(), shown)

        // The flights booked on the laptop while Orbit's notifications were off, and on again: Orbit back on screen
        // reads the map as the folder brought it, where the idea is done, and shows nothing of it.
        showing = true
        texts["trip"] = texts.getValue("trip").replace("## Book the flights", "- [x] Book the flights")
        now = at("2026-11-18T20:00")
        follow(map("trip"), showWaiting = true)
        reminders.ring(on = true)
        assertEquals(emptyList<String>(), shown)

        // Opened again, it's a reminder whose moment came while it was done: it stays away too.
        texts["trip"] = texts.getValue("trip").replace("- [x] Book the flights", "## Book the flights")
        follow(map("trip"), showWaiting = true)
        assertEquals(emptyList<String>(), shown)
    }

    @Test
    fun `back on screen, the folder is synced and the maps read for waiting reminders only when some wait`() = runTest {
        val ran = mutableListOf<String>()

        suspend fun cameBack() = reminders.showWaiting(
            fresh = { ran += "sync" },
            maps = { ran += "maps"; listOf(map("trip")) },
            read = { id -> texts[id] },
            on = { true },
        )

        // None waiting: nothing more runs than the sync Orbit starts anyway.
        follow(map("trip"))
        now = at("2026-11-18T18:31")
        reminders.ring(on = true)
        cameBack()
        assertEquals(emptyList<String>(), ran)
        assertEquals(listOf("Trip: Book the flights"), shown)

        // One waiting for Android: the sync ends before the maps are read, and it shows then.
        showing = false
        now = at("2026-11-19T09:01")
        reminders.ring(on = true)
        showing = true
        cameBack()
        assertEquals(listOf("sync", "maps"), ran)
        assertEquals(listOf("Trip: Book the flights", "Trip: Pack the bags"), shown)

        // Shown, it waits no more.
        cameBack()
        assertEquals(listOf("sync", "maps"), ran)
    }

    @Test
    fun `a reminder the file couldn't keep as come doesn't come again`() = runTest {
        follow(map("trip"))

        // The folder takes no more writes, as a full disk wouldn't: the flights come, and ring after ring, not again.
        folder.setWritable(false)

        try {
            now = at("2026-11-18T18:31")
            reminders.ring(on = true)
            reminders.ring(on = true)
            assertEquals(listOf("Trip: Book the flights"), shown)
        } finally {
            folder.setWritable(true)
        }

        // The file takes the next one, with what came: another run of Orbit doesn't show them again either.
        reminders.ring(on = true)

        val again = Reminders(file, alarms = object : ReminderAlarms {
            override fun set(at: Long) = Unit

            override fun cancel() = Unit
        }, notices = object : ReminderNotices {
            override fun post(reminder: Reminder, at: Instant): Boolean {
                shown += reminder.idea
                return true
            }

            override fun keepPrivate(private: Set<String>, reminders: List<Reminder>) = Unit
        }, clock = { now }, zone = { zone })

        again.ring(on = true)
        assertEquals(listOf("Trip: Book the flights"), shown)
    }

    /** Two ideas called Bags for 18:30 on 18 November, the first with `firstStatus`. */
    private fun bags(firstStatus: String): String =
        "# Trip\n## Bags <!-- orbit due: \"2026-11-18 18:30\", status: $firstStatus -->\n## Bags <!-- orbit due: \"2026-11-18 18:30\" -->"

    @Test
    fun `a map made private has its reminders that show say nothing of it`() = runTest {
        follow(map("trip"))
        assertEquals(emptyList<Pair<Set<String>, List<Reminder>>>(), keptPrivate)

        follow(map("trip", private = true))
        assertEquals(setOf("trip"), keptPrivate.single().first)
        assertEquals(listOf("Book the flights", "Pack the bags", "Visa photos"), keptPrivate.single().second.map { it.idea })
    }

    @Test
    fun `what was read is kept, and a file that can't be read starts over`() = runTest {
        follow(map("trip"))
        assertTrue(file.isFile)

        // A new run of Orbit, as for an alarm, rings from what was kept, without reading a map.
        val again = Reminders(file, alarms = object : ReminderAlarms {
            override fun set(at: Long) {
                alarm = at
            }

            override fun cancel() {
                alarm = null
            }
        }, notices = object : ReminderNotices {
            override fun post(reminder: Reminder, at: Instant): Boolean {
                shown += reminder.idea
                return true
            }

            override fun keepPrivate(private: Set<String>, reminders: List<Reminder>) = Unit
        }, clock = { now }, zone = { zone })

        now = at("2026-11-18T18:35")
        again.ring(on = true)
        assertEquals(listOf("Book the flights"), shown)

        file.writeText("{ not json")
        again.ring(on = true)
        assertNull(alarm)
    }
}
