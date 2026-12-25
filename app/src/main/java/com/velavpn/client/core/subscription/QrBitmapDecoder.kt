package com.velavpn.client.core.subscription

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri

@Deprecated(
    message = "Use QrCodeCodec directly for OOM-safe downsampling and payload limits.",
    replaceWith = ReplaceWith("QrCodeCodec"),
)
object QrBitmapDecoder {

    suspend fun decodeFromGalleryUri(context: Context, uri: Uri): String? =
        QrCodeCodec.decodeFromGalleryUri(context, uri)

    fun decodeBitmap(bitmap: Bitmap): String? =
        QrCodeCodec.decodeBitmap(bitmap)
}
