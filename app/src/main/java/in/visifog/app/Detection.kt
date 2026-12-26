package `in`.visifog.app

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageFormat
import android.graphics.Rect
import android.graphics.YuvImage
import androidx.camera.core.ImageProxy
import org.tensorflow.lite.Interpreter
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** One detected object, coordinates normalized 0..1 in the upright frame. */
data class DetectedBox(
    val label: String,
    val score: Float,
    val left: Float, val top: Float, val right: Float, val bottom: Float
)

/** Lane result, line endpoints normalized 0..1 in the upright frame. */
data class LaneResult(
    val detected: Boolean,
    val leftTopX: Float = 0f, val leftBottomX: Float = 0f,
    val rightTopX: Float = 0f, val rightBottomX: Float = 0f,
    val topY: Float = 0.45f, val bottomY: Float = 1f,
    val offset: Float = 0f,          // -1 (far left) .. +1 (far right) of lane centre
    val departing: Boolean = false
)

/** Upright grayscale frame extracted from a camera ImageProxy. */
class GrayFrame(val width: Int, val height: Int, val pixels: IntArray) {
    fun at(x: Int, y: Int): Int = pixels[y * width + x]
}

/**
 * Extracts the Y (luma) plane and rotates it upright according to the
 * sensor rotation, downsampling so the width is at most ~360 px.
 */
fun ImageProxy.toGrayFrame(): GrayFrame {
    val plane = planes[0]
    val buffer = plane.buffer
    val rowStride = plane.rowStride
    val pixelStride = plane.pixelStride
    val srcW = width
    val srcH = height
    val rotation = imageInfo.rotationDegrees
    val swap = rotation == 90 || rotation == 270
    val fullW = if (swap) srcH else srcW
    val fullH = if (swap) srcW else srcH
    val step = max(1, fullW / 360)
    val outW = fullW / step
    val outH = fullH / step
    val out = IntArray(outW * outH)
    val bytes = ByteArray(buffer.remaining())
    buffer.get(bytes)
    for (oy in 0 until outH) {
        for (ox in 0 until outW) {
            val ux = ox * step
            val uy = oy * step
            // upright -> sensor coordinates
            val sx: Int
            val sy: Int
            when (rotation) {
                90 -> { sx = uy; sy = srcH - 1 - ux }
                180 -> { sx = srcW - 1 - ux; sy = srcH - 1 - uy }
                270 -> { sx = srcW - 1 - uy; sy = ux }
                else -> { sx = ux; sy = uy }
            }
            val idx = sy * rowStride + sx * pixelStride
            out[oy * outW + ox] = if (idx in bytes.indices) bytes[idx].toInt() and 0xFF else 0
        }
    }
    return GrayFrame(outW, outH, out)
}

/**
 * Classical lane detection: bright-edge points in the lower half of the
 * frame, split left/right of centre, each side fitted with a straight
 * line (least squares + outlier rejection) and slope sanity checks.
 * Returns detected=false when the road markings are not visible, so the
 * app never draws a guessed lane.
 */
class LaneDetector {
    private var smoothLeft: FloatArray? = null   // [a, b] for x = a*y + b (normalized)
    private var smoothRight: FloatArray? = null
    private var departStreak = 0

