package com.velavpn.client.ui.screens

import android.Manifest
import android.content.pm.PackageManager
import android.net.Uri
import android.util.Size
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.Preview
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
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
import androidx.compose.material.icons.rounded.FlashOff
import androidx.compose.material.icons.rounded.FlashOn
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import com.velavpn.client.ui.components.VelaOledBackground
import com.velavpn.client.ui.components.VelaScreenHeader
import com.velavpn.client.ui.theme.VelaBg
import com.velavpn.client.ui.theme.VelaEmerald
import com.velavpn.client.ui.theme.VelaRed
import com.velavpn.client.ui.theme.VelaText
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
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.velavpn.client.core.subscription.QrCodeCodec
import kotlinx.coroutines.launch
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

internal fun copyYPlaneTightly(
    data: ByteArray,
    width: Int,
    height: Int,
    rowStride: Int,
    pixelStride: Int,
    reuseOut: ByteArray? = null,
): ByteArray {
    if (width <= 0 || height <= 0) return ByteArray(0)
    val safeRowStride = rowStride.coerceAtLeast(width)
    val safePixelStride = pixelStride.coerceAtLeast(1)
    val needed = width * height
    val out = if (reuseOut != null && reuseOut.size == needed) reuseOut else ByteArray(needed)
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
    var torchEnabled by remember { mutableStateOf(false) }
    var hasFlashUnit by remember { mutableStateOf(false) }
    var activeCamera by remember { mutableStateOf<Camera?>(null) }
    var cameraProviderRef by remember { mutableStateOf<ProcessCameraProvider?>(null) }
    val handled = remember { AtomicBoolean(false) }

    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) { granted ->
        hasCameraPermission = granted
    }

    val galleryLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia(),
    ) { uri: Uri? ->
        if (uri != null) {
            scope.launch {
                val decoded = QrCodeCodec.decodeFromGalleryUri(context, uri)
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

    LaunchedEffect(torchEnabled, activeCamera, hasFlashUnit) {
        val cam = activeCamera
        if (cam != null && hasFlashUnit) {
            runCatching { cam.cameraControl.enableTorch(torchEnabled) }
        }
    }

    val analysisExecutor = remember { Executors.newSingleThreadExecutor() }
    val disposed = remember { AtomicBoolean(false) }
    DisposableEffect(Unit) {
        onDispose {
            disposed.set(true)
            runCatching {
                if (hasFlashUnit) activeCamera?.cameraControl?.enableTorch(false)
            }
            runCatching { cameraProviderRef?.unbindAll() }
            activeCamera = null
            cameraProviderRef = null
            analysisExecutor.shutdown()
        }
    }

    Surface(
        color = VelaBg,
        modifier = Modifier
            .fillMaxSize()
            .statusBarsPadding()
            .navigationBarsPadding(),
    ) {
        VelaOledBackground {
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
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (hasCameraPermission && hasFlashUnit) {
                        IconButton(onClick = { torchEnabled = !torchEnabled }) {
                            Icon(
                                imageVector = if (torchEnabled) Icons.Rounded.FlashOn else Icons.Rounded.FlashOff,
                                contentDescription = if (torchEnabled) "Выключить фонарик" else "Включить фонарик",
                                tint = if (torchEnabled) VelaEmerald else VelaText,
                            )
                        }
                    }
                    OutlinedButton(
                        onClick = {
                            galleryLauncher.launch(
                                PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly),
                            )
                        },
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = VelaEmerald),
                    ) {
                        Icon(Icons.Default.PhotoLibrary, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.size(6.dp))
                        Text("Галерея")
                    }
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

                            providerFuture.addListener({
                                if (disposed.get() || analysisExecutor.isShutdown) return@addListener
                                val provider = runCatching { providerFuture.get() }.getOrElse { err ->
                                    scanError = "Ошибка камеры: ${err.message ?: err::class.java.simpleName}"
                                    return@addListener
                                }
                                if (disposed.get() || analysisExecutor.isShutdown) return@addListener
                                val preview = Preview.Builder().build().apply {
                                    surfaceProvider = previewView.surfaceProvider
                                }
                                val resolutionSelector = ResolutionSelector.Builder()
                                    .setResolutionStrategy(
                                        ResolutionStrategy(
                                            Size(1280, 720),
                                            ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER,
                                        ),
                                    )
                                    .build()
                                val analysis = ImageAnalysis.Builder()
                                    .setResolutionSelector(resolutionSelector)
                                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                                    .build()
                                    .apply {
                                        // Reuse frame buffers on the single-threaded analysisExecutor to avoid ~55 MB/s GC churn.
                                        var rawScratch = ByteArray(0)
                                        var yScratch = ByteArray(0)
                                        setAnalyzer(analysisExecutor) { imageProxy ->
                                            try {
                                                if (!handled.get() && imageProxy.planes.isNotEmpty()) {
                                                    val plane = imageProxy.planes[0]
                                                    val buffer = plane.buffer
                                                    val remaining = buffer.remaining()
                                                    if (rawScratch.size < remaining) {
                                                        rawScratch = ByteArray(remaining)
                                                    }
                                                    buffer.get(rawScratch, 0, remaining)
                                                    val w = imageProxy.width
                                                    val h = imageProxy.height
                                                    val yBytes = copyYPlaneTightly(
                                                        data = rawScratch,
                                                        width = w,
                                                        height = h,
                                                        rowStride = plane.rowStride,
                                                        pixelStride = plane.pixelStride,
                                                        reuseOut = yScratch,
                                                    )
                                                    yScratch = yBytes
                                                    val source = PlanarYUVLuminanceSource(
                                                        yBytes,
                                                        w,
                                                        h,
                                                        0,
                                                        0,
                                                        w,
                                                        h,
                                                        false,
                                                    )
                                                    val bitmap = BinaryBitmap(HybridBinarizer(source))
                                                    val text = QrCodeCodec.decodeBinaryBitmap(bitmap)
                                                    if (!text.isNullOrBlank() && handled.compareAndSet(false, true)) {
                                                        ContextCompat.getMainExecutor(ctx).execute {
                                                            onQrDetected(text)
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
                                    val camera = provider.bindToLifecycle(
                                        lifecycleOwner,
                                        CameraSelector.DEFAULT_BACK_CAMERA,
                                        preview,
                                        analysis,
                                    )
                                    cameraProviderRef = provider
                                    activeCamera = camera
                                    hasFlashUnit = camera.cameraInfo.hasFlashUnit()
                                }.onFailure { err ->
                                    scanError = "Ошибка камеры: ${err.message ?: err::class.java.simpleName}"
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
}
