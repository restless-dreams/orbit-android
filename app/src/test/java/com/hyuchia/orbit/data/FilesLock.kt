package com.hyuchia.orbit.data

import kotlinx.coroutines.sync.Mutex

/**
 * The lock every change to the maps' files waits for. Held by a test, a
 * change from the app waits partway, as slow storage makes it, until it's
 * let go.
 */
internal fun MapRepository.filesLock(): Mutex {
    val store = MapRepository::class.java.getDeclaredField("store").apply { isAccessible = true }
    return (store.get(this) as MapStore).mutex
}