    fun detect(frame: GrayFrame): LaneResult {
        val w = frame.width
        val h = frame.height
        if (w < 60 || h < 60) return LaneResult(false)
        val roiTop = (h * 0.45f).toInt()
        val leftPts = ArrayList<FloatArray>()
        val rightPts = ArrayList<FloatArray>()
        var y = roiTop
        while (y < h - 2) {
            var x = 3
            while (x < w - 3) {
                val c = frame.at(x, y)
                if (c > 110) {
                    val grad = abs(frame.at(x + 3, y) - frame.at(x - 3, y))
                    val above = frame.at(x, max(0, y - 3))
                    if (grad > 55 && c > above + 18) {
                        val nx = x.toFloat() / w
                        val ny = y.toFloat() / h
                        if (nx < 0.52f) leftPts.add(floatArrayOf(nx, ny))
                        if (nx > 0.48f) rightPts.add(floatArrayOf(nx, ny))
                        x += 4
                    }
                }
                x += 2
            }
            y += 3
        }
        val left = fitLine(leftPts, leftSide = true)
        val right = fitLine(rightPts, leftSide = false)
        if (left == null || right == null) {
            departStreak = 0
            return LaneResult(false)
        }
        smoothLeft = smooth(smoothLeft, left)
        smoothRight = smooth(smoothRight, right)
        val l = smoothLeft!!
        val r = smoothRight!!
        val topY = 0.45f
        val bottomY = 1.0f
        val lTop = l[0] * topY + l[1]
        val lBot = l[0] * bottomY + l[1]
        val rTop = r[0] * topY + r[1]
        val rBot = r[0] * bottomY + r[1]
        val laneWidth = rBot - lBot
        if (laneWidth < 0.18f || laneWidth > 1.15f) {
            departStreak = 0
            return LaneResult(false)
        }
        val centre = (lBot + rBot) / 2f
        val offset = (0.5f - centre) / (laneWidth / 2f)
        if (abs(offset) > 0.62f) departStreak++ else departStreak = 0
        return LaneResult(
            detected = true,
            leftTopX = lTop, leftBottomX = lBot,
            rightTopX = rTop, rightBottomX = rBot,
            topY = topY, bottomY = bottomY,
            offset = offset.coerceIn(-1.5f, 1.5f),
            departing = departStreak >= 3
        )
    }

    private fun smooth(prev: FloatArray?, next: FloatArray): FloatArray {
        if (prev == null) return next
        return floatArrayOf(prev[0] * 0.55f + next[0] * 0.45f, prev[1] * 0.55f + next[1] * 0.45f)
    }

    /** Fits x = a*y + b. Left lane must slope right going down (a>0), right lane a<0. */
    private fun fitLine(points: List<FloatArray>, leftSide: Boolean): FloatArray? {
        if (points.size < 28) return null
        var pts = points
        var result: FloatArray? = null
        repeat(3) {
            val n = pts.size
            if (n < 20) return null
            var sy = 0.0; var sx = 0.0; var syy = 0.0; var sxy = 0.0
            for (p in pts) {
                sx += p[0]; sy += p[1]; syy += p[1] * p[1]; sxy += p[0] * p[1]
            }
            val denom = n * syy - sy * sy
            if (abs(denom) < 1e-9) return null
            val a = ((n * sxy - sx * sy) / denom).toFloat()
            val b = ((sx - a * sy) / n).toFloat()
            result = floatArrayOf(a, b)
            // keep inliers only
            pts = pts.filter { abs(it[0] - (a * it[1] + b)) < 0.045f }
        }
        val r = result ?: return null
        if (pts.size < 20) return null
        val a = r[0]
        if (leftSide && (a < 0.12f || a > 1.7f)) return null
        if (!leftSide && (a > -0.12f || a < -1.7f)) return null
        val xBottom = a * 1f + r[1]
        if (leftSide && (xBottom < -0.15f || xBottom > 0.55f)) return null
        if (!leftSide && (xBottom < 0.45f || xBottom > 1.15f)) return null
        return r
    }
}

/** Rough visibility estimate from frame contrast in the road region. */
fun visibilityScore(frame: GrayFrame): Float {
    val w = frame.width; val h = frame.height
    var sum = 0.0; var sumSq = 0.0; var count = 0
    var y = (h * 0.4f).toInt()
    while (y < h) {
        var x = 0
        while (x < w) {
            val v = frame.at(x, y).toDouble()
            sum += v; sumSq += v * v; count++
            x += 4
        }
        y += 4
    }
    if (count == 0) return 1f
    val mean = sum / count
    val variance = max(0.0, sumSq / count - mean * mean)
    val std = kotlin.math.sqrt(variance)
    // Fog washes contrast out: low std-dev => low visibility.
    return (std / 55.0).toFloat().coerceIn(0f, 1f)
}

