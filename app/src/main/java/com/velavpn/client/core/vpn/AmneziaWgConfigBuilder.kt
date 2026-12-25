package com.velavpn.client.core.vpn

import com.velavpn.client.core.subscription.ProxyOutboundSpec
import com.velavpn.client.core.subscription.ProxyProtocol
import com.velavpn.client.core.subscription.ProxyUriParser
import com.velavpn.client.core.subscription.WireGuardConfCodec
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

@Serializable
data class AmneziaWgNativeConfigDto(
    val endpoint: String,
    val privateKey: String,
    val publicKey: String,
    val presharedKey: String? = null,
    val addresses: List<String> = emptyList(),
    val dns: List<String> = emptyList(),
    val allowedIps: List<String> = emptyList(),
    val mtu: Int = 1420,
    val persistentKeepalive: Int = 0,
    val jc: Int? = null,
    val jmin: Int? = null,
    val jmax: Int? = null,
    val s1: Int? = null,
    val s2: Int? = null,
    val h1: Long? = null,
    val h2: Long? = null,
    val h3: Long? = null,
    val h4: Long? = null,
)

data class AmneziaWgTunParams(
    val addresses: List<String>,
    val dns: List<String>,
    val mtu: Int,
)

/**
 * Pure validator & JSON serializer matching `vela-tun-core/amneziawg.go`'s `AmneziaWgConfig`.
 * Never includes key material in error messages.
 */
object AmneziaWgConfigBuilder {

