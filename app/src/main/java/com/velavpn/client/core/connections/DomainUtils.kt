package com.velavpn.client.core.connections

import com.velavpn.client.core.nativebridge.RustCoreBridge

object DomainUtils {

    private val IPV4_RE = Regex(
        """^((25[0-5]|2[0-4]\d|1\d\d|[1-9]?\d)\.){3}(25[0-5]|2[0-4]\d|1\d\d|[1-9]?\d)$"""
    )

    private val COMPOUND_SUFFIXES = setOf(
        "co.uk", "org.uk", "ac.uk", "gov.uk",
        "com.ru", "org.ru", "net.ru", "msk.ru", "spb.ru", "pp.ru",
        "com.au", "net.au", "org.au",
        "co.jp", "ne.jp",
        "co.kr",
        "com.br",
        "com.tr",
        "com.ua", "org.ua",
        "co.il",
        "com.cn", "net.cn", "org.cn",
        "com.tw",
        "com.sg",
        "com.hk",
    )

    fun isIpAddress(host: String): Boolean {
        val h = host.trim()
        if (h.isEmpty()) return false
        if (IPV4_RE.matches(h)) return true
        return h.contains(':')
    }

    fun extractRootDomain(rawHost: String): String {
        RustCoreBridge.extractRootDomainOrNull(rawHost)?.let { return it }
        var cleaned = rawHost.trim().lowercase()
        val bracketMatch = Regex("""^\[([^\]]+)\](?::\d+)?$""").matchEntire(cleaned)
        if (bracketMatch != null) {
            cleaned = bracketMatch.groupValues[1]
        } else {
            val colonIdx = cleaned.lastIndexOf(':')
            if (colonIdx > 0) {
                val tail = cleaned.substring(colonIdx + 1)
                val head = cleaned.substring(0, colonIdx)
                val looksLikePort = tail.isNotEmpty() && tail.all { it.isDigit() }
                val looksLikeIpv6 = head.count { it == ':' } >= 1
                if (looksLikePort && !looksLikeIpv6) {
                    cleaned = head
                }
            }
        }
        if (cleaned.isEmpty() || isIpAddress(cleaned)) return cleaned

        val labels = cleaned.split('.').filter { it.isNotEmpty() }
        if (labels.size <= 2) return labels.joinToString(".")

        val lastTwo = labels.takeLast(2).joinToString(".")
        return if (lastTwo in COMPOUND_SUFFIXES) {
            labels.takeLast(3).joinToString(".")
        } else {
            lastTwo
        }
    }
}
