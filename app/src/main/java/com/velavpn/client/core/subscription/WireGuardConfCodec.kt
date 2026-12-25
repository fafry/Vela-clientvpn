package com.velavpn.client.core.subscription

import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets

/**
 * Pure helper for safely reading, validating, naming, and exporting
 * WireGuard / AmneziaWG `.conf` INI files without logging private keys.
 */
object WireGuardConfCodec {

    const val MAX_CONF_BYTES = 64 * 1024
    const val DEFAULT_PORT = 51820
    const val DEFAULT_MTU = 1420
    const val PRIVATE_KEY_WARNING = "QR-код содержит приватный ключ (PrivateKey) — не передавайте его посторонним."

    fun nodeNameFromFileName(rawFileName: String?): String? {
        val base = rawFileName
            ?.substringAfterLast('/')
            ?.substringAfterLast('\\')
            ?.trim()
            .orEmpty()
        if (base.isEmpty()) return null
        val stripped = if (base.endsWith(".conf", ignoreCase = true)) {
            base.dropLast(5)
        } else {
            base
        }
        return stripped.replace(Regex("\\s+"), " ").trim().takeIf { it.isNotEmpty() }
    }

    fun decodeConfBytes(bytes: ByteArray): Result<String> {
        if (bytes.isEmpty()) {
            return Result.failure(IllegalArgumentException("Файл .conf пуст"))
        }
        if (bytes.size > MAX_CONF_BYTES) {
            return Result.failure(
                IllegalArgumentException(
                    "Файл .conf превышает лимит 64 КБ (${bytes.size} байт)",
                ),
            )
        }
        if (bytes.any { it == 0.toByte() }) {
            return Result.failure(IllegalArgumentException("Файл .conf содержит бинарные данные"))
        }
        val text = try {
            val decoder = StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
            decoder.decode(ByteBuffer.wrap(bytes)).toString()
        } catch (e: CharacterCodingException) {
            return Result.failure(IllegalArgumentException("Файл .conf должен быть в кодировке UTF-8", e))
        }
        if (looksBinary(text)) {
            return Result.failure(IllegalArgumentException("Файл .conf содержит недопустимые управляющие символы"))
        }
        return Result.success(text)
    }

    fun parseConfStrict(
        rawText: String,
        fileName: String? = null,
    ): Result<List<ProxyOutboundSpec>> {
        val byteLen = rawText.toByteArray(Charsets.UTF_8).size
        if (byteLen == 0) {
            return Result.failure(IllegalArgumentException("Файл .conf пуст"))
        }
        if (byteLen > MAX_CONF_BYTES) {
            return Result.failure(
                IllegalArgumentException(
                    "Файл .conf превышает лимит 64 КБ ($byteLen байт)",
                ),
            )
        }
        if (looksBinary(rawText)) {
            return Result.failure(IllegalArgumentException("Файл .conf содержит бинарные или управляющие символы"))
        }
        val cleaned = rawText.replace("\uFEFF", "")
        if (!ProxyUriParser.hasWireGuardConfBlock(cleaned)) {
            return Result.failure(IllegalArgumentException("В .conf отсутствует секция [Interface] или [Peer]"))
        }

        val sectionKeys = inspectRequiredFields(cleaned)
        if (sectionKeys.privateKey.isNullOrBlank()) {
            return Result.failure(IllegalArgumentException("В .conf отсутствует обязательное поле PrivateKey"))
        }
        if (ProxyUriParser.decodeWgKey(sectionKeys.privateKey) == null) {
            return Result.failure(IllegalArgumentException("Некорректный формат PrivateKey (ожидается 32-байтный Base64 ключ)"))
        }
        if (sectionKeys.endpoint.isNullOrBlank()) {
            return Result.failure(IllegalArgumentException("В .conf отсутствует обязательное поле Endpoint"))
        }
        if (sectionKeys.publicKey.isNullOrBlank()) {
            return Result.failure(IllegalArgumentException("В .conf отсутствует обязательное поле PublicKey"))
        }

        val parsed = ProxyUriParser.parseWireGuardConf(cleaned)
        if (parsed.isEmpty()) {
            return Result.failure(IllegalArgumentException("Не удалось разобрать .conf: проверьте ключи, Endpoint, MTU и параметры AWG"))
        }

        val preferredBaseName = nodeNameFromFileName(fileName)
        val named = if (preferredBaseName != null) {
            parsed.mapIndexed { idx, spec ->
                val finalName = if (parsed.size == 1) preferredBaseName else "$preferredBaseName ${idx + 1}"
                val (flag, country) = CountryFlagResolver.resolve(finalName)
                spec.copy(name = finalName, flagEmoji = flag, countryCode = country)
            }
        } else {
            parsed
        }
        return Result.success(named)
    }

    fun exportConf(spec: ProxyOutboundSpec): String {
        val sb = StringBuilder()
        sb.appendLine("[Interface]")
        sb.append("PrivateKey = ").appendLine(spec.uuidOrPassword.trim())
        val addrs = spec.wgAddress.ifEmpty { listOf("10.0.0.2/32") }
        sb.append("Address = ").appendLine(addrs.joinToString(", "))
        if (spec.wgDns.isNotEmpty()) {
            sb.append("DNS = ").appendLine(spec.wgDns.joinToString(", "))
        }
        spec.wgMtu?.takeIf { it in 576..9000 }?.let {
            sb.append("MTU = ").appendLine(it)
        }
        spec.wgJc?.let { sb.append("Jc = ").appendLine(it) }
        spec.wgJmin?.let { sb.append("Jmin = ").appendLine(it) }
        spec.wgJmax?.let { sb.append("Jmax = ").appendLine(it) }
        spec.wgS1?.let { sb.append("S1 = ").appendLine(it) }
        spec.wgS2?.let { sb.append("S2 = ").appendLine(it) }
        spec.wgH1?.let { sb.append("H1 = ").appendLine(it) }
        spec.wgH2?.let { sb.append("H2 = ").appendLine(it) }
        spec.wgH3?.let { sb.append("H3 = ").appendLine(it) }
        spec.wgH4?.let { sb.append("H4 = ").appendLine(it) }
        sb.appendLine()
        sb.appendLine("[Peer]")
        sb.append("PublicKey = ").appendLine(spec.wgPublicKey.orEmpty().trim())
        spec.wgPreSharedKey?.trim()?.takeIf { it.isNotEmpty() }?.let {
            sb.append("PresharedKey = ").appendLine(it)
        }
        val allowed = spec.wgAllowedIps.ifEmpty { listOf("0.0.0.0/0", "::/0") }
        sb.append("AllowedIPs = ").appendLine(allowed.joinToString(", "))
        sb.append("Endpoint = ").appendLine(formatEndpoint(spec.host, spec.port))
        spec.wgKeepAlive?.takeIf { it in 0..65535 }?.let {
            sb.append("PersistentKeepalive = ").appendLine(it)
        }
        return sb.toString().trimEnd()
    }

    fun formatEndpoint(host: String, port: Int): String {
        val cleanHost = host.trim()
        return if (cleanHost.contains(':') && !cleanHost.startsWith('[')) {
            "[$cleanHost]:$port"
        } else {
            "$cleanHost:$port"
        }
    }

    fun parseEndpoint(raw: String, defaultPort: Int = DEFAULT_PORT): Pair<String, Int>? {
        val value = raw.trim()
        if (value.isEmpty()) return null
        return if (value.startsWith('[')) {
            val end = value.indexOf(']')
            if (end <= 1) return null
            val host = value.substring(1, end).trim()
            val rest = value.substring(end + 1)
            val port = when {
                rest.isEmpty() -> defaultPort
                rest.startsWith(':') -> rest.substring(1).toIntOrNull() ?: return null
                else -> return null
            }
            if (host.isEmpty() || port !in 1..65535) null else host to port
        } else {
            val colon = value.lastIndexOf(':')
            if (colon <= 0) return null
            val host = value.substring(0, colon).trim()
            val port = value.substring(colon + 1).trim().toIntOrNull() ?: return null
            if (host.isEmpty() || port !in 1..65535) null else host to port
        }
    }

    fun maskSecret(value: String?): String =
        if (value.isNullOrBlank()) "—" else "••••••••••••"

    private data class RequiredFields(
        val privateKey: String? = null,
        val publicKey: String? = null,
        val endpoint: String? = null,
    )

    private fun inspectRequiredFields(raw: String): RequiredFields {
        var section = ""
        var privateKey: String? = null
        var publicKey: String? = null
        var endpoint: String? = null
        for (rawLine in raw.lineSequence()) {
            val line = rawLine.trim()
            if (line.isEmpty() || line.startsWith('#') || line.startsWith(';')) continue
            if (line.startsWith('[') && line.endsWith(']')) {
                section = line.substring(1, line.length - 1).trim().lowercase()
                continue
            }
            val eq = line.indexOf('=')
            if (eq <= 0) continue
            val key = line.substring(0, eq).trim().lowercase()
            val value = line.substring(eq + 1).trim().substringBefore(" #").trim()
            when (section) {
                "interface" -> if (key == "privatekey" && privateKey.isNullOrBlank()) privateKey = value
                "peer" -> {
                    if (key == "publickey" && publicKey.isNullOrBlank()) publicKey = value
                    if (key == "endpoint" && endpoint.isNullOrBlank()) endpoint = value
                }
            }
        }
        return RequiredFields(privateKey = privateKey, publicKey = publicKey, endpoint = endpoint)
    }

    private fun looksBinary(text: String): Boolean {
        if (text.isEmpty()) return false
        var controlCount = 0
        for (ch in text) {
            val code = ch.code
            if (code == 0) return true
            if (code < 0x20 && ch != '\n' && ch != '\r' && ch != '\t') {
                controlCount++
            }
        }
        return controlCount * 20 > text.length
    }
}