    const val PROBE_URL = "awg://handshake-probe"
    private const val MAX_SEGMENT_SIZE = 65535
    private const val MSG_INIT_SIZE = 148
    private const val MSG_RESP_SIZE = 92
    private const val DEFAULT_H1 = 1L
    private const val DEFAULT_H2 = 2L
    private const val DEFAULT_H3 = 3L
    private const val DEFAULT_H4 = 4L

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        explicitNulls = false
    }

    fun validate(spec: ProxyOutboundSpec): Result<Unit> {
        if (spec.protocol != ProxyProtocol.WIREGUARD) {
            return Result.failure(IllegalArgumentException("Узел не является WireGuard/AmneziaWG"))
        }
        if (ProxyUriParser.decodeWgKey(spec.uuidOrPassword) == null) {
            return Result.failure(IllegalArgumentException("Некорректный PrivateKey (ожидается 32-байтный Base64 ключ)"))
        }
        if (ProxyUriParser.decodeWgKey(spec.wgPublicKey.orEmpty()) == null) {
            return Result.failure(IllegalArgumentException("Некорректный PublicKey (ожидается 32-байтный Base64 ключ)"))
        }
        if (!spec.wgPreSharedKey.isNullOrBlank() && ProxyUriParser.decodeWgKey(spec.wgPreSharedKey) == null) {
            return Result.failure(IllegalArgumentException("Некорректный PresharedKey (ожидается 32-байтный Base64 ключ)"))
        }
        if (spec.host.isBlank() || spec.port !in 1..65535) {
            return Result.failure(IllegalArgumentException("Некорректный Endpoint (ожидается host:port)"))
        }
        val mtu = spec.wgMtu ?: WireGuardConfCodec.DEFAULT_MTU
        if (mtu !in 576..9000) {
            return Result.failure(IllegalArgumentException("MTU должен быть в диапазоне 576..9000"))
        }
        val keepAlive = spec.wgKeepAlive ?: 0
        if (keepAlive !in 0..65535) {
            return Result.failure(IllegalArgumentException("PersistentKeepalive должен быть в диапазоне 0..65535"))
        }

        val jc = spec.wgJc ?: 0
        if (jc < 0) {
            return Result.failure(IllegalArgumentException("Параметр Jc не может быть отрицательным"))
        }
        val jmin = spec.wgJmin ?: 0
        val jmax = spec.wgJmax ?: 0
        if (jmin < 0 || jmax < 0) {
            return Result.failure(IllegalArgumentException("Параметры Jmin/Jmax не могут быть отрицательными"))
        }
        if (jmax >= MAX_SEGMENT_SIZE) {
            return Result.failure(IllegalArgumentException("Параметр Jmax должен быть меньше $MAX_SEGMENT_SIZE"))
        }
        if (spec.wgJmin != null && spec.wgJmax != null && jmax < jmin) {
            return Result.failure(IllegalArgumentException("Параметр Jmax должен быть >= Jmin"))
        }
        if (jc > 0 && jmax == 0) {
            return Result.failure(IllegalArgumentException("При Jc > 0 необходимо задать Jmax > 0"))
        }

        spec.wgS1?.let { s1 ->
            if (s1 < 0) return Result.failure(IllegalArgumentException("Параметр S1 не может быть отрицательным"))
            if (MSG_INIT_SIZE + s1 >= MAX_SEGMENT_SIZE) {
                return Result.failure(IllegalArgumentException("Параметр S1 слишком велик (148 + S1 < $MAX_SEGMENT_SIZE)"))
            }
        }
        spec.wgS2?.let { s2 ->
            if (s2 < 0) return Result.failure(IllegalArgumentException("Параметр S2 не может быть отрицательным"))
            if (MSG_RESP_SIZE + s2 >= MAX_SEGMENT_SIZE) {
                return Result.failure(IllegalArgumentException("Параметр S2 слишком велик (92 + S2 < $MAX_SEGMENT_SIZE)"))
            }
        }

        val hEntries = listOf(
            "H1" to (spec.wgH1 to DEFAULT_H1),
            "H2" to (spec.wgH2 to DEFAULT_H2),
            "H3" to (spec.wgH3 to DEFAULT_H3),
            "H4" to (spec.wgH4 to DEFAULT_H4),
        )
        val seen = HashMap<Long, String>(4)
        for ((name, pair) in hEntries) {
            val (raw, defaultVal) = pair
            val effective = if (raw != null && raw != 0L) {
                if (raw <= 4L || raw > 0xFFFF_FFFFL) {
                    return Result.failure(
                        IllegalArgumentException("Параметр $name должен быть в диапазоне 5..4294967295"),
                    )
                }
                raw
            } else {
                defaultVal
            }
            val prev = seen.put(effective, name)
            if (prev != null) {
                return Result.failure(
                    IllegalArgumentException("Параметры $prev и $name не должны совпадать"),
                )
            }
        }

        return Result.success(Unit)
    }

    fun buildJson(spec: ProxyOutboundSpec): Result<String> {
        validate(spec).onFailure { return Result.failure(it) }
        val dto = AmneziaWgNativeConfigDto(
            endpoint = WireGuardConfCodec.formatEndpoint(spec.host, spec.port),
            privateKey = spec.uuidOrPassword.trim(),
            publicKey = spec.wgPublicKey.orEmpty().trim(),
            presharedKey = spec.wgPreSharedKey?.trim()?.takeIf { it.isNotEmpty() },
            addresses = spec.wgAddress.ifEmpty { listOf("10.0.0.2/32") },
            dns = spec.wgDns,
            allowedIps = spec.wgAllowedIps.ifEmpty { listOf("0.0.0.0/0", "::/0") },
            mtu = spec.wgMtu ?: WireGuardConfCodec.DEFAULT_MTU,
            persistentKeepalive = spec.wgKeepAlive ?: 0,
            jc = spec.wgJc,
            jmin = spec.wgJmin,
            jmax = spec.wgJmax,
            s1 = spec.wgS1,
            s2 = spec.wgS2,
            h1 = spec.wgH1,
            h2 = spec.wgH2,
            h3 = spec.wgH3,
            h4 = spec.wgH4,
        )
        return Result.success(json.encodeToString(dto))
    }

    fun isAmneziaWgJson(raw: String): Boolean {
        val t = raw.trimStart()
        if (!t.startsWith('{')) return false
        return t.contains("\"endpoint\"") &&
            t.contains("\"privateKey\"") &&
            !t.contains("\"outbounds\"")
    }

    fun parseTunParams(raw: String): AmneziaWgTunParams? {
        if (!isAmneziaWgJson(raw)) return null
        val dto = runCatching { json.decodeFromString(AmneziaWgNativeConfigDto.serializer(), raw) }
            .getOrNull() ?: return null
        return AmneziaWgTunParams(
            addresses = dto.addresses.ifEmpty { listOf("10.0.0.2/32") },
            dns = dto.dns.ifEmpty { listOf("1.1.1.1", "8.8.8.8") },
            mtu = dto.mtu.takeIf { it in 576..9000 } ?: WireGuardConfCodec.DEFAULT_MTU,
        )
    }
}
