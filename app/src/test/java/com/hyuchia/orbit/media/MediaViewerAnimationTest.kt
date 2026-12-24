package com.hyuchia.orbit.media

import android.graphics.Color
import android.graphics.drawable.Animatable
import android.graphics.drawable.ColorDrawable
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import coil3.ImageLoader
import coil3.SingletonImageLoader
import coil3.annotation.DelicateCoilApi
import coil3.asImage
import coil3.decode.DataSource
import coil3.fetch.Fetcher
import coil3.fetch.ImageFetchResult
import com.hyuchia.orbit.OrbitApplication
import com.hyuchia.orbit.page.Media
import com.hyuchia.orbit.waitRunningMainUntil
import kotlinx.coroutines.CompletableDeferred
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * An animated GIF or WebP full screen plays only while Orbit is on screen:
 * behind another app, or with the screen gone off, it stops, and it plays
 * again once Orbit is back.
 */
@OptIn(DelicateCoilApi::class)
@RunWith(AndroidJUnit4::class)
@Config(application = OrbitApplication::class, qualifiers = "w411dp-h891dp-mdpi")
class MediaViewerAnimationTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    /** An animation that only says whether it's running, as the picture's own would. */
    private class Moving : ColorDrawable(Color.BLUE), Animatable {
        var running = false

        override fun start() {
            running = true
        }

        override fun stop() {
            running = false
        }

        override fun isRunning(): Boolean = running

        override fun getIntrinsicWidth(): Int = 320

        override fun getIntrinsicHeight(): Int = 240
    }

    /** What the viewer is given for the animated picture: the image loader hands it [Moving]. */
    private object AnimatedPicture

    private val animation = Moving()

    /** Opens once the viewer is drawn: the picture arrives only then, as on a busy machine. */
    private val drawn = CompletableDeferred<Unit>()

    @Before
    fun start() {
        val pictures = Fetcher.Factory<AnimatedPicture> { _, _, _ ->
            Fetcher {
                drawn.await()
                ImageFetchResult(animation.asImage(), isSampled = false, dataSource = DataSource.MEMORY)
            }
        }

        SingletonImageLoader.setUnsafe(ImageLoader.Builder(ApplicationProvider.getApplicationContext()).components { add(pictures) }.build())
    }

    @After
    fun stop() {
        SingletonImageLoader.reset()
    }

    @Test
    fun `an animation stops while Orbit isn't on screen, and plays again once it's back`() {
        compose.setContent {
            MediaViewer(
                mapId = "trip",
                items = listOf(GalleryItem("dance", MediaKind.Picture, Media("media/dance.gif"), "Dance")),
                start = 0,
                source = { AnimatedPicture },
                onPlay = {},
                onClosed = {},
                sound = null,
                sounds = NO_SOUNDS,
            )
        }

        drawn.complete(Unit)

        // The zoomable picture loads on a coroutine of its own on the main thread, outside Compose's test clock.
        compose.waitRunningMainUntil(timeoutMillis = 5_000) { animation.running }

        // Another app comes over Orbit, or the screen goes off.
        compose.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
        compose.waitRunningMainUntil(timeoutMillis = 5_000) { !animation.running }
        compose.waitForIdle()
        assertFalse(animation.running)

        // Back to Orbit.
        compose.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        compose.waitRunningMainUntil(timeoutMillis = 5_000) { animation.running }
    }

    @Test
    fun `an animation shown elsewhere, as in an idea's details, stops while Orbit isn't on screen, and plays again once it's back`() {
        compose.setContent { PlayingOnlyOnScreen(animation) }
        compose.waitRunningMainUntil(timeoutMillis = 5_000) { animation.running }

        compose.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
        compose.waitRunningMainUntil(timeoutMillis = 5_000) { !animation.running }

        compose.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        compose.waitRunningMainUntil(timeoutMillis = 5_000) { animation.running }
    }

    private companion object {
        val NO_SOUNDS = object : SoundControls {
            override fun play(item: GalleryItem, from: Long?) = Unit

            override fun toggle(item: GalleryItem) = Unit

            override fun pause() = Unit

            override fun seekTo(position: Long) = Unit

            override fun skip(by: Long) = Unit

            override fun toggleMute() = Unit
        }
    }
}
