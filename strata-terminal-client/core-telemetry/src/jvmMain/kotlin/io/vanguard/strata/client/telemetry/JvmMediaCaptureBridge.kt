package io.vanguard.strata.client.telemetry

import io.vanguard.strata.contracts.LedgerHasher
import io.vanguard.strata.contracts.StrataError
import io.vanguard.strata.contracts.StrataResult
import io.vanguard.strata.contracts.VectorMarkupAnnotation
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okio.FileSystem
import okio.Path.Companion.toPath
import okio.buffer
import java.awt.BasicStroke
import java.awt.Color
import java.awt.Font
import java.awt.RenderingHints
import java.awt.image.BufferedImage
import java.io.File
import java.util.UUID
import javax.imageio.IIOImage
import javax.imageio.ImageIO
import javax.imageio.ImageWriteParam
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sin

/**
 * JVM media processor generating downsampled annotated crack inspection JPEGs (max 2048px, 82% quality)
 * and computing streaming SHA-256 digests directly via Okio.
 */
class JvmMediaCaptureBridge(
    private val outputDir: File = File(System.getProperty("user.home"), ".vanguard-strata/media")
) : MediaCaptureBridge {
    override fun hasCameraPermission(): Boolean = true

    override suspend fun captureOrImportAnnotatedPhoto(
        sourceUriOrNull: String?,
        annotations: List<VectorMarkupAnnotation>
    ): StrataResult<CapturedCrackMedia, StrataError> = withContext(Dispatchers.IO) {
        outputDir.mkdirs()
        val sourceImage = sourceUriOrNull
            ?.let(::File)
            ?.takeIf { it.exists() }
            ?.let { ImageIO.read(it) }
            ?: generateSyntheticCrackInspectionBitmap()

        val scaled = downsampleIfNeeded(sourceImage)
        drawVectorMarkup(scaled, annotations)

        val targetFile = File(outputDir, "crack-${UUID.randomUUID()}.jpg")
        writeJpegWithQuality(scaled, targetFile)

        val okioPath = targetFile.absolutePath.toPath()
        val sha256 = FileSystem.SYSTEM.source(okioPath).buffer().use { buffered ->
            LedgerHasher.computeSourceSha256(buffered)
        }
        val size = FileSystem.SYSTEM.metadataOrNull(okioPath)?.size ?: targetFile.length()

        StrataResult.Success(
            CapturedCrackMedia(
                localFilePath = targetFile.absolutePath,
                photoSha256 = sha256,
                byteSize = size,
                widthPx = scaled.width,
                heightPx = scaled.height
            )
        )
    }

    private fun downsampleIfNeeded(input: BufferedImage): BufferedImage {
        val longest = max(input.width, input.height)
        if (longest <= MAX_EDGE_PX) {
            val copy = BufferedImage(input.width, input.height, BufferedImage.TYPE_INT_RGB)
            copy.createGraphics().apply {
                drawImage(input, 0, 0, null)
                dispose()
            }
            return copy
        }
        val ratio = MAX_EDGE_PX.toDouble() / longest.toDouble()
        val targetW = max(1, (input.width * ratio).toInt())
        val targetH = max(1, (input.height * ratio).toInt())
        val output = BufferedImage(targetW, targetH, BufferedImage.TYPE_INT_RGB)
        val g = output.createGraphics()
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR)
        g.drawImage(input, 0, 0, targetW, targetH, null)
        g.dispose()
        return output
    }

    private fun drawVectorMarkup(image: BufferedImage, annotations: List<VectorMarkupAnnotation>) {
        val g = image.createGraphics()
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
        g.color = Color(RED_R, RED_G, RED_B)
        g.stroke = BasicStroke(STROKE_WIDTH_PX)
        g.font = Font(Font.MONOSPACED, Font.BOLD, CALLOUT_FONT_PX)

        val w = image.width.toFloat()
        val h = image.height.toFloat()
        for (item in annotations) {
            when (item) {
                is VectorMarkupAnnotation.CircleHighlight -> {
                    val radius = item.radiusNormalized * max(w, h)
                    val cx = item.centerX * w
                    val cy = item.centerY * h
                    g.drawOval((cx - radius).toInt(), (cy - radius).toInt(), (radius * 2).toInt(), (radius * 2).toInt())
                }
                is VectorMarkupAnnotation.DirectionalArrow -> {
                    val x1 = (item.startX * w).toInt()
                    val y1 = (item.startY * h).toInt()
                    val x2 = (item.endX * w).toInt()
                    val y2 = (item.endY * h).toInt()
                    g.drawLine(x1, y1, x2, y2)
                    drawArrowHead(g, x1, y1, x2, y2)
                }
                is VectorMarkupAnnotation.MillimeterCallout -> {
                    g.drawString(item.labelText, (item.anchorX * w).toInt(), (item.anchorY * h).toInt())
                }
            }
        }
        g.dispose()
    }

    private fun drawArrowHead(g: java.awt.Graphics2D, x1: Int, y1: Int, x2: Int, y2: Int) {
        val angle = atan2((y2 - y1).toDouble(), (x2 - x1).toDouble())
        val leftX = x2 - (ARROW_HEAD_PX * cos(angle - ARROW_SPREAD_RAD)).toInt()
        val leftY = y2 - (ARROW_HEAD_PX * sin(angle - ARROW_SPREAD_RAD)).toInt()
        val rightX = x2 - (ARROW_HEAD_PX * cos(angle + ARROW_SPREAD_RAD)).toInt()
        val rightY = y2 - (ARROW_HEAD_PX * sin(angle + ARROW_SPREAD_RAD)).toInt()
        g.drawLine(x2, y2, leftX, leftY)
        g.drawLine(x2, y2, rightX, rightY)
    }

    private fun writeJpegWithQuality(image: BufferedImage, targetFile: File) {
        val writer = ImageIO.getImageWritersByFormatName("jpeg").next()
        try {
            val param = writer.defaultWriteParam.apply {
                compressionMode = ImageWriteParam.MODE_EXPLICIT
                compressionQuality = JPEG_QUALITY
            }
            ImageIO.createImageOutputStream(targetFile).use { stream ->
                writer.output = stream
                writer.write(null, IIOImage(image, null, null), param)
            }
        } finally {
            writer.dispose()
        }
    }

    private fun generateSyntheticCrackInspectionBitmap(): BufferedImage {
        val img = BufferedImage(SYNTH_WIDTH, SYNTH_HEIGHT, BufferedImage.TYPE_INT_RGB)
        val g = img.createGraphics()
        g.color = Color(CONCRETE_BG_R, CONCRETE_BG_G, CONCRETE_BG_B)
        g.fillRect(0, 0, SYNTH_WIDTH, SYNTH_HEIGHT)
        g.color = Color(CRACK_GRAY_R, CRACK_GRAY_G, CRACK_GRAY_B)
        g.stroke = BasicStroke(CRACK_STROKE_PX)
        g.drawLine(CRACK_X1, CRACK_Y1, CRACK_X2, CRACK_Y2)
        g.drawLine(CRACK_X2, CRACK_Y2, CRACK_X3, CRACK_Y3)
        g.dispose()
        return img
    }

    companion object {
        private const val MAX_EDGE_PX = 2_048
        private const val JPEG_QUALITY = 0.82f
        private const val RED_R = 239
        private const val RED_G = 68
        private const val RED_B = 68
        private const val STROKE_WIDTH_PX = 5f
        private const val CALLOUT_FONT_PX = 26
        private const val ARROW_HEAD_PX = 22.0
        private const val ARROW_SPREAD_RAD = 0.45
        private const val SYNTH_WIDTH = 1_280
        private const val SYNTH_HEIGHT = 720
        private const val CONCRETE_BG_R = 92
        private const val CONCRETE_BG_G = 98
        private const val CONCRETE_BG_B = 107
        private const val CRACK_GRAY_R = 28
        private const val CRACK_GRAY_G = 31
        private const val CRACK_GRAY_B = 36
        private const val CRACK_STROKE_PX = 4f
        private const val CRACK_X1 = 220
        private const val CRACK_Y1 = 160
        private const val CRACK_X2 = 640
        private const val CRACK_Y2 = 380
        private const val CRACK_X3 = 980
        private const val CRACK_Y3 = 520
    }
}
