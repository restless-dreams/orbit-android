package com.hyuchia.orbit.nearby

import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/** How often an address on screen is read again, while it shows. */
private const val ADDRESS_CHECK_MILLISECONDS = 1_000L

/**
 * The address `read` gives for `key`, read again every second while it's on
 * screen: a phone that joins a Wi-Fi, or gets a new address on it, shows
 * the one that works now. `read` gives null while there's none, or what
 * else says where others reach this device.
 */
@Composable
fun <T> rememberAddress(key: Any, read: () -> T): T {
    val current by rememberUpdatedState(read)
    var address by remember(key) { mutableStateOf(read()) }

    LaunchedEffect(key) {
        while (true) {
            delay(ADDRESS_CHECK_MILLISECONDS)
            address = withContext(Dispatchers.IO) { current() }
        }
    }

    return address
}

/**
 * The address `read` gives for `key`, read again every second while it's on
 * screen, for `content` to show. Without one, it says why: off every network
 * a room shares, `offNetwork` says to join one; on a network that gives this
 * device no address others can type (`onNetwork`), as a Wi-Fi with IPv6
 * alone, `noAddress` says so, and what to do instead.
 */
@Composable
fun ColumnScope.AddressOrWhyNot(
    key: Any,
    offNetwork: String,
    noAddress: String,
    onNetwork: () -> Boolean = ::onRoomNetwork,
    read: () -> String?,
    content: @Composable ColumnScope.(address: String) -> Unit,
) {
    val (address, networkWithoutOne) = rememberAddress(key) { read().let { it to (it == null && onNetwork()) } }

    if (address == null) {
        Text(if (networkWithoutOne) noAddress else offNetwork, style = MaterialTheme.typography.bodyLarge)
    } else {
        content(address)
    }
}

/**
 * An address to type into a browser, such as 192.168.1.5:8766/408377: on
 * one line when it fits, else broken after its last slash, so the code
 * stays whole on a line of its own (a line breaker would split it anywhere:
 * nothing in an address is a place to break).
 */
@Composable
fun AddressText(address: String, modifier: Modifier = Modifier) {
    val style = MaterialTheme.typography.titleLarge.copy(fontFamily = FontFamily.Monospace, fontWeight = FontWeight.SemiBold)
    val measurer = rememberTextMeasurer()

    BoxWithConstraints(modifier) {
        val width = constraints.maxWidth

        val shown = remember(address, style, width, measurer) {
            val fits = measurer.measure(address, style, softWrap = false, maxLines = 1).size.width <= width
            if (fits || '/' !in address) address else address.substringBeforeLast('/') + "/\n" + address.substringAfterLast('/')
        }

        SelectionContainer {
            Text(shown, style = style, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth())
        }
    }
}