/**
 * On-device vehicle/person detection with the quantized SSD MobileNet
 * COCO model bundled in assets. Runs fully offline.
 */
class ObjectDetector(context: Context) {
    private val interpreter: Interpreter?
    private val inputSize = 300

    init {
        interpreter = try {
            val fd = context.assets.openFd("detect.tflite")
            val channel = java.io.FileInputStream(fd.fileDescriptor).channel
            val buffer = channel.map(FileChannel.MapMode.READ_ONLY, fd.startOffset, fd.declaredLength)
            Interpreter(buffer, Interpreter.Options().setNumThreads(4))
        } catch (e: Exception) {
            null
        }
    }

    val ready: Boolean get() = interpreter != null

    fun detect(bitmap: Bitmap): List<DetectedBox> {
        val interp = interpreter ?: return emptyList()
        val scaled = Bitmap.createScaledBitmap(bitmap, inputSize, inputSize, true)
        val input = ByteBuffer.allocateDirect(inputSize * inputSize * 3)
        input.order(ByteOrder.nativeOrder())
        val pixels = IntArray(inputSize * inputSize)
        scaled.getPixels(pixels, 0, inputSize, 0, 0, inputSize, inputSize)
        for (p in pixels) {
            input.put(((p shr 16) and 0xFF).toByte())
            input.put(((p shr 8) and 0xFF).toByte())
            input.put((p and 0xFF).toByte())
        }
        input.rewind()
        val boxes = Array(1) { Array(10) { FloatArray(4) } }
        val classes = Array(1) { FloatArray(10) }
        val scores = Array(1) { FloatArray(10) }
        val count = FloatArray(1)
        val outputs = mapOf<Int, Any>(0 to boxes, 1 to classes, 2 to scores, 3 to count)
        return try {
            interp.runForMultipleInputsOutputs(arrayOf(input), outputs)
            val result = ArrayList<DetectedBox>()
            val n = min(10, count[0].toInt())
            for (i in 0 until n) {
                val score = scores[0][i]
                if (score < 0.5f) continue
                val cls = classes[0][i].toInt()
                val label = when (cls) {
                    1 -> "Person"
                    2, 3, 4, 6, 8 -> "Vehicle"
                    else -> continue
                }
                val b = boxes[0][i]
                result.add(
                    DetectedBox(
                        label, score,
                        left = b[1].coerceIn(0f, 1f), top = b[0].coerceIn(0f, 1f),
                        right = b[3].coerceIn(0f, 1f), bottom = b[2].coerceIn(0f, 1f)
                    )
                )
            }
            result
        } catch (e: Exception) {
            emptyList()
        }
    }
}

/** Converts a YUV_420_888 ImageProxy to an upright Bitmap (for object detection). */
fun ImageProxy.toUprightBitmap(): Bitmap? {
    return try {
        val yPlane = planes[0]; val uPlane = planes[1]; val vPlane = planes[2]
        val ySize = yPlane.buffer.remaining()
        val uSize = uPlane.buffer.remaining()
        val vSize = vPlane.buffer.remaining()
        val nv21 = ByteArray(ySize + uSize + vSize)
        yPlane.buffer.get(nv21, 0, ySize)
        vPlane.buffer.get(nv21, ySize, vSize)
        uPlane.buffer.get(nv21, ySize + vSize, uSize)
        val yuv = YuvImage(nv21, ImageFormat.NV21, width, height, null)
        val out = ByteArrayOutputStream()
        yuv.compressToJpeg(Rect(0, 0, width, height), 80, out)
        val bytes = out.toByteArray()
        val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: return null
        val rotation = imageInfo.rotationDegrees
        if (rotation == 0) bmp else {
            val matrix = android.graphics.Matrix().apply { postRotate(rotation.toFloat()) }
            Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, matrix, true)
        }
    } catch (e: Exception) {
        null
    }
}
