package com.velavpn.client

import com.velavpn.client.core.subscription.CountryFlagResolver
import com.velavpn.client.core.subscription.DeepLinkParser
import com.velavpn.client.core.subscription.ImportInput
import com.velavpn.client.core.subscription.ProxyProtocol
import com.velavpn.client.core.subscription.ProxyUriParser
import com.velavpn.client.core.subscription.SubscriptionDecryptor
import com.velavpn.client.core.subscription.SubscriptionHeaderParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.MessageDigest
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

class SubscriptionParserTest {

    @Test
    fun parseVlessRealityWsGrpcXhttp() {
        val realityUri =
            "vless://b831381d-6324-4d53-ad4f-8cda48b30811@198.51.100.10:443?type=tcp&security=reality&pbk=PUBKEY123&fp=chrome&sni=www.microsoft.com&sid=ab12&flow=xtls-rprx-vision#%F0%9F%87%A9%F0%9F%87%AA%20Frankfurt-1"
        val reality = ProxyUriParser.parseUri(realityUri)
        assertNotNull(reality)
        assertEquals(ProxyProtocol.VLESS, reality!!.protocol)
        assertEquals("198.51.100.10", reality.host)
        assertEquals(443, reality.port)
        assertEquals("xtls-rprx-vision", reality.flow)
        assertEquals("PUBKEY123", reality.realityPublicKey)
        assertEquals("ab12", reality.realityShortId)
        assertEquals("www.microsoft.com", reality.sni)
        assertEquals("DE", reality.countryCode)

        val wsUri =
            "vless://11111111-1111-1111-1111-111111111111@cdn.example.com:8443?type=ws&security=tls&sni=cdn.example.com&host=cdn.example.com&path=%2Fvless-ws#NL-Amsterdam"
        val ws = ProxyUriParser.parseUri(wsUri)!!
        assertEquals("ws", ws.network)
        assertEquals("/vless-ws", ws.transportPath)
        assertEquals("cdn.example.com", ws.transportHost)
        assertEquals("NL", ws.countryCode)

        val grpcUri =
            "vless://22222222-2222-2222-2222-222222222222@grpc.example.com:443?type=grpc&security=tls&serviceName=mygrpc#Helsinki"
        val grpc = ProxyUriParser.parseUri(grpcUri)!!
        assertEquals("grpc", grpc.network)
        assertEquals("mygrpc", grpc.grpcServiceName)
        assertEquals("FI", grpc.countryCode)

        val xhttpUri =
            "vless://33333333-3333-3333-3333-333333333333@x.example.com:443?type=xhttp&security=tls&path=%2Fxhttp#Tokyo"
        val xhttp = ProxyUriParser.parseUri(xhttpUri)!!
        assertEquals("xhttp", xhttp.network)
        assertEquals("/xhttp", xhttp.transportPath)
        assertEquals("JP", xhttp.countryCode)
    }

    @Test
    fun parseHysteria2TrojanVmessAndShadowsocks() {
        val hy2Uri =
            "hy2://secretPass@203.0.113.20:8443?sni=hy2.example.com&insecure=1&obfs=salamander&obfs-password=obfsPass&upmbps=100&downmbps=250#USA-Miami"
        val hy2 = ProxyUriParser.parseUri(hy2Uri)!!
        assertEquals(ProxyProtocol.HYSTERIA2, hy2.protocol)
        assertEquals("secretPass", hy2.uuidOrPassword)
        assertEquals(8443, hy2.port)
        assertTrue(hy2.insecure)
        assertEquals("salamander", hy2.hy2ObfsType)
        assertEquals("obfsPass", hy2.hy2ObfsPassword)
        assertEquals(100, hy2.hy2UpMbps)
        assertEquals(250, hy2.hy2DownMbps)
        assertEquals("US", hy2.countryCode)

        val hy2Long = "hysteria2://p@1.2.3.4:443?sni=a.com&up=50%20Mbps&down=150%20Mbps#Paris"
        val hy2LongSpec = ProxyUriParser.parseUri(hy2Long)!!
        assertEquals(50, hy2LongSpec.hy2UpMbps)
        assertEquals(150, hy2LongSpec.hy2DownMbps)
        assertEquals("FR", hy2LongSpec.countryCode)

        val trojanUri = "trojan://trojPass@tr.example.com:443?sni=tr.example.com&type=tcp#London"
        val trojan = ProxyUriParser.parseUri(trojanUri)!!
        assertEquals(ProxyProtocol.TROJAN, trojan.protocol)
        assertEquals("trojPass", trojan.uuidOrPassword)
        assertEquals("GB", trojan.countryCode)

        val vmessJson = """{"v":"2","ps":"Singapore-01","add":"sg.example.com","port":"443","id":"44444444-4444-4444-4444-444444444444","aid":"0","net":"ws","host":"sg.example.com","path":"/vm","tls":"tls","sni":"sg.example.com"}"""
        val vmessB64 = Base64.getEncoder().encodeToString(vmessJson.toByteArray())
        val vmess = ProxyUriParser.parseUri("vmess://$vmessB64")!!
        assertEquals(ProxyProtocol.VMESS, vmess.protocol)
        assertEquals("sg.example.com", vmess.host)
        assertEquals(443, vmess.port)
        assertTrue(vmess.tlsEnabled)
        assertEquals("SG", vmess.countryCode)

        val sip002User = Base64.getEncoder().encodeToString("aes-256-gcm:ssSecret".toByteArray())
        val ss1 = ProxyUriParser.parseUri("ss://$sip002User@ss.example.com:8388#Warsaw")!!
        assertEquals(ProxyProtocol.SHADOWSOCKS, ss1.protocol)
        assertEquals("aes-256-gcm", ss1.ssMethod)
        assertEquals("ssSecret", ss1.uuidOrPassword)
        assertEquals("PL", ss1.countryCode)

        val legacySs = Base64.getEncoder().encodeToString("chacha20-ietf-poly1305:pw2@9.9.9.9:8443".toByteArray())
        val ss2 = ProxyUriParser.parseUri("ss://$legacySs#Istanbul")!!
        assertEquals("chacha20-ietf-poly1305", ss2.ssMethod)
        assertEquals("pw2", ss2.uuidOrPassword)
        assertEquals(8443, ss2.port)
        assertEquals("TR", ss2.countryCode)
    }

    @Test
    fun parseSubscriptionHeadersIncludingBase64ProfileTitle() {
        val b64Title = Base64.getEncoder().encodeToString("Новый ВПН Сервис".toByteArray(Charsets.UTF_8))
        val b64Announce = Base64.getEncoder().encodeToString("Плановые работы в 03:00".toByteArray(Charsets.UTF_8))

        val meta = SubscriptionHeaderParser.parseHeaders(
            mapOf(
                "Subscription-Userinfo" to "upload=1048576; download=2097152; total=10737418240; expire=1800000000",
                "Profile-Title" to "base64:$b64Title",
                "Profile-Update-Interval" to "6",
                "Support-Url" to "https://t.me/vpn_support",
                "Profile-Web-Page-Url" to "https://panel.example.com",
                "Announce" to "base64:$b64Announce",
            )
        )

        assertEquals("Новый ВПН Сервис", meta.title)
        assertEquals(1048576L, meta.uploadBytes)
        assertEquals(2097152L, meta.downloadBytes)
        assertEquals(10737418240L, meta.totalBytes)
        assertEquals(1800000000L, meta.expireEpochSec)
        assertEquals(6, meta.updateIntervalHours)
        assertEquals("https://t.me/vpn_support", meta.supportUrl)
        assertEquals("https://panel.example.com", meta.webPageUrl)
        assertEquals("Плановые работы в 03:00", meta.announce)
        assertFalse(meta.isEncrypted)
    }

