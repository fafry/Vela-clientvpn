package com.happvpn.client.ui.screens

import android.Manifest
import android.content.pm.PackageManager
import android.net.Uri
import android.util.Size
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import com.happvpn.client.ui.theme.VelaBg
import com.happvpn.client.ui.theme.VelaEmerald
import com.happvpn.client.ui.theme.VelaRed
import com.happvpn.client.ui.theme.VelaText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.google.zxing.BinaryBitmap
import com.google.zxing.MultiFormatReader
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.happvpn.client.core.subscription.QrBitmapDecoder
import kotlinx.coroutines.launch
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

internal fun copyYPlaneTightly(
    data: ByteArray,
    width: Int,
    height: Int,
    rowStride: Int,
    pixelStride: Int,
): ByteArray {
    if (width <= 0 || height <= 0) return ByteArray(0)
    val safeRowStride = rowStride.coerceAtLeast(width)
    val safePixelStride = pixelStride.coerceAtLeast(1)
    val out = ByteArray(width * height)
    for (row in 0 until height) {
        val srcRowStart = row * safeRowStride
        val dstRowStart = row * width
        if (srcRowStart >= data.size) break
        if (safePixelStride == 1) {
            val available = (data.size - srcRowStart).coerceAtLeast(0)
            val copyLen = width.coerceAtMost(available)
            if (copyLen > 0) {
                System.arraycopy(data, srcRowStart, out, dstRowStart, copyLen)
            }
        } else {
            for (col in 0 until width) {
                val srcIdx = srcRowStart + col * safePixelStride
                if (srcIdx >= data.size) break
                out[dstRowStart + col] = data[srcIdx]
            }
        }
    }
    return out
}

@Composable
fun QrScannerScreen(
    onQrDetected: (String) -> Unit,
    onClose: () -> Unit,
) {
    BackHandler(onBack = onClose)
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()

    var hasCameraPermission by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
                PackageManager.PERMISSION_GRANTED
        )
    }
    var scanError by remember { mutableStateOf<String?>(null) }
    val handled = remember { AtomicBoolean(false) }

    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) { granted ->
        hasCameraPermission = granted
    }

    val galleryLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.GetContent(),
    ) { uri: Uri? ->
        if (uri != null) {
            scope.launch {
                val decoded = QrBitmapDecoder.decodeFromGalleryUri(context, uri)
                if (!decoded.isNullOrBlank()) {
                    handled.set(true)
                    onQrDetected(decoded)
                } else {
                    scanError = "QR-код не найден на выбранном изображении"
                }
            }
        }
    }

    LaunchedEffect(Unit) {
        if (!hasCameraPermission) {
            permissionLauncher.launch(Manifest.permission.CAMERA)
        }
    }

    val analysisExecutor = remember { Executors.newSingleThreadExecutor() }
    DisposableEffect(Unit) {
        onDispose { analysisExecutor.shutdown() }
    }

    Surface(
        color = VelaBg,
        modifier = Modifier
            .fillMaxSize()
            .statusBarsPadding()
            .navigationBarsPadding(),
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = onClose) {
                        Icon(
                            Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = "Назад",
                            tint = VelaText,
                        )
                    }
                    Text(
                        "Сканер QR-кода",
                        style = MaterialTheme.typography.titleLarge,
                        color = VelaText,
                    )
                }
                OutlinedButton(
                    onClick = { galleryLauncher.launch("image/*") },
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = VelaEmerald),
                ) {
                    Icon(Icons.Default.PhotoLibrary, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.size(6.dp))
                    Text("Галерея")
                }
            }

            if (!scanError.isNullOrBlank()) {
                Text(
                    text = scanError!!,
                    color = VelaRed,
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                )
            }

            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
                contentAlignment = Alignment.Center,
            ) {
                if (hasCameraPermission) {
                    AndroidView(
                        modifier = Modifier.fillMaxSize(),
                        factory = { ctx ->
                            val previewView = PreviewView(ctx)
                            val providerFuture = ProcessCameraProvider.getInstance(ctx)
                            val reader = MultiFormatReader()

                            providerFuture.addListener({
                                val provider = providerFuture.get()
                                val preview = Preview.Builder().build().apply {
                                    surfaceProvider = previewView.surfaceProvider
                                }
                                val analysis = ImageAnalysis.Builder()
                                    .setTargetResolution(Size(1280, 720))
                                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                                    .build()
                                    .apply {
                                        setAnalyzer(analysisExecutor) { imageProxy ->
                                            try {
                                                if (!handled.get() && imageProxy.planes.isNotEmpty()) {
                                                    runCatching {
                                                        val plane = imageProxy.planes[0]
                                                        val buffer = plane.buffer
                                                        val rawBytes = ByteArray(buffer.remaining())
                                                        buffer.get(rawBytes)
                                                        val yBytes = copyYPlaneTightly(
                                                            data = rawBytes,
                                                            width = imageProxy.width,
                                                            height = imageProxy.height,
                                                            rowStride = plane.rowStride,
                                                            pixelStride = plane.pixelStride,
                                                        )
                                                        val source = PlanarYUVLuminanceSource(
                                                            yBytes,
                                                            imageProxy.width,
                                                            imageProxy.height,
                                                            0,
                                                            0,
                                                            imageProxy.width,
                                                            imageProxy.height,
                                                            false,
                                                        )
                                                        val bitmap = BinaryBitmap(HybridBinarizer(source))
                                                        val result = reader.decode(bitmap)
                                                        if (result != null && result.text.isNotBlank() &&
                                                            handled.compareAndSet(false, true)
                                                        ) {
                                                            ContextCompat.getMainExecutor(ctx).execute {
                                                                onQrDetected(result.text)
                                                            }
                                                        }
                                                    }
                                                }
                                            } finally {
                                                imageProxy.close()
                                            }
                                        }
                                    }

                                runCatching {
                                    provider.unbindAll()
                                    provider.bindToLifecycle(
                                        lifecycleOwner,
                                        CameraSelector.DEFAULT_BACK_CAMERA,
                                        preview,
                                        analysis,
                                    )
                                }
                            }, ContextCompat.getMainExecutor(ctx))
                            previewView
                        },
                    )

                    Box(
                        modifier = Modifier
                            .size(230.dp)
                            .border(
                                width = 2.dp,
                                color = MaterialTheme.colorScheme.primary,
                                shape = RoundedCornerShape(18.dp),
                            )
                    )
                } else {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                        modifier = Modifier.padding(24.dp),
                    ) {
                        Text("Для сканирования QR-кода нужен доступ к камере, либо выберите изображение из галереи.")
                        Button(onClick = { permissionLauncher.launch(Manifest.permission.CAMERA) }) {
                            Text("Разрешить камеру")
                        }
                    }
                }
            }
            Spacer(modifier = Modifier.height(12.dp))
        }
    }
}
