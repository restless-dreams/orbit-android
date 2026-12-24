package com.hyuchia.orbit.nearby

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.Inet6Address
import java.net.InetAddress

/** The address this device gives others to type, from the networks it's on, and what it looks like in a URL. */
class AddressesTest {
    private fun ip(text: String): InetAddress = ipLiteral(text)!!

    /** An IPv6 address with a zone, as Android lists one on its Wi-Fi. */
    private fun zoned(text: String): InetAddress = Inet6Address.getByAddress(null, ip(text).address, 1)

    @Test
    fun `a private IPv4 address comes first, on Wi-Fi first`() {
        val mixed = listOf(
            "rndis0" to ip("192.168.42.129"),
            "wlan0" to zoned("fe80::1c2d:3eff:fe4f:5a6b"),
            "wlan0" to ip("fd12:3456:789a::5"),
            "wlan0" to ip("192.168.1.5"),
            "wlan0" to ip("169.254.10.20"),
        )

        assertEquals("192.168.1.5", typedHost(mixed))
        assertEquals("192.168.42.129", typedHost(mixed.filterNot { (_, address) -> address == ip("192.168.1.5") }))
    }

    @Test
    fun `a network with link-local IPv4 alone, as a cable between two devices, gives that address`() {
        assertEquals("169.254.10.20", typedHost(listOf("eth0" to ip("169.254.10.20"), "wlan0" to zoned("fe80::1"))))
    }

    @Test
    fun `a network with IPv6 alone gives its private address in brackets, never one that needs a zone`() {
        assertEquals("[fd12:3456:789a::5]", typedHost(listOf("wlan0" to zoned("fe80::1c2d:3eff:fe4f:5a6b"), "wlan0" to ip("fd12:3456:789a:0:0:0:0:5"))))
        // Link-local alone: nothing others can type, in a browser or on another device.
        assertNull(typedHost(listOf("wlan0" to zoned("fe80::1c2d:3eff:fe4f:5a6b"))))
        // The internet's addresses, and mobile data's, are never given.
        assertNull(typedHost(listOf("wlan0" to ip("2001:db8::5"), "rmnet0" to ip("10.20.30.40"), "wlan0" to ip("100.64.1.2"))))
        assertNull(typedHost(emptyList()))
    }

    @Test
    fun `an address with IPv6 in it is what a browser and another device take`() {
        val host = typedHost(listOf("wlan0" to ip("fd00::a:5")))!!
        val url = "http://$host:8766/123456"
        assertEquals("http://[fd00::a:5]:8766/123456", url)
        assertTrue(hostMatches("$host:8766", ip("fd00::a:5"), 8766))
        assertEquals("$host:8766", typedAddress(" $host:8766 "))
        assertNull(typedAddress("[fd00::a:5:8766"))
        assertNull(typedAddress("[not-an-address]:8766"))
        assertNull(typedAddress("[fd00::a:5]:99999"))
    }

    @Test
    fun `IPv6 is written short, as RFC 5952 says`() {
        assertEquals("fd12:3456:789a::5", ipv6Text(ip("fd12:3456:789a:0:0:0:0:5").address))
        assertEquals("::1", ipv6Text(ip("::1").address))
        assertEquals("fd00::", ipv6Text(ip("fd00::").address))
        // The longest run of zeros goes, the first of two as long; one zero alone stays.
        assertEquals("fd00:0:1::2:0:0", ipv6Text(ip("fd00:0:1:0:0:2:0:0").address))
        assertEquals("fd00:0:0:1::", ipv6Text(ip("fd00:0:0:1:0:0:0:0").address))
        assertEquals("fd00:1:2:3:4:5:6:7", ipv6Text(ip("fd00:1:2:3:4:5:6:7").address))
    }
}
