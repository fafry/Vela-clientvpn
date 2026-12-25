package com.velavpn.client.core.subscription

import kotlinx.serialization.Serializable

@Serializable
enum class ProxyProtocol {
    VLESS,
    HYSTERIA2,
    TROJAN,
    VMESS,
    SHADOWSOCKS,
    WIREGUARD,
    RAW_SINGBOX,
    RAW_XRAY,
}

@Serializable
data class ProxyOutboundSpec(
    val protocol: ProxyProtocol,
    val name: String,
    val host: String,
    val port: Int,
    val uuidOrPassword: String,
    val flow: String? = null,
    val network: String = "tcp",
    val tlsEnabled: Boolean = false,
    val sni: String? = null,
    val insecure: Boolean = false,
    val pinnedPeerCertSha256: String? = null,
    val verifyPeerCertByName: String? = null,
    val fingerprint: String? = null,
    val alpn: List<String> = emptyList(),
    val realityPublicKey: String? = null,
    val realityShortId: String? = null,
    val realitySpiderX: String? = null,
    val transportPath: String? = null,
    val transportHost: String? = null,
    val grpcServiceName: String? = null,
    val grpcAuthority: String? = null,
    val xhttpMode: String? = null,
    val xhttpExtraJson: String? = null,
    val hy2ObfsType: String? = null,
    val hy2ObfsPassword: String? = null,
    val hy2UpMbps: Int? = null,
    val hy2DownMbps: Int? = null,
    val hy2PortHopping: String? = null,
    val hy2PinSha256: String? = null,
    val ssMethod: String? = null,
    val wgPublicKey: String? = null,
    val wgPreSharedKey: String? = null,
    val wgAddress: List<String> = emptyList(),
    val wgDns: List<String> = emptyList(),
    val wgAllowedIps: List<String> = emptyList(),
    val wgMtu: Int? = null,
    val wgKeepAlive: Int? = null,
    val wgReserved: List<Int> = emptyList(),
    val wgJc: Int? = null,
    val wgJmin: Int? = null,
    val wgJmax: Int? = null,
    val wgS1: Int? = null,
    val wgS2: Int? = null,
    val wgH1: Long? = null,
    val wgH2: Long? = null,
    val wgH3: Long? = null,
    val wgH4: Long? = null,
    val vmessAlterId: Int = 0,
    val vmessSecurity: String = "auto",
    val vmessHeaderType: String? = null,
    val rawFullConfigJson: String? = null,
    val rawUri: String = "",
    val flagEmoji: String = "\uD83C\uDF10",
    val countryCode: String = "XX",
    val displayProtocol: String? = null,
) {
    val hasAmneziaWgParams: Boolean
        get() = wgJc != null || wgJmin != null || wgJmax != null ||
            wgS1 != null || wgS2 != null ||
            wgH1 != null || wgH2 != null || wgH3 != null || wgH4 != null
}

data class SubscriptionMeta(
    val title: String? = null,
    val uploadBytes: Long = 0L,
    val downloadBytes: Long = 0L,
    val totalBytes: Long = 0L,
    val expireEpochSec: Long = 0L,
    val updateIntervalHours: Int = 12,
    val supportUrl: String? = null,
    val webPageUrl: String? = null,
    val announce: String? = null,
    val isEncrypted: Boolean = false,
)

data class ParsedSubscription(
    val meta: SubscriptionMeta,
    val nodes: List<ProxyOutboundSpec>,
)
