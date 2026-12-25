package com.velavpn.client.core.subscription

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.ChecksumException
import com.google.zxing.DecodeHintType
import com.google.zxing.EncodeHintType
import com.google.zxing.FormatException
import com.google.zxing.MultiFormatReader
import com.google.zxing.NotFoundException
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.WriterException
import com.google.zxing.common.BitMatrix
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException

/**
 * Unified ZXing QR encoder/decoder helper with strict UTF-8 payload limits
 * and OOM-safe bitmap downsampling for gallery imports.
 */
object QrCodeCodec {

    const val MAX_QR_PAYLOAD_BYTES = 2200

    /**
     * Upper bound on decoded QR UTF-8 payload size.
     * Standard QR Code version 40 (Byte mode, ECC L) holds at most ~2953 bytes;
     * 4096 bytes allows minor framing overhead while blocking oversized payloads.
     */
    const val MAX_QR_DECODE_PAYLOAD_BYTES = 4096

    const val MAX_GALLERY_DIMENSION_PX = 1600
    const val MAX_DECODE_PIXEL_COUNT = MAX_GALLERY_DIMENSION_PX * MAX_GALLERY_DIMENSION_PX

    private const val QUIET_ZONE_MODULES = 2
    private const val COLOR_BLACK = 0xFF000000.toInt()
    private const val COLOR_WHITE = 0xFFFFFFFF.toInt()

    private val decodeHints: Map<DecodeHintType, Any> = mapOf(
        DecodeHintType.TRY_HARDER to true,
        DecodeHintType.CHARACTER_SET to "UTF-8",
        DecodeHintType.POSSIBLE_FORMATS to listOf(BarcodeFormat.QR_CODE),
    )

    internal fun isPayloadWithinDecodeLimit(
        text: String,
        maxBytes: Int = MAX_QR_DECODE_PAYLOAD_BYTES,
    ): Boolean = text.toByteArray(Charsets.UTF_8).size <= maxBytes

    internal fun validateDecodeDimensions(
        width: Int,
        height: Int,
        maxPixels: Int = MAX_DECODE_PIXEL_COUNT,
    ): Boolean {
        if (width <= 0 || height <= 0 || maxPixels <= 0) return false
        return width.toLong() * height.toLong() <= maxPixels.toLong()
    }

    fun encodeToBitMatrix(payload: String, sizePx: Int = 640): Result<BitMatrix> {
        if (payload.isBlank()) {
            return Result.failure(IllegalArgumentException("Пустые данные для генерации QR-кода"))
        }
        val byteLen = payload.toByteArray(Charsets.UTF_8).size
        if (byteLen > MAX_QR_PAYLOAD_BYTES) {
            return Result.failure(
                IllegalArgumentException(
                    "Данные превышают лимит QR-кода ($byteLen > $MAX_QR_PAYLOAD_BYTES байт). Скопируйте текст.",
                ),
            )
        }
        val side = sizePx.coerceAtLeast(128)
        val hints = mapOf(
            EncodeHintType.CHARACTER_SET to "UTF-8",
            EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.M,
            EncodeHintType.MARGIN to QUIET_ZONE_MODULES,
        )
        return try {
            Result.success(QRCodeWriter().encode(payload, BarcodeFormat.QR_CODE, side, side, hints))
        } catch (e: WriterException) {
            Result.failure(e)
        } catch (e: IllegalArgumentException) {
            Result.failure(e)
        }
    }

    fun encodeToBitmap(payload: String, sizePx: Int = 640): Result<Bitmap> {
        val matrix = encodeToBitMatrix(payload, sizePx).getOrElse { return Result.failure(it) }
        return try {
            val width = matrix.width
            val height = matrix.height
            val pixels = IntArray(width * height)
            for (y in 0 until height) {
                val rowOffset = y * width
                for (x in 0 until width) {
                    pixels[rowOffset + x] = if (matrix[x, y]) COLOR_BLACK else COLOR_WHITE
                }
            }
            Result.success(
                Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).apply {
                    setPixels(pixels, 0, width, 0, 0, width, height)
                },
            )
        } catch (e: IllegalArgumentException) {
            Result.failure(e)
        }
    }

    fun decodeBitMatrix(matrix: BitMatrix): String? {
        val width = matrix.width
        val height = matrix.height
        if (!validateDecodeDimensions(width, height)) return null
        val pixels = IntArray(width * height)
        for (y in 0 until height) {
            val offset = y * width
            for (x in 0 until width) {
                pixels[offset + x] = if (matrix[x, y]) COLOR_BLACK else COLOR_WHITE
            }
        }
        val source = RGBLuminanceSource(width, height, pixels)
        val binary = BinaryBitmap(HybridBinarizer(source))
        return decodeBinaryBitmap(binary)
    }

    fun decodeBitmap(bitmap: Bitmap): String? {
        val width = bitmap.width
        val height = bitmap.height
        if (!validateDecodeDimensions(width, height)) return null
        val pixels = IntArray(width * height)
        bitmap.getPixels(pixels, 0, width, 0, 0, width, height)
        val source = RGBLuminanceSource(width, height, pixels)
        val binary = BinaryBitmap(HybridBinarizer(source))
        return decodeBinaryBitmap(binary)
    }

    internal fun decodeBinaryBitmap(binary: BinaryBitmap): String? {
        val raw = try {
            MultiFormatReader().decode(binary, decodeHints).text
        } catch (_: NotFoundException) {
            null
        } catch (_: FormatException) {
            null
        } catch (_: ChecksumException) {
            null
        } catch (_: IllegalArgumentException) {
            null
        } ?: return null
        return raw.takeIf { isPayloadWithinDecodeLimit(it) }
    }

    fun calculateInSampleSize(
        rawWidth: Int,
        rawHeight: Int,
        maxDimPx: Int = MAX_GALLERY_DIMENSION_PX,
    ): Int {
        if (rawWidth <= 0 || rawHeight <= 0 || maxDimPx <= 0) return 1
        var sample = 1
        val maxRaw = maxOf(rawWidth, rawHeight)
        while ((maxRaw / sample) > maxDimPx) {
            sample *= 2
        }
        return sample
    }

    suspend fun decodeFromGalleryUri(
        context: Context,
        uri: Uri,
        maxDimPx: Int = MAX_GALLERY_DIMENSION_PX,
    ): String? = withContext(Dispatchers.IO) {
        val resolver = context.contentResolver
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        val boundsOk = try {
            resolver.openInputStream(uri)?.use { stream ->
                BitmapFactory.decodeStream(stream, null, bounds)
                true
            } ?: false
        } catch (_: IOException) {
            false
        } catch (_: SecurityException) {
            false
        } catch (_: IllegalArgumentException) {
            false
        }
        if (!boundsOk || bounds.outWidth <= 0 || bounds.outHeight <= 0) return@withContext null

        val decodeOpts = BitmapFactory.Options().apply {
            inSampleSize = calculateInSampleSize(bounds.outWidth, bounds.outHeight, maxDimPx)
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        val bitmap = try {
            resolver.openInputStream(uri)?.use { stream ->
                BitmapFactory.decodeStream(stream, null, decodeOpts)
            }
        } catch (_: IOException) {
            null
        } catch (_: SecurityException) {
            null
        } catch (_: IllegalArgumentException) {
            null
        } ?: return@withContext null

        try {
            decodeBitmap(bitmap)
        } finally {
            if (!bitmap.isRecycled) {
                bitmap.recycle()
            }
        }
    }
}