    @Test
    fun parseBase64BodyRawSingBoxJsonAndDeepLinks() {
        val rawLinks = listOf(
            "vless://uuid-1@1.1.1.1:443?security=reality&pbk=k1&sni=apple.com#DE-Node",
            "hy2://p2@2.2.2.2:443?sni=b.com#NL-Node",
        ).joinToString("\n")
        val encodedBody = Base64.getEncoder().encodeToString(rawLinks.toByteArray())

        val parsed = ProxyUriParser.parseSubscriptionBody(
            rawBody = encodedBody,
            headers = mapOf("profile-title" to "Remnawave Pro"),
        )
        assertEquals("Remnawave Pro", parsed.meta.title)
        assertEquals(2, parsed.nodes.size)

        val rawSingBox = """{"inbounds":[{"type":"tun"}],"outbounds":[{"type":"vless","tag":"US-DirectJson","server":"4.4.4.4","server_port":443}]}"""
        val parsedJson = ProxyUriParser.parseSubscriptionBody(rawSingBox)
        assertEquals(1, parsedJson.nodes.size)
        assertEquals(ProxyProtocol.RAW_SINGBOX, parsedJson.nodes.single().protocol)
        assertEquals(rawSingBox, parsedJson.nodes.single().rawFullConfigJson)

        val deepAdd = DeepLinkParser.parseInput("myvpn://add/https%3A%2F%2Fsub.example.com%2Fu%2Fabc")
        assertTrue(deepAdd is ImportInput.SubscriptionUrl)
        assertEquals("https://sub.example.com/u/abc", (deepAdd as ImportInput.SubscriptionUrl).url)

        val subB64 = Base64.getEncoder().encodeToString("https://enc.example.com/sub".toByteArray())
        val deepCrypt = DeepLinkParser.parseInput("myvpn://crypt/base64:$subB64")
        assertTrue(deepCrypt is ImportInput.SubscriptionUrl)
        assertTrue((deepCrypt as ImportInput.SubscriptionUrl).isEncrypted)

        // AES256GCM subscription decryption check
        val secret = "my-secret-key"
        val keyBytes = MessageDigest.getInstance("SHA-256").digest(secret.toByteArray())
        val iv = ByteArray(12) { it.toByte() }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(keyBytes, "AES"), GCMParameterSpec(128, iv))
        val encrypted = cipher.doFinal("hy2://pass@5.5.5.5:443?sni=x.com#EncryptedHy2".toByteArray())
        val blob = "AES256GCM:" + Base64.getEncoder().encodeToString(iv + encrypted)
        val parsedEnc = ProxyUriParser.parseSubscriptionBody(blob, decryptionKey = secret)
        assertTrue(parsedEnc.meta.isEncrypted)
        assertEquals(1, parsedEnc.nodes.size)
        assertEquals("EncryptedHy2", parsedEnc.nodes.single().name)
    }

    @Test
    fun countryFlagResolverHandlesEmojiAndFallback() {
        val (flagDe, codeDe) = CountryFlagResolver.resolve("🇩🇪 Premium Server")
        assertEquals("DE", codeDe)
        assertEquals("🇩🇪", flagDe)

        val (_, codeUnknown) = CountryFlagResolver.resolve("Custom Private Server")
        assertEquals("XX", codeUnknown)
    }

    @Test
    fun parseMultilineBase64TrailingSlashClashYamlAndDetectFormats() {
        // 1. Trailing slash before query (?...) in vless:// and hy2://
        val slashVless = ProxyUriParser.parseUri(
            "vless://11111111-1111-1111-1111-111111111111@node.example.com:8443/?type=tcp&security=reality&pbk=PK&sni=apple.com#DE-Slash"
        )!!
        assertEquals("node.example.com", slashVless.host)
        assertEquals(8443, slashVless.port)
        assertEquals("DE", slashVless.countryCode)

        val slashHy2 = ProxyUriParser.parseUri(
            "hy2://pass@hy2.example.com:9443/?sni=hy2.example.com&insecure=1#NL-Hy2"
        )!!
        assertEquals("hy2.example.com", slashHy2.host)
        assertEquals(9443, slashHy2.port)

        // 2. Chunked Base64 with embedded newlines (\n / \r\n)
        val raw = "vless://22222222-2222-2222-2222-222222222222@a.example.com:443?security=tls&sni=a.example.com#FI-Node\nhy2://pw@b.example.com:443?sni=b.example.com#SG-Node"
        val b64 = Base64.getMimeEncoder(64, "\n".toByteArray()).encodeToString(raw.toByteArray())
        val parsedMultiline = ProxyUriParser.parseSubscriptionBody(b64)
        assertEquals(2, parsedMultiline.nodes.size)
        assertEquals("FI", parsedMultiline.nodes[0].countryCode)
        assertEquals("SG", parsedMultiline.nodes[1].countryCode)

        // 3. Clash YAML proxies block
        val clashYaml = """
            proxies:
              - name: "🇩🇪 Germany Reality"
                type: vless
                server: de.example.com
                port: 443
                uuid: 33333333-3333-3333-3333-333333333333
                network: tcp
                tls: true
                servername: www.microsoft.com
                public-key: pbk_clash
                short-id: a1b2
              - { name: "🇳🇱 NL Hy2", type: hysteria2, server: nl.example.com, port: 8443, password: hy2pw, sni: nl.example.com }
        """.trimIndent()
        val parsedClash = ProxyUriParser.parseSubscriptionBody(clashYaml)
        assertEquals(2, parsedClash.nodes.size)
        assertEquals(ProxyProtocol.VLESS, parsedClash.nodes[0].protocol)
        assertEquals("pbk_clash", parsedClash.nodes[0].realityPublicKey)
        assertEquals(ProxyProtocol.HYSTERIA2, parsedClash.nodes[1].protocol)
        assertEquals(8443, parsedClash.nodes[1].port)

        // 4. Format detection diagnostics
        assertEquals("happ-encrypted", ProxyUriParser.detectBodyFormat("happ://crypt3/AbCdEf"))
        assertEquals("html", ProxyUriParser.detectBodyFormat("<!DOCTYPE html><html></html>"))
        assertEquals("clash-yaml", ProxyUriParser.detectBodyFormat(clashYaml))
        assertEquals("base64-uris", ProxyUriParser.detectBodyFormat(b64))
    }
}
