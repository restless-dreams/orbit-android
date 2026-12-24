package com.hyuchia.orbit.assistant

import okhttp3.ConnectionSpec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Plain HTTP exists only in debug builds, for device checks against a fake
 * maker on the computer: release builds have no network security config
 * (Android's default keeps plain HTTP closed and trusts only the phone's
 * own certificate authorities), their client no plain-HTTP connection
 * spec, and their addresses' check no exception. Read from the module's
 * folder, where Gradle runs its tests, as `LibreBuildTest` reads the lock.
 */
class ReleaseHasNoPlainHttpTest {
    /** Every source set but the debug build's: what release builds are made of. */
    private val releaseSources = File("src").listFiles().orEmpty().filter { it.isDirectory && it.name !in setOf("debug", "test", "testLibre", "testPlay", "androidTest") }

    @Test
    fun `no manifest a release build is made of opens plain HTTP or sets a network security config`() {
        val manifests = releaseSources.map { File(it, "AndroidManifest.xml") }.filter { it.isFile }

        assertTrue(manifests.any { it.path == "src/main/AndroidManifest.xml" })

        manifests.forEach { manifest ->
            val text = manifest.readText()
            assertFalse(manifest.path, text.contains("networkSecurityConfig"))
            assertFalse(manifest.path, text.contains("usesCleartextTraffic"))
        }
    }

    @Test
    fun `network security configs are only the debug build's, which open plain HTTP to the computer alone and trust only the system's authorities`() {
        val configs = File("src").walkTopDown().filter { it.isFile && it.extension == "xml" && it.readText().contains("<network-security-config") }.toList()

        assertEquals(listOf("src/debug/res/xml/debug_network_security.xml"), configs.map { it.path })
        val text = configs.single().readText()
        assertEquals(LOCAL_TEST_HOSTS, Regex("""<domain[^>]*>([^<]+)</domain>""").findAll(text).map { it.groupValues[1] }.toSet())
        assertTrue(text.contains("""<base-config cleartextTrafficPermitted="false">"""))
        assertEquals(listOf("system"), Regex("""<certificates src="([^"]+)"""").findAll(text).map { it.groupValues[1] }.toList())
        assertTrue(File("src/debug/AndroidManifest.xml").readText().contains("@xml/debug_network_security"))
    }

    @Test
    fun `the release builds' client has no plain-HTTP spec and follows no redirect`() {
        val release = makerHttpClient(localServers = false)

        assertEquals(listOf(ConnectionSpec.MODERN_TLS), release.connectionSpecs)
        assertFalse(release.connectionSpecs.contains(ConnectionSpec.CLEARTEXT))
        assertFalse(release.followRedirects)
        assertFalse(release.followSslRedirects)
        // One interceptor holds a key to its address before anything connects; one, on the network, puts the key in its header.
        assertEquals(1, release.interceptors.size)
        assertEquals(1, release.networkInterceptors.size)
    }

    @Test
    fun `whether plain HTTP is allowed comes from the debug flag alone`() {
        val sources = File("src/main/java/com/hyuchia/orbit/assistant").listFiles().orEmpty().filter { it.extension == "kt" }
        val defaults = sources.flatMap { file -> Regex("""localServers: Boolean = ([A-Za-z.]+)""").findAll(file.readText()).map { file.name to it.groupValues[1] } }

        assertTrue(defaults.isNotEmpty())
        assertEquals(emptyList<Pair<String, String>>(), defaults.filter { it.second != "BuildConfig.DEBUG" && it.second != "com.hyuchia.orbit.BuildConfig.DEBUG" })
        assertEquals(listOf("Addresses.kt", "MakerHttp.kt"), sources.filter { it.readText().contains("LOCAL_TEST_HOSTS") }.map { it.name }.sorted())
    }
}
