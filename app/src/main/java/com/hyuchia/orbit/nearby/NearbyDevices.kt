package com.hyuchia.orbit.nearby

import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import com.hyuchia.orbit.Logs

/**
 * Another device with Orbit open on the same network, where to reach it,
 * and, when its advertisement says, the key maps sent to it are sealed to
 * and the version of offers it takes.
 */
data class NearbyDevice(val name: String, val address: String, val key: String? = null, val version: Int? = null)

/**
 * A resolved advertisement as a device to send maps to, or null when it's
 * this launch of Orbit or has no address. Anything on the network can
 * advertise any name, so it's shown as sender names are, without what hides
 * or reorders text, and as its address when nothing's left.
 */
internal fun nearbyDevice(name: String, attributes: Map<String, ByteArray?>, host: String?, port: Int, selfId: String): NearbyDevice? {
    if (host == null || attributes[SERVICE_ID]?.decodeToString() == selfId) {
        return null
    }

    val address = "$host:$port"
    return NearbyDevice(senderName(name) ?: address, address, attributes[SERVICE_KEY]?.decodeToString(), attributes[SERVICE_VERSION]?.decodeToString()?.toIntOrNull())
}

/**
 * The devices discovery found, as it says each comes and goes, by the name
 * of its service: each found one is resolved, one at a time (`resolve`
 * calls back with the device, or null), and `changed` hears the devices
 * found so far. A service lost while it waits to be resolved, or as it's
 * resolved, doesn't come back from that: only the resolution of the latest
 * time it was found counts, while it's still there. Called on one thread.
 */
internal class FoundDevices<Service>(
    private val nameOf: (Service) -> String,
    private val changed: (Map<String, NearbyDevice>) -> Unit,
    private val resolve: (Service, (NearbyDevice?) -> Unit) -> Unit,
) {
    private var devices = emptyMap<String, NearbyDevice>()

    /** Each time a service was found or lost, by its name: a resolution counts only for the latest. */
    private val generations = HashMap<String, Long>()

    private val unresolved = ArrayDeque<Pair<Service, Long>>()
    private var resolving = false
    private var stopped = false

    fun found(service: Service) {
        val name = nameOf(service)
        unresolved.removeAll { nameOf(it.first) == name }
        unresolved.addLast(service to next(name))
        resolveNext()
    }

    fun lost(service: Service) {
        val name = nameOf(service)
        next(name)
        unresolved.removeAll { nameOf(it.first) == name }
        devices = devices - name
        changed(devices)
    }

    /** Discovery stopped: nothing it resolves after counts. */
    fun stop() {
        stopped = true
        unresolved.clear()
    }

    private fun next(name: String): Long = ((generations[name] ?: 0L) + 1).also { generations[name] = it }

    private fun resolveNext() {
        if (resolving || stopped) {
            return
        }

        val (service, generation) = unresolved.removeFirstOrNull() ?: return
        val name = nameOf(service)
        resolving = true

        resolve(service) { device ->
            resolving = false

            if (!stopped && device != null && generations[name] == generation) {
                devices = devices + (name to device)
                changed(devices)
            }

            resolveNext()
        }
    }
}

/**
 * The devices with Orbit open on this network, found with network service
 * discovery (no Google services needed), other than this one, `selfId`.
 * They come and go as Orbit opens and closes on them.
 */
@Composable
fun rememberNearbyDevices(selfId: String): List<NearbyDevice> {
    val context = LocalContext.current
    val manager = remember(context) { context.getSystemService(NsdManager::class.java) }
    var devices by remember { mutableStateOf(emptyMap<String, NearbyDevice>()) }

    DisposableEffect(manager) {
        val main = Handler(Looper.getMainLooper())

        // One resolution at a time: the manager refuses a second while one runs.
        val found = FoundDevices<NsdServiceInfo>({ it.serviceName }, { devices = it }) { service, resolved ->
            val listener = object : NsdManager.ResolveListener {
                override fun onServiceResolved(info: NsdServiceInfo) {
                    main.post { resolved(nearbyDevice(info.serviceName, info.attributes, info.host?.hostAddress, info.port, selfId)) }
                }

                override fun onResolveFailed(info: NsdServiceInfo, error: Int) {
                    main.post { resolved(null) }
                }
            }

            @Suppress("DEPRECATION")
            runCatching { manager.resolveService(service, listener) }.onFailure { main.post { resolved(null) } }
        }

        val discovery = object : NsdManager.DiscoveryListener {
            override fun onServiceFound(info: NsdServiceInfo) {
                main.post { found.found(info) }
            }

            override fun onServiceLost(info: NsdServiceInfo) {
                main.post { found.lost(info) }
            }

            override fun onDiscoveryStarted(serviceType: String) = Unit
            override fun onDiscoveryStopped(serviceType: String) = Unit

            override fun onStartDiscoveryFailed(serviceType: String, error: Int) {
                Logs.warn(TAG, "Couldn't look for nearby devices ($error)")
            }

            override fun onStopDiscoveryFailed(serviceType: String, error: Int) = Unit
        }

        val started = runCatching { manager?.discoverServices(SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, discovery) }.isSuccess

        onDispose {
            found.stop()

            if (started) {
                runCatching { manager?.stopServiceDiscovery(discovery) }
            }
        }
    }

    return devices.values.sortedBy { it.name.lowercase() }
}

private const val TAG = "NearbyDevices"
