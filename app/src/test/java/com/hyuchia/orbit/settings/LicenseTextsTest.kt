package com.hyuchia.orbit.settings

import com.hyuchia.orbit.R
import com.mikepenz.aboutlibraries.Libs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

/**
 * The licenses screen's list as this build made it (`res/raw/aboutlibraries.json`). The plugin makes it offline, from
 * the libraries' POMs and `app/config/` (app/build.gradle.kts), so a license no library had before shows as its name
 * alone until its text is in `app/config/licenses/`.
 */
@RunWith(RobolectricTestRunner::class)
class LicenseTextsTest {
    private val libraries = RuntimeEnvironment.getApplication().resources.openRawResource(R.raw.aboutlibraries).bufferedReader().use { Libs.Builder().withJson(it.readText()).build().libraries }

    @Test
    fun `the list has the libraries the app ships`() {
        assertTrue(libraries.size > 100)
        assertTrue(libraries.any { it.uniqueId == ORBIT_LIBRARY })
    }

    @Test
    fun `every license a library names has its text`() {
        val withoutText = libraries.flatMap { it.licenses }.filter { it.licenseContent.isNullOrBlank() && it.hash !in WEB_PAGES_ONLY }.map { it.hash }.distinct()
        assertEquals("Add each one's text to app/config/licenses/, as apache-2.0.json is", emptyList<String>(), withoutText)
    }

    private companion object {
        /**
         * The Android Software Development Kit License, which the play build's Google Play services name: Google
         * publishes it as a web page, developer.android.com/studio/terms, and the screen has always named it alone.
         */
        val WEB_PAGES_ONLY = setOf("ASDKL")
    }
}
