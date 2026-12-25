package com.velavpn.client.ui.components

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.drawable.Drawable
import android.util.LruCache
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.velavpn.client.ui.theme.VelaEmerald
import com.velavpn.client.ui.theme.VelaSurfaceHigh
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * In-memory LRU cache of installed app icons loaded off the main thread so
 * Per-App Split Tunneling lists scroll at 120 FPS without frame drops.
 */
object AppIconCache {

    private const val MAX_ENTRIES = 180

    private val cache: LruCache<String, ImageBitmap> = object : LruCache<String, ImageBitmap>(MAX_ENTRIES) {
        override fun sizeOf(key: String, value: ImageBitmap): Int = 1
    }

    fun getCached(packageName: String): ImageBitmap? = synchronized(cache) {
        cache.get(packageName)
    }

    suspend fun loadIcon(
        context: Context,
        packageName: String,
        sizePx: Int = 96,
    ): ImageBitmap? = withContext(Dispatchers.IO) {
        if (packageName.isBlank()) return@withContext null
        getCached(packageName)?.let { return@withContext it }

        val loaded = runCatching {
            val drawable: Drawable = context.packageManager.getApplicationIcon(packageName)
            drawableToBitmap(drawable, sizePx).asImageBitmap()
        }.getOrNull() ?: return@withContext null

        synchronized(cache) {
            cache.put(packageName, loaded)
        }
        loaded
    }

    private fun drawableToBitmap(drawable: Drawable, sizePx: Int): Bitmap {
        val size = sizePx.coerceAtLeast(1)
        val out = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        canvas.drawColor(Color.TRANSPARENT)

        val iw = drawable.intrinsicWidth.coerceAtLeast(1)
        val ih = drawable.intrinsicHeight.coerceAtLeast(1)
        val scale = minOf(size.toFloat() / iw, size.toFloat() / ih)
        val drawW = iw * scale
        val drawH = ih * scale

        drawable.setBounds(
            ((size - drawW) / 2f).toInt(),
            ((size - drawH) / 2f).toInt(),
            ((size + drawW) / 2f).toInt(),
            ((size + drawH) / 2f).toInt(),
        )
        drawable.draw(canvas)
        return out
    }
}

@Composable
fun AsyncAppIcon(
    packageName: String,
    appLabel: String,
    modifier: Modifier = Modifier.size(36.dp),
) {
    val context = LocalContext.current
    var icon by remember(packageName) { mutableStateOf(AppIconCache.getCached(packageName)) }

    LaunchedEffect(packageName) {
        if (icon == null) {
            icon = AppIconCache.loadIcon(context = context, packageName = packageName)
        }
    }

    val currentIcon = icon
    if (currentIcon != null) {
        Image(
            bitmap = currentIcon,
            contentDescription = null,
            modifier = modifier.clip(RoundedCornerShape(10.dp)),
            contentScale = ContentScale.Fit,
        )
    } else {
        Box(
            modifier = modifier
                .clip(RoundedCornerShape(10.dp))
                .background(VelaSurfaceHigh),
            contentAlignment = Alignment.Center,
        ) {
            val letter = appLabel.trim().firstOrNull()?.uppercaseChar()?.toString().orEmpty()
            Text(
                text = letter,
                color = VelaEmerald,
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
            )
        }
    }
}
