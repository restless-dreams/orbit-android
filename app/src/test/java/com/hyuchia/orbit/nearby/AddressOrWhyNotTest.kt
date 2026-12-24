package com.hyuchia.orbit.nearby

import androidx.compose.foundation.layout.Column
import androidx.compose.material3.Text
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.hyuchia.orbit.R
import com.hyuchia.orbit.theme.OrbitTheme
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** What Open on a computer shows where the address goes: the address, or why there's none. */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "en-rUS")
class AddressOrWhyNotTest {
    @get:Rule
    val compose = createComposeRule()

    @Volatile
    private var address: String? = null

    @Volatile
    private var onNetwork = true

    private fun shows(text: String): Boolean = compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()

    @Test
    fun `on a Wi-Fi that gives no address to type, it says so instead of saying to join the Wi-Fi`() {
        val connect = "Connect this device to the same Wi-Fi as the computer, then come back here."

        compose.setContent {
            OrbitTheme(dark = false) {
                Column {
                    AddressOrWhyNot(
                        Unit,
                        offNetwork = stringResource(R.string.nearby_connect_to_the_computer_wifi),
                        noAddress = stringResource(R.string.nearby_no_address_for_the_computer),
                        onNetwork = { onNetwork },
                        read = { address },
                    ) { Text("Open $it") }
                }
            }
        }

        // On a Wi-Fi with IPv6 alone, say: it's on the computer's Wi-Fi already.
        compose.waitUntil(10_000) { shows("On this network, this device has no address you can type on the computer, as on a Wi-Fi with IPv6 alone. Turn on its hotspot and connect the computer to it, then come back here.") }
        assertFalse(shows(connect))

        // Off every network a room shares, it says to join the computer's.
        onNetwork = false
        compose.waitUntil(10_000) { shows(connect) }

        // With an address, it shows it.
        address = "http://192.168.1.5:8766/408377"
        compose.waitUntil(10_000) { shows("Open http://192.168.1.5:8766/408377") }
        assertFalse(shows(connect))
    }
}
