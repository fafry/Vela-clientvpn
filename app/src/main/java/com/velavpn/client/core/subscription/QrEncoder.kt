package com.velavpn.client.core.subscription

import android.graphics.Bitmap
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import com.velavpn.client.data.db.ServerNodeEntity
import com.velavpn.client.ui.components.ServerDisplayFormatter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

sealed interface NodeSharePayload {
    data class Ready(
        val uri: String,
        val label: String,
        val isRawJson: Boolean = false,
    ) : NodeSharePayload

    data class TooLarge(
        val reason: String,
        val rawText: String,
    ) : NodeSharePayload
}

private const val DEFAULT_MAX_QR_CHARS = 1850
private const val MODULE_BLACK = 0xFF090C0B.toInt()
private const val MODULE_WHITE = 0xFFFFFFFF.toInt()

fun resolveSharePayload(node: ServerNodeEntity, maxQrChars: Int = DEFAULT_MAX_QR_CHARS): NodeSharePayload {
    val rawUri = node.rawUri?.trim().orEmpty()
    if (rawUri.isNotEmpty() && !rawUri.startsWith("{") && !rawUri.startsWith("[")) {
        return NodeSharePayload.Ready(
            uri = rawUri,
            label = ServerDisplayFormatter.formatNodeWithFlag(node.flagEmoji, node.name),
            isRawJson = false,
        )
    }

    val jsonSource = (node.rawFullSingBoxJson ?: node.outboundSpecJson)?.trim().orEmpty()
    if (jsonSource.isEmpty()) {
        return NodeSharePayload.TooLarge(
            "Нет данных для экспорта в QR-код.",
            rawUri,
        )
    }

    val compact = minifyJson(jsonSource)
    if (compact.isEmpty()) {
        return NodeSharePayload.TooLarge(
            "Не удалось разобрать конфигурацию для QR-кода.",
            jsonSource,
        )
    }

    if (compact.length > maxQrChars) {
        return NodeSharePayload.TooLarge(
            "Конфиг слишком большой для QR-кода (${compact.length} символов). Используйте копирование текста.",
            compact,
        )
    }

    return NodeSharePayload.Ready(
        uri = compact,
        label = ServerDisplayFormatter.formatNodeWithFlag(node.flagEmoji, node.name),
        isRawJson = true,
    )
}

private fun minifyJson(source: String): String {
    val trimmed = source.trim()
    if (trimmed.isEmpty()) return ""
    val sb = StringBuilder(trimmed.length)
    var inString = false
    var escaped = false
    var i = 0
    while (i < trimmed.length) {
        val c = trimmed[i]
        if (inString) {
            sb.append(c)
            if (escaped) {
                escaped = false
            } else if (c == '\\') {
                escaped = true
            } else if (c == '"') {
                inString = false
            }
        } else {
            when {
                c == '"' -> {
                    inString = true
                    sb.append(c)
                }
                c == ':' || c == ',' || c == '{' || c == '}' || c == '[' || c == ']' -> {
                    sb.append(c)
                }
                c.isWhitespace() -> { /* drop insignificant whitespace */ }
                else -> sb.append(c)
            }
        }
        i++
    }
    val result = sb.toString()
    return if (result.isEmpty()) trimmed else result
}

suspend fun encodeQrBitmap(content: String, sizePx: Int = 720): Bitmap? = withContext(Dispatchers.Default) {
    runCatching {
        if (content.isBlank()) return@runCatching null
        val side = sizePx.coerceAtLeast(128)
        val hints = mapOf(
            EncodeHintType.CHARACTER_SET to "UTF-8",
            EncodeHintType.MARGIN to 1,
            EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.M,
        )
        val matrix = QRCodeWriter().encode(content, BarcodeFormat.QR_CODE, side, side, hints)
        val width = matrix.width
        val height = matrix.height
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(MODULE_WHITE)
        for (y in 0 until height) {
            for (x in 0 until width) {
                if (matrix[x, y]) {
                    bitmap.setPixel(x, y, MODULE_BLACK)
                }
            }
        }
        bitmap
    }.getOrNull()
}