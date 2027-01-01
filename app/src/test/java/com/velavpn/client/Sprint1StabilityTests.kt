package com.velavpn.client

import com.velavpn.client.core.subscription.ProxyUriParser
import com.velavpn.client.core.vpn.ServerPingTester
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class Sprint1StabilityTests {

    private fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it) }

    @Test
    fun blake2b256MatchesRfc7693Vectors() {
        // Official BLAKE2b-256 test vectors
        assertEquals(
            "0e5751c026e543b2e8ab2eb06099daa1d1e5df47778f7787faab45cdf12fe3a8",
            ServerPingTester.blake2b256(ByteArray(0)).toHex(),
        )
        assertEquals(
            "bddd813c634239723171ef3fee98579b94964e3bb1cb3e427262c8c068d52319",
            ServerPingTester.blake2b256("abc".toByteArray(Charsets.UTF_8)).toHex(),
        )
    }

    @Test
    fun salamanderRoundTripUsesBlake2b256() {
        val payload = byteArrayOf(0xc0.toByte(), 0x00, 0x00, 0x00, 0x01, 0x08, 0x11, 0x22, 0x33)
        val obfuscated = ServerPingTester.applySalamander(payload, "salamander-pass")
        assertEquals(8 + payload.size, obfuscated.size)
        val plain = ServerPingTester.stripSalamander(obfuscated, obfuscated.size, "salamander-pass")
        assertNotNull(plain)
        assertArrayEquals(payload, plain)
    }

    @Test
    fun containsWireGuardContentDetectsWgAndAwgPayloads() {
        assertTrue(ProxyUriParser.containsWireGuardContent("[Interface]\nPrivateKey = abc\n[Peer]\nPublicKey = def"))
        assertTrue(ProxyUriParser.containsWireGuardContent("wg://key@1.2.3.4:51820#node"))
        assertTrue(ProxyUriParser.containsWireGuardContent("awg://key@1.2.3.4:51820#node"))
        assertTrue(ProxyUriParser.containsWireGuardContent("""{"outbounds":[{"type":"wireguard"}]}"""))
        assertFalse(ProxyUriParser.containsWireGuardContent("vless://uuid@example.com:443#node"))
        assertFalse(ProxyUriParser.containsWireGuardContent(""))
    }
}
