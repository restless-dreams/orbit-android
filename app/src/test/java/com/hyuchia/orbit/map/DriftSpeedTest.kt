package com.hyuchia.orbit.map

import android.content.Context
import android.content.res.Configuration
import android.content.res.Resources
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import java.util.Locale

/**
 * What the Style panel says of a drifting orbit's speed: as the map has it,
 * since Orbit takes any, a fraction of a second or past the slider's ends,
 * in each language's plural for that number.
 */
@RunWith(AndroidJUnit4::class)
class DriftSpeedTest {
    private fun resources(tag: String): Resources {
        val context: Context = ApplicationProvider.getApplicationContext()
        val configuration = Configuration(context.resources.configuration).apply { setLocale(Locale.forLanguageTag(tag)) }
        return context.createConfigurationContext(configuration).resources
    }

    @Test
    fun `a speed the slider sets reads as it always did`() {
        assertEquals("One turn every 90 seconds", turnEvery(resources("en"), 90.0))
        assertEquals("One turn every 1 second", turnEvery(resources("en"), 1.0))
    }

    @Test
    fun `a fraction of a second, or a speed past the slider's ends, reads as the map has it`() {
        assertEquals("One turn every 0.1 seconds", turnEvery(resources("en"), 0.1))
        assertEquals("One turn every 240 seconds", turnEvery(resources("en"), 240.0))
        assertEquals("One turn every 12.5 seconds", turnEvery(resources("en"), 12.5))
    }

    @Test
    fun `in Spanish and Brazilian Portuguese, with their own decimal mark and plural`() {
        assertEquals("Una vuelta cada 0,5 segundos", turnEvery(resources("es"), 0.5))
        assertEquals("Una vuelta cada 1 segundo", turnEvery(resources("es"), 1.0))
        // Portuguese says up to 2 in the singular: "0,5 segundo", "1,5 segundo".
        assertEquals("Uma volta a cada 0,5 segundo", turnEvery(resources("pt-BR"), 0.5))
        assertEquals("Uma volta a cada 2,5 segundos", turnEvery(resources("pt-BR"), 2.5))
    }
}
