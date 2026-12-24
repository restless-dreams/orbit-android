package com.hyuchia.orbit.nearby

import android.content.Context
import android.content.ContextWrapper
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.hyuchia.orbit.FileWords
import com.hyuchia.orbit.data.MapRepository
import com.hyuchia.orbit.data.StarterMap
import com.hyuchia.orbit.data.StarterMaps
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.nio.file.Files
import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList

/** Telling the network about this device: what happens when network service discovery fails, at once or later. */
@RunWith(AndroidJUnit4::class)
class AdvertisingTest {
    private val english = FileWords(Locale.US)
    private val files: File = Files.createTempDirectory("orbit-advertising").toFile()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val context = object : ContextWrapper(ApplicationProvider.getApplicationContext<Context>()) {
        override fun getCacheDir(): File = File(files, "cache").apply { mkdirs() }

        override fun getFilesDir(): File = File(files, "files").apply { mkdirs() }
    }

    private val starters = object : StarterMaps {
        override fun samples() = emptyList<String>()

        override fun welcome() = StarterMap("# Welcome\n")
    }

    private val maps = MapRepository(File(files, "maps"), File(files, "trash"), starters, english)
    private val hosts = mutableListOf<NearbyHost>()

    /** Network service discovery as a test makes it: each registration `answer`s as the test says, and what it was asked is kept. */
    private class Discovery(val answer: (Int, NsdManager.RegistrationListener) -> Unit) : Advertiser {
        val registered = CopyOnWriteArrayList<NsdManager.RegistrationListener>()
        val unregistered = CopyOnWriteArrayList<NsdManager.RegistrationListener>()

        override fun register(info: NsdServiceInfo, listener: NsdManager.RegistrationListener) {
            registered += listener
            answer(registered.size, listener)
        }

        override fun unregister(listener: NsdManager.RegistrationListener) {
            unregistered += listener
        }
    }

    private fun host(discovery: Discovery, retries: List<Long> = listOf(0L, 0L, 0L)): NearbyHost =
        NearbyHost(context, maps, scope, anyone, english, listenOn = { null }, advertiser = discovery, advertisingRetries = retries).also {
            hosts += it
            it.start(accepting = true)
        }

    @After
    fun stop() {
        hosts.forEach { it.stop() }
        scope.cancel()
        files.deleteRecursively()
    }

    private suspend fun until(condition: () -> Boolean) = withTimeout(15_000) {
        while (!condition()) {
            delay(10)
        }
    }

    @Test
    fun `a registration that throws is tried again, and the device can be found once one works`() = runBlocking<Unit> {
        val discovery = Discovery { number, listener ->
            if (number == 1) {
                throw IllegalArgumentException("listener already in use")
            }

            listener.onServiceRegistered(NsdServiceInfo())
        }

        val host = host(discovery)
        until { discovery.registered.size == 2 && host.findable.value }
        assertTrue(host.findable.value)
    }

    @Test
    fun `a registration that keeps failing is tried a few times, and the phone says it can't be found`() = runBlocking<Unit> {
        val discovery = Discovery { _, listener -> listener.onRegistrationFailed(NsdServiceInfo(), NsdManager.FAILURE_INTERNAL_ERROR) }
        val host = host(discovery, retries = listOf(0L, 0L))

        until { discovery.registered.size == 3 }
        assertFalse(host.findable.value)

        // Back on screen, it tries again, as many times.
        host.start(accepting = true)
        until { discovery.registered.size == 6 }
        assertFalse(host.findable.value)
    }

    @Test
    fun `a failure an earlier advertisement hears late leaves the one in its place as it is`() = runBlocking<Unit> {
        val discovery = Discovery { _, listener -> listener.onServiceRegistered(NsdServiceInfo()) }
        val host = host(discovery)
        until { discovery.registered.size == 1 }

        // A new name replaces the advertisement; the old one's failure comes after.
        host.rename("Ana's tablet")
        until { discovery.registered.size == 2 }
        discovery.registered[0].onRegistrationFailed(NsdServiceInfo(), NsdManager.FAILURE_INTERNAL_ERROR)

        assertTrue(host.findable.value)
        host.rename("Ana's phone")
        until { discovery.registered.size == 3 }
        assertEquals(2, discovery.unregistered.size)
        assertSame(discovery.registered[1], discovery.unregistered[1])
    }
}
