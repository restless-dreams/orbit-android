package com.hyuchia.orbit.nearby

import org.junit.Assert.assertEquals
import org.junit.Test

/** The devices discovery found, as it says each comes and goes, with resolutions that come back when the test says. */
class FoundDevicesTest {
    private var shown = emptyMap<String, NearbyDevice>()

    /** Resolutions under way, the oldest first: the test answers each. */
    private val resolving = ArrayDeque<Pair<String, (NearbyDevice?) -> Unit>>()

    private val found = FoundDevices<String>({ it }, { shown = it }) { service, resolved -> resolving.addLast(service to resolved) }

    private fun device(name: String) = NearbyDevice(name, "192.168.1.${name.length}:8766")

    /** Answers the oldest resolution under way with its device. */
    private fun resolveNext(): String {
        val (service, resolved) = resolving.removeFirst()
        resolved(device(service))
        return service
    }

    @Test
    fun `a device lost while it waits to be resolved doesn't come back`() {
        found.found("Ana")
        found.found("Beto")
        found.lost("Beto")

        assertEquals("Ana", resolveNext())
        assertEquals(setOf("Ana"), shown.keys)
        // Beto's resolution never starts.
        assertEquals(0, resolving.size)
    }

    @Test
    fun `a device lost as it's resolved doesn't come back from that resolution`() {
        found.found("Ana")
        found.lost("Ana")
        resolveNext()

        assertEquals(emptySet<String>(), shown.keys)
    }

    @Test
    fun `a device found again after it was lost counts from its latest finding`() {
        found.found("Ana")
        found.lost("Ana")
        found.found("Ana")

        // The first resolution, for the finding before it was lost, says nothing; the next, for the latest, shows it.
        resolveNext()
        assertEquals(emptySet<String>(), shown.keys)
        resolveNext()
        assertEquals(setOf("Ana"), shown.keys)

        found.lost("Ana")
        assertEquals(emptySet<String>(), shown.keys)
    }

    @Test
    fun `one resolution at a time, and none once discovery stopped`() {
        found.found("Ana")
        found.found("Beto")
        assertEquals(1, resolving.size)

        resolveNext()
        assertEquals(1, resolving.size)
        found.stop()
        resolveNext()

        assertEquals(setOf("Ana"), shown.keys)
        assertEquals(0, resolving.size)
    }
}
