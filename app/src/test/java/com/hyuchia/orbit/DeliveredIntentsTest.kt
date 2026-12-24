package com.hyuchia.orbit

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Parcel
import android.os.Parcelable
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.hyuchia.orbit.reminders.EXTRA_IDEA_DUE
import com.hyuchia.orbit.reminders.EXTRA_IDEA_NAME
import com.hyuchia.orbit.reminders.EXTRA_IDEA_PATH
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.annotation.Config

/**
 * Each intent Orbit's screen is handed is handled once: a reminder tapped as Android brings Orbit's screen back with
 * the state it saved opens its idea, once, and the intent that screen started with isn't handled again.
 */
@RunWith(AndroidJUnit4::class)
@Config(application = OrbitApplication::class)
class DeliveredIntentsTest {
    private val application: OrbitApplication get() = ApplicationProvider.getApplicationContext()
    private val heard = mutableListOf<AppRequest>()
    private val listening = CoroutineScope(Dispatchers.Unconfined)
    private lateinit var map: String

    @Before
    fun start() {
        map = runBlocking {
            application.container.maps.load()
            application.container.maps.add("# Trip\n## Book the flights <!-- orbit due: \"2026-11-18 18:30\" -->")
        }

        listening.launch { application.container.intake.requested.collect { heard += it } }
    }

    @After
    fun stop() {
        listening.cancel()
    }

    /** The intent a reminder's notification opens its idea with. */
    private fun reminder(): Intent = Intent(application, MainActivity::class.java)
        .setAction(ACTION_OPEN_MAP)
        .setIdentifier("reminder:Book the flights")
        .putExtra(EXTRA_MAP_ID, map)
        .putExtra(EXTRA_OPEN_MARK, OpenMark.of(application))
        .putExtra(EXTRA_IDEA_NAME, "Book the flights")
        .putExtra(EXTRA_IDEA_DUE, "2026-11-18 18:30")
        .putExtra(EXTRA_IDEA_PATH, intArrayOf(0))
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    private fun launcher(): Intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setClass(application, MainActivity::class.java)

    /** What a screen made with `intent` saves, as Android keeps it once it stops Orbit's process. */
    private fun savedBy(intent: Intent): Bundle {
        val screen = Robolectric.buildActivity(MainActivity::class.java, intent).create()
        val saved = Bundle()
        screen.saveInstanceState(saved)
        screen.destroy()
        heard.clear()
        return saved
    }

    @Test
    fun `a reminder handed to a screen made again with the state of one started from the launcher opens its idea once`() {
        val saved = savedBy(launcher())

        Robolectric.buildActivity(MainActivity::class.java, reminder()).create(saved)

        val request = heard.single() as AppRequest.OpenMap
        assertEquals(map, request.id)
        assertEquals("Book the flights", request.idea?.name)
    }

    @Test
    fun `the intent a screen started with isn't handled again as Android makes it again from Recents`() {
        val saved = savedBy(reminder())

        // From Recents, Android hands the same intent again, marked as from history.
        Robolectric.buildActivity(MainActivity::class.java, reminder().addFlags(Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY)).create(saved)

        assertTrue(heard.isEmpty())
    }

    @Test
    fun `a reminder tapped as Android brings back the screen it stopped comes as a new intent, heard once`() {
        val saved = savedBy(launcher())
        val screen = Robolectric.buildActivity(MainActivity::class.java, launcher()).create(saved)

        screen.newIntent(reminder())

        assertEquals(map, (heard.single() as AppRequest.OpenMap).id)
    }

    @Test
    fun `an intent's identity outlasts the trip through another process, and tells it from any other`() {
        val intent = reminder().putExtra(Intent.EXTRA_STREAM, Uri.parse("content://files/trip.md")).putStringArrayListExtra("tags", arrayListOf("travel"))
        val identity = DeliveredIntents.identity(intent)

        assertNotNull(identity)
        assertEquals(identity, DeliveredIntents.identity(parceled(intent).addFlags(Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY)))
        assertNotEquals(identity, DeliveredIntents.identity(reminder().putExtra(EXTRA_IDEA_PATH, intArrayOf(1))))
        assertNotEquals(identity, DeliveredIntents.identity(launcher()))

        // Nothing of it is kept as it is: not the map's id, nor this install's mark.
        val state = Bundle()
        DeliveredIntents.handled(intent, state)
        val kept = state.keySet().joinToString { "$it=${state.getString(it)}" }
        assertFalse(map in kept)
        assertFalse(OpenMark.of(application) in kept)
    }

    @Test
    fun `an extra that can't be read counts by its name, and extras that can't be read at all leave the intent new, never stopping Orbit`() {
        val intent = parceled(reminder().putExtra("broken", Unreadable()))

        assertEquals(DeliveredIntents.identity(intent), DeliveredIntents.identity(parceled(reminder().putExtra("broken", Unreadable()))))

        val unreadable = object : Intent(reminder()) {
            override fun getExtras(): Bundle = throw android.os.BadParcelableException("ClassNotFoundException when unmarshalling")
        }

        val saved = Bundle().also { DeliveredIntents.handled(reminder(), it) }

        assertEquals(null, DeliveredIntents.identity(unreadable))
        assertTrue(DeliveredIntents.isNew(unreadable, saved))
        assertFalse(DeliveredIntents.isNew(reminder(), saved))
    }

    /** `intent` as another process reads it, written to a parcel and read back. */
    private fun parceled(intent: Intent): Intent {
        val parcel = Parcel.obtain()

        try {
            intent.writeToParcel(parcel, 0)
            parcel.setDataPosition(0)
            return Intent.CREATOR.createFromParcel(parcel).also { it.setExtrasClassLoader(javaClass.classLoader) }
        } finally {
            parcel.recycle()
        }
    }

    /** An extra another app wrote, of a class that can't be read back here. */
    class Unreadable : Parcelable {
        override fun describeContents(): Int = 0

        override fun writeToParcel(dest: Parcel, flags: Int) {
            dest.writeInt(1)
        }

        companion object {
            @JvmField
            val CREATOR = object : Parcelable.Creator<Unreadable> {
                override fun createFromParcel(source: Parcel): Unreadable = throw IllegalStateException("Not this app's class")

                override fun newArray(size: Int): Array<Unreadable?> = arrayOfNulls(size)
            }
        }
    }
}
