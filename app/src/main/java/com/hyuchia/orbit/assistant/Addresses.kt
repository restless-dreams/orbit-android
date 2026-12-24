package com.hyuchia.orbit.assistant

import com.hyuchia.orbit.BuildConfig
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/**
 * The hosts debug builds may reach over plain HTTP: a fake maker for the
 * device checks, on the device itself (127.0.0.1, as the device tests'
 * `FakeMaker` is), or on the computer, from an emulator (10.0.2.2) or
 * through `adb reverse` (localhost). Release builds reach none: their
 * [Addresses.check] is given `false`, they have no network security
 * config to allow it, and their client has no plain-HTTP connection spec
 * (`ReleaseHasNoPlainHttpTest`).
 */
internal val LOCAL_TEST_HOSTS = setOf("10.0.2.2", "localhost", "127.0.0.1")

/** The addresses Orbit sends keys to: HTTPS only, with a way in for debug builds' device checks alone. */
object Addresses {
    /**
     * `address` as a connection keeps it, without a trailing slash, or
     * [AssistantError.NotHttps] when it isn't `https://`, or names a user
     * or password, or has a query or fragment (where a key could end up).
     * `localServers` lets plain HTTP reach [LOCAL_TEST_HOSTS]: only debug
     * builds pass true.
     */
    fun check(address: String, localServers: Boolean = BuildConfig.DEBUG): String {
        val url = address.trim().toHttpUrlOrNull() ?: throw AssistantFailure(AssistantError.NotHttps)
        val plainAllowed = localServers && url.host in LOCAL_TEST_HOSTS

        if ((!url.isHttps && !plainAllowed) || url.username.isNotEmpty() || url.password.isNotEmpty() || url.query != null || url.fragment != null) {
            throw AssistantFailure(AssistantError.NotHttps)
        }

        return url.toString().trimEnd('/')
    }

    /** Whether `address` is a fake maker, on the device or the computer, that a debug build reaches ([LOCAL_TEST_HOSTS]): never with `localServers` false, as release builds pass. */
    fun fake(address: String, localServers: Boolean = BuildConfig.DEBUG): Boolean = localServers && address.toHttpUrlOrNull()?.host in LOCAL_TEST_HOSTS
}
