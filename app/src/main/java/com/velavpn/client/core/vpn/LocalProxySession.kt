package com.velavpn.client.core.vpn

import kotlinx.serialization.Serializable
import java.net.InetAddress
import java.net.ServerSocket
import java.security.SecureRandom

/**
 * Per-session local loopback proxy configuration (`127.0.0.1`).
 *
 * In default isolated mode (`shareMode = false`), Vela allocates free ephemeral
 * loopback ports and cryptographically random credentials per VPN session so
 * other apps on the device cannot hijack the proxy.
 *
 * In explicit share mode (`shareMode = true`), fixed ports `10808` (SOCKS5) and
 * `10809` (HTTP) are exposed without authentication so external apps can route
 * through Vela.
 */
@Serializable
data class LocalProxyConfig(
    val enabled: Boolean = false,
    val shareMode: Boolean = false,
    val socksPort: Int = 0,
    val httpPort: Int = 0,
    val username: String? = null,
    val password: String? = null,
) {
    val hasAuth: Boolean
        get() = !username.isNullOrEmpty() && !password.isNullOrEmpty()

    val hasSocks: Boolean
        get() = enabled && socksPort in 1..65535

    val hasHttp: Boolean
        get() = enabled && httpPort in 1..65535
}

object LocalProxySession {
    const val SHARED_SOCKS_PORT = 10808
    const val SHARED_HTTP_PORT = 10809

    private const val ALPHABET = "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789"
    private val rng = SecureRandom()

    val DISABLED = LocalProxyConfig(enabled = false, shareMode = false, socksPort = 0, httpPort = 0)

    fun randomToken(length: Int): String {
        val sb = StringBuilder(length)
        repeat(length) {
            sb.append(ALPHABET[rng.nextInt(ALPHABET.length)])
        }
        return sb.toString()
    }

    fun generateCredentials(): Pair<String, String> =
        "v${randomToken(11)}" to randomToken(24)

    fun pickFreeLoopbackPort(exclude: Set<Int> = emptySet()): Int {
        val loopback = InetAddress.getByName("127.0.0.1")
        repeat(16) {
            ServerSocket(0, 1, loopback).use { sock ->
                val port = sock.localPort
                if (port in 1024..65535 && port !in exclude) {
                    return port
                }
            }
        }
        error("Unable to allocate free ephemeral loopback port")
    }

    fun createForSession(
        shareEnabled: Boolean,
        needsSocks: Boolean,
        needsHttp: Boolean,
    ): LocalProxyConfig {
        if (shareEnabled) {
            return LocalProxyConfig(
                enabled = needsSocks || needsHttp,
                shareMode = true,
                socksPort = if (needsSocks) SHARED_SOCKS_PORT else 0,
                httpPort = if (needsHttp) SHARED_HTTP_PORT else 0,
                username = null,
                password = null,
            )
        }
        if (!needsSocks && !needsHttp) {
            return DISABLED
        }
        val socksPort = if (needsSocks) pickFreeLoopbackPort() else 0
        val httpPort = if (needsHttp) pickFreeLoopbackPort(exclude = setOf(socksPort)) else 0
        val (user, pass) = generateCredentials()
        return LocalProxyConfig(
            enabled = true,
            shareMode = false,
            socksPort = socksPort,
            httpPort = httpPort,
            username = user,
            password = pass,
        )
    }

    /**
     * Ensures a valid [LocalProxyConfig] with SOCKS5 credentials exists when
     * Ensures a loopback SOCKS5 proxy config exists when needed for local proxy fallback.
     */
    fun ensureSocksForFallback(current: LocalProxyConfig?): LocalProxyConfig {
        if (current != null && current.hasSocks) return current
        if (current != null && current.shareMode) {
            return current.copy(enabled = true, socksPort = SHARED_SOCKS_PORT)
        }
        val exclude = buildSet {
            if (current != null && current.httpPort > 0) add(current.httpPort)
        }
        val socksPort = pickFreeLoopbackPort(exclude)
        val (user, pass) = if (current != null && current.hasAuth) {
            current.username!! to current.password!!
        } else {
            generateCredentials()
        }
        return LocalProxyConfig(
            enabled = true,
            shareMode = false,
            socksPort = socksPort,
            httpPort = current?.httpPort ?: 0,
            username = user,
            password = pass,
        )
    }
}
