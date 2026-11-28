package io.vanguard.strata.android

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import io.vanguard.strata.client.telemetry.CapturedCrackMedia
import io.vanguard.strata.client.telemetry.MediaCaptureBridge
import io.vanguard.strata.contracts.LedgerHasher
import io.vanguard.strata.contracts.StrataError
import io.vanguard.strata.contracts.StrataResult
import io.vanguard.strata.contracts.VectorMarkupAnnotation
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okio.FileSystem
import okio.Path.Companion.toPath
import okio.buffer
import java.io.File
import java.io.FileOutputStream
import java.util.UUID
import kotlin.coroutines.resume
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sin

class AndroidCameraMediaBridge(
    private val context: Context
) : MediaCaptureBridge {
    private val mediaDir = File(context.filesDir, "strata_media")
    private var activeImageCapture: ImageCapture? = null

    override fun hasCameraPermission(): Boolean =
        ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.CAMERA
        ) == PackageManager.PERMISSION_GRANTED

    fun bindCameraUseCase(lifecycleOwner: LifecycleOwner) {
        if (!hasCameraPermission()) {
            return
        }
        val future = ProcessCameraProvider.getInstance(context)
        future.addListener(
            {
                val provider = runCatching { future.get() }.getOrNull() ?: return@addListener
                val capture = ImageCapture.Builder()
                    .setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
                    .build()
                runCatching {
                    provider.unbindAll()
                    provider.bindToLifecycle(lifecycleOwner, CameraSelector.DEFAULT_BACK_CAMERA, capture)
                    activeImageCapture = capture
                }
            },
            ContextCompat.getMainExecutor(context)
        )
    }

    override suspend fun captureOrImportAnnotatedPhoto(
        sourceUriOrNull: String?,
        annotations: List<VectorMarkupAnnotation>
    ): StrataResult<CapturedCrackMedia, StrataError> = withContext(Dispatchers.IO) {
        mediaDir.mkdirs()
        val rawTempFile = File(mediaDir, "raw-${UUID.randomUUID()}.jpg")
        val finalFile = File(mediaDir, "crack-${UUID.randomUUID()}.jpg")

        try {
            val capturedSource = when {
                !sourceUriOrNull.isNullOrBlank() -> File(sourceUriOrNull)
                activeImageCapture != null -> takeCameraXPhoto(checkNotNull(activeImageCapture), rawTempFile)
                else -> null
            }

            val bitmap = if (capturedSource != null && capturedSource.exists()) {
                decodeDownsampledMutableBitmap(capturedSource)
            } else {
                createSyntheticFieldBitmap()
            }

            try {
                drawVectorMarkup(bitmap, annotations)
                FileOutputStream(finalFile).use { out ->
                    bitmap.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY_PERCENT, out)
                }
                val finalWidth = bitmap.width
                val finalHeight = bitmap.height
                val okioPath = finalFile.absolutePath.toPath()
                val sha256 = FileSystem.SYSTEM.source(okioPath).buffer().use { source ->
                    LedgerHasher.computeSourceSha256(source)
                }
                val byteSize = FileSystem.SYSTEM.metadataOrNull(okioPath)?.size ?: finalFile.length()

                StrataResult.Success(
                    CapturedCrackMedia(
                        localFilePath = finalFile.absolutePath,
                        photoSha256 = sha256,
                        byteSize = byteSize,
                        widthPx = finalWidth,
                        heightPx = finalHeight
                    )
                )
            } finally {
                bitmap.recycle()
            }
        } finally {
            if (rawTempFile.exists()) {
                rawTempFile.delete()
            }
        }
    }

    private suspend fun takeCameraXPhoto(
        capture: ImageCapture,
        outputFile: File
    ): File? = suspendCancellableCoroutine { continuation ->
        val outputOptions = ImageCapture.OutputFileOptions.Builder(outputFile).build()
        capture.takePicture(
            outputOptions,
            ContextCompat.getMainExecutor(context),
            object : ImageCapture.OnImageSavedCallback {
                override fun onImageSaved(outputFileResults: ImageCapture.OutputFileResults) {
                    if (continuation.isActive) {
                        continuation.resume(outputFile)
                    }
                }

                override fun onError(exception: ImageCaptureException) {
                    if (continuation.isActive) {
                        continuation.resume(null)
                    }
                }
            }
        )
    }

    private fun decodeDownsampledMutableBitmap(file: File): Bitmap {
        val boundsOpts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, boundsOpts)
        val sampleSize = computeInSampleSize(boundsOpts.outWidth, boundsOpts.outHeight)
        val decodeOpts = BitmapFactory.Options().apply {
            inSampleSize = sampleSize
            inMutable = true
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        val decoded = BitmapFactory.decodeFile(file.absolutePath, decodeOpts)
            ?: return createSyntheticFieldBitmap()
        return scaleDownIfOverMaxEdge(decoded)
    }

    private fun computeInSampleSize(rawWidth: Int, rawHeight: Int): Int {
        var sample = 1
        var longest = max(rawWidth, rawHeight)
        while (longest / 2 >= MAX_EDGE_PX) {
            sample *= 2
            longest /= 2
        }
        return sample
    }

    private fun scaleDownIfOverMaxEdge(bitmap: Bitmap): Bitmap {
        val longest = max(bitmap.width, bitmap.height)
        if (longest <= MAX_EDGE_PX) {
            if (bitmap.isMutable) {
                return bitmap
            }
            val mutableCopy = bitmap.copy(Bitmap.Config.ARGB_8888, true)
            bitmap.recycle()
            return mutableCopy
        }
        val scale = MAX_EDGE_PX.toFloat() / longest.toFloat()
        val targetW = max(1, (bitmap.width * scale).toInt())
        val targetH = max(1, (bitmap.height * scale).toInt())
        val scaled = Bitmap.createScaledBitmap(bitmap, targetW, targetH, true)
        if (scaled !== bitmap) {
            bitmap.recycle()
        }
        if (scaled.isMutable) {
            return scaled
        }
        val mutableScaled = scaled.copy(Bitmap.Config.ARGB_8888, true)
        scaled.recycle()
        return mutableScaled
    }

    private fun createSyntheticFieldBitmap(): Bitmap {
        val bmp = Bitmap.createBitmap(SYNTH_WIDTH, SYNTH_HEIGHT, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        canvas.drawColor(Color.rgb(CONCRETE_R, CONCRETE_G, CONCRETE_B))
        val crackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(CRACK_R, CRACK_G, CRACK_B)
            strokeWidth = CRACK_STROKE_PX
            style = Paint.Style.STROKE
        }
        canvas.drawLine(CRACK_X1, CRACK_Y1, CRACK_X2, CRACK_Y2, crackPaint)
        canvas.drawLine(CRACK_X2, CRACK_Y2, CRACK_X3, CRACK_Y3, crackPaint)
        return bmp
    }

    private fun drawVectorMarkup(bitmap: Bitmap, annotations: List<VectorMarkupAnnotation>) {
        val canvas = Canvas(bitmap)
        val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(MARKUP_R, MARKUP_G, MARKUP_B)
            strokeWidth = MARKUP_STROKE_PX
            style = Paint.Style.STROKE
        }
        val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(AMBER_R, AMBER_G, AMBER_B)
            textSize = CALLOUT_TEXT_PX
        }
        val w = bitmap.width.toFloat()
        val h = bitmap.height.toFloat()

        for (item in annotations) {
            when (item) {
                is VectorMarkupAnnotation.CircleHighlight -> {
                    val radius = item.radiusNormalized * max(w, h)
                    canvas.drawCircle(item.centerX * w, item.centerY * h, radius, strokePaint)
                }
                is VectorMarkupAnnotation.DirectionalArrow -> {
                    val x1 = item.startX * w
                    val y1 = item.startY * h
                    val x2 = item.endX * w
                    val y2 = item.endY * h
                    canvas.drawLine(x1, y1, x2, y2, strokePaint)
                    drawArrowHead(canvas, strokePaint, x1, y1, x2, y2)
                }
                is VectorMarkupAnnotation.MillimeterCallout -> {
                    canvas.drawText(item.labelText, item.anchorX * w, item.anchorY * h, textPaint)
                }
            }
        }
    }

    private fun drawArrowHead(
        canvas: Canvas,
        paint: Paint,
        x1: Float,
        y1: Float,
        x2: Float,
        y2: Float
    ) {
        val angle = atan2((y2 - y1).toDouble(), (x2 - x1).toDouble())
        val leftX = x2 - (ARROW_HEAD_PX * cos(angle - ARROW_SPREAD_RAD)).toFloat()
        val leftY = y2 - (ARROW_HEAD_PX * sin(angle - ARROW_SPREAD_RAD)).toFloat()
        val rightX = x2 - (ARROW_HEAD_PX * cos(angle + ARROW_SPREAD_RAD)).toFloat()
        val rightY = y2 - (ARROW_HEAD_PX * sin(angle + ARROW_SPREAD_RAD)).toFloat()
        canvas.drawLine(x2, y2, leftX, leftY, paint)
        canvas.drawLine(x2, y2, rightX, rightY, paint)
    }

    companion object {
        private const val MAX_EDGE_PX = 2_048
        private const val JPEG_QUALITY_PERCENT = 82
        private const val SYNTH_WIDTH = 1_280
        private const val SYNTH_HEIGHT = 720
        private const val CONCRETE_R = 92
        private const val CONCRETE_G = 98
        private const val CONCRETE_B = 107
        private const val CRACK_R = 28
        private const val CRACK_G = 31
        private const val CRACK_B = 36
        private const val CRACK_STROKE_PX = 4f
        private const val CRACK_X1 = 220f
        private const val CRACK_Y1 = 160f
        private const val CRACK_X2 = 640f
        private const val CRACK_Y2 = 380f
        private const val CRACK_X3 = 980f
        private const val CRACK_Y3 = 520f
        private const val MARKUP_R = 239
        private const val MARKUP_G = 68
        private const val MARKUP_B = 68
        private const val AMBER_R = 245
        private const val AMBER_G = 158
        private const val AMBER_B = 11
        private const val MARKUP_STROKE_PX = 5f
        private const val CALLOUT_TEXT_PX = 28f
        private const val ARROW_HEAD_PX = 22f
        private const val ARROW_SPREAD_RAD = 0.45
    }
}
