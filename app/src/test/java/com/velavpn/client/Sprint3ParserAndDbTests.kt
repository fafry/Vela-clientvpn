package com.velavpn.client

import com.velavpn.client.core.subscription.ProxyUriParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test
import java.util.Base64

class Sprint3ParserAndDbTests {

    @Test
    fun urlDecodePreservesLiteralPlus() {
        assertEquals("abc+def=1", ProxyUriParser.urlDecode("abc+def%3D1"))
        assertEquals("hello world+test", ProxyUriParser.urlDecode("hello%20world+test"))
    }

    @Test
    fun parseHostPortHandlesIpv6AndInvalidPortsSafely() {
        assertEquals("2001:db8::1" to 443, ProxyUriParser.parseHostPort("[2001:db8::1]:443"))
        assertEquals("2001:db8::1" to 443, ProxyUriParser.parseHostPort("[2001:db8::1]:99999"))
        assertEquals("2001:db8::1" to 443, ProxyUriParser.parseHostPort("[2001:db8::1]:abc"))
        assertEquals("2001:db8::8080" to 443, ProxyUriParser.parseHostPort("2001:db8::8080"))
        assertEquals("example.com" to 8443, ProxyUriParser.parseHostPort("example.com:8443"))
        assertEquals("example.com" to 443, ProxyUriParser.parseHostPort("example.com:99999"))
    }

    @Test
    fun vmessParserDoesNotCrashOnNonPrimitiveJsonFields() {
        val rawJson = """{"v":"2","ps":{"bad":"obj"},"add":"example.com","port":[443],"id":"11111111-1111-1111-1111-111111111111","aid":"0","net":"ws","tls":"tls","alpn":[{"nested":1}]}"""
        val b64 = Base64.getEncoder().encodeToString(rawJson.toByteArray(Charsets.UTF_8))
        val parsed = ProxyUriParser.parseUri("vmess://$b64")
        assertNotNull(parsed)
        assertEquals("example.com", parsed!!.host)
        assertEquals(443, parsed.port)
    }
}
