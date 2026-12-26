package `in`.visifog.app

import android.Manifest
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.media.MediaPlayer
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.provider.MediaStore
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.video.FallbackStrategy
import androidx.camera.video.MediaStoreOutputOptions
import androidx.camera.video.Quality
import androidx.camera.video.QualitySelector
import androidx.camera.video.Recorder
import androidx.camera.video.Recording
import androidx.camera.video.VideoCapture
import androidx.camera.video.VideoRecordEvent
import androidx.camera.view.PreviewView
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.DirectionsCar
import androidx.compose.material.icons.filled.Fullscreen
import androidx.compose.material.icons.filled.FullscreenExit
import androidx.compose.material.icons.filled.Navigation
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.PhotoCamera
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.WarningAmber
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import kotlinx.coroutines.delay
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

enum class FogMode(val label: String) {
    LIGHT("Light fog"), DENSE("Dense fog"), NIGHT("Night"), OFF("Off")
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        // Ask the panel for its highest refresh rate (120 Hz where supported).
        try {
            val modes = if (Build.VERSION.SDK_INT >= 30) display?.supportedModes
            else @Suppress("DEPRECATION") windowManager.defaultDisplay.supportedModes
            val best = modes?.maxByOrNull { it.refreshRate }
            if (best != null && best.refreshRate > 60f) {
                val attrs = window.attributes
                attrs.preferredRefreshRate = best.refreshRate
                window.attributes = attrs
            }
        } catch (_: Exception) {
        }
        setContent {
            MaterialTheme {
                VisiFogApp(onExit = { finish() })
            }
        }
    }
}

private fun hasPermission(context: Context, permission: String): Boolean =
    ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED

/** Enhancement colour matrix for a mode, lerped by strength 0..1. */
private fun enhancementMatrix(mode: FogMode, strength: Float): ColorMatrix {
    if (mode == FogMode.OFF || strength <= 0f) return ColorMatrix()
    val params = when (mode) {
        FogMode.LIGHT -> floatArrayOf(1.28f, 10f, 1.18f, -4f, 0f, 3f)
        FogMode.DENSE -> floatArrayOf(1.58f, 16f, 1.32f, -9f, -3f, 5f)
        FogMode.NIGHT -> floatArrayOf(1.18f, 46f, 0.92f, 2f, 4f, 8f)
        FogMode.OFF -> floatArrayOf(1f, 0f, 1f, 0f, 0f, 0f)
    }
    val contrast = params[0]; val brightness = params[1]; val saturation = params[2]
    val rOff = params[3]; val gOff = params[4]; val bOff = params[5]
    val t = strength.coerceIn(0f, 1f)
    val c = 1f + (contrast - 1f) * t
    val b = brightness * t
    val s = 1f + (saturation - 1f) * t
    // saturation matrix
    val inv = 1f - s
    val r = 0.213f * inv; val g = 0.715f * inv; val bl = 0.072f * inv
    val sat = ColorMatrix(
        floatArrayOf(
            r + s, g, bl, 0f, 0f,
            r, g + s, bl, 0f, 0f,
            r, g, bl + s, 0f, 0f,
            0f, 0f, 0f, 1f, 0f
        )
    )
    val translate = (1f - c) * 127.5f + b
    val con = ColorMatrix(
        floatArrayOf(
            c, 0f, 0f, 0f, translate + rOff * t,
            0f, c, 0f, 0f, translate + gOff * t,
            0f, 0f, c, 0f, translate + bOff * t,
            0f, 0f, 0f, 1f, 0f
        )
    )
    con.preConcat(sat)
    return con
}

private class WarningPlayer(private val context: Context) {
    private var player: MediaPlayer? = null
    private val lastPlayed = HashMap<Int, Long>()

    fun play(resId: Int, cooldownMs: Long) {
        val now = SystemClock.elapsedRealtime()
        val last = lastPlayed[resId] ?: 0L
        if (now - last < cooldownMs) return
        if (player?.isPlaying == true) return
        lastPlayed[resId] = now
        try {
            player?.release()
            player = MediaPlayer.create(context, resId)?.apply {
                setVolume(1f, 1f)
                setOnCompletionListener { it.release() }
                start()
            }
        } catch (_: Exception) {
        }
    }

    fun release() {
        try { player?.release() } catch (_: Exception) {}
        player = null
    }
}

@Composable
fun VisiFogApp(onExit: () -> Unit) {
    val context = LocalContext.current
    var cameraGranted by remember {
        mutableStateOf(hasPermission(context, Manifest.permission.CAMERA))
    }
    var locationGranted by remember {
        mutableStateOf(hasPermission(context, Manifest.permission.ACCESS_FINE_LOCATION))
    }
    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { result ->
        cameraGranted = result[Manifest.permission.CAMERA] == true ||
            hasPermission(context, Manifest.permission.CAMERA)
        locationGranted = hasPermission(context, Manifest.permission.ACCESS_FINE_LOCATION)
    }
    LaunchedEffect(Unit) {
        if (!cameraGranted) {
            permissionLauncher.launch(
                arrayOf(
                    Manifest.permission.CAMERA,
                    Manifest.permission.RECORD_AUDIO,
                    Manifest.permission.ACCESS_FINE_LOCATION,
                    Manifest.permission.ACCESS_COARSE_LOCATION
                )
            )
        }
    }
    if (!cameraGranted) {
        PermissionScreen(onAllow = {
            permissionLauncher.launch(
                arrayOf(
                    Manifest.permission.CAMERA,
                    Manifest.permission.RECORD_AUDIO,
                    Manifest.permission.ACCESS_FINE_LOCATION,
                    Manifest.permission.ACCESS_COARSE_LOCATION
                )
            )
        })
        return
    }
    DriveScreen(locationGranted = locationGranted, onExit = onExit)
}

@Composable
private fun PermissionScreen(onAllow: () -> Unit) {
    Box(
        Modifier.fillMaxSize().background(
            Brush.verticalGradient(
                listOf(Color(0xFF0B1030), Color(0xFF123A5E), Color(0xFF0A5E63), Color(0xFF05070F))
            )
        )
    ) {
        Column(
            Modifier.fillMaxSize().statusBarsPadding().padding(28.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            Box(
                Modifier.size(96.dp).clip(CircleShape)
                    .background(Brush.linearGradient(listOf(Color(0xFF22D3EE), Color(0xFF818CF8), Color(0xFFF472B6))))
                    .border(1.5.dp, Color.White.copy(alpha = 0.55f), CircleShape),
                contentAlignment = Alignment.Center
            ) {
                Icon(Icons.Filled.Visibility, null, tint = Color.White, modifier = Modifier.size(48.dp))
            }
            Spacer(Modifier.height(22.dp))
            Text("VisiFog", color = Color.White, fontSize = 40.sp, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(8.dp))
            Text(
                "Fog and night road vision with lane and road alerts.",
                color = Color.White.copy(alpha = 0.85f), fontSize = 16.sp
            )
            Spacer(Modifier.height(14.dp))
            GlassCard {
                Text(
                    "Camera permission is needed for the live road view. " +
                        "Location gives speed and direction. Everything is processed " +
                        "on this phone — nothing is uploaded.",
                    color = Color.White.copy(alpha = 0.92f), fontSize = 14.sp, lineHeight = 20.sp
                )
            }
            Spacer(Modifier.height(16.dp))
            GlassCard {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Filled.WarningAmber, null, tint = Color(0xFFFBBF24), modifier = Modifier.size(22.dp))
                    Spacer(Modifier.width(10.dp))
                    Text(
                        "For a passenger or dashboard-mounted phone only. " +
                            "The driver must not watch the screen. This does not replace " +
                            "fog lights, slow speed or safe distance.",
                        color = Color.White.copy(alpha = 0.92f), fontSize = 13.sp, lineHeight = 18.sp
                    )
                }
            }
            Spacer(Modifier.height(26.dp))
            Box(
                Modifier.clip(RoundedCornerShape(50))
                    .background(Brush.linearGradient(listOf(Color(0xFF06B6D4), Color(0xFF6366F1))))
                    .clickable { onAllow() }
                    .padding(horizontal = 34.dp, vertical = 15.dp)
            ) {
                Text("Allow camera", color = Color.White, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
            }
        }
    }
}

@Composable
private fun GlassCard(content: @Composable () -> Unit) {
    Box(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(24.dp))
            .background(
                Brush.linearGradient(
                    listOf(Color.White.copy(alpha = 0.20f), Color.White.copy(alpha = 0.07f))
                )
            )
            .border(1.dp, Color.White.copy(alpha = 0.35f), RoundedCornerShape(24.dp))
            .padding(16.dp)
    ) { content() }
}

@Composable
private fun DriveScreen(locationGranted: Boolean, onExit: () -> Unit) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current

    var mode by remember { mutableStateOf(FogMode.LIGHT) }
    var strength by remember { mutableFloatStateOf(0.8f) }
    var laneOn by remember { mutableStateOf(true) }
    var alertsOn by remember { mutableStateOf(true) }
    var fullscreen by remember { mutableStateOf(false) }
    var compareHeld by remember { mutableStateOf(false) }
    var recording by remember { mutableStateOf(false) }
    var recordSeconds by remember { mutableIntStateOf(0) }
    var tripDistanceM by remember { mutableFloatStateOf(0f) }

    var lane by remember { mutableStateOf(LaneResult(false)) }
    var boxes by remember { mutableStateOf<List<DetectedBox>>(emptyList()) }
    var frameAspect by remember { mutableFloatStateOf(0.75f) } // upright w/h
    var visibility by remember { mutableFloatStateOf(1f) }
    var speedKmh by remember { mutableStateOf<Int?>(null) }
    var direction by remember { mutableStateOf<String?>(null) }
    var warningText by remember { mutableStateOf<String?>(null) }
    var exitHint by remember { mutableStateOf(false) }
    var lastBackAt by remember { mutableLongStateOf(0L) }

    val warningPlayer = remember { WarningPlayer(context) }
    val laneDetector = remember { LaneDetector() }
    val objectDetector = remember { ObjectDetector(context) }
    val analysisExecutor = remember { Executors.newSingleThreadExecutor() }
    var videoCapture by remember { mutableStateOf<VideoCapture<Recorder>?>(null) }
    var activeRecording by remember { mutableStateOf<Recording?>(null) }
    var previewView by remember { mutableStateOf<PreviewView?>(null) }

    // Warning banner auto-hide
    LaunchedEffect(warningText) {
        if (warningText != null) {
            delay(3500)
            warningText = null
        }
    }
    LaunchedEffect(exitHint) {
        if (exitHint) {
            delay(2000)
            exitHint = false
        }
    }
    LaunchedEffect(recording) {
        if (recording) {
            recordSeconds = 0
            while (recording) {
                delay(1000)
                recordSeconds++
            }
        }
    }

    // Back: previous state first, never straight out of the app.
    BackHandler {
        when {
            fullscreen -> fullscreen = false
            compareHeld -> compareHeld = false
            recording -> {
                activeRecording?.stop()
                activeRecording = null
                recording = false
            }
            else -> {
                val now = SystemClock.elapsedRealtime()
                if (now - lastBackAt < 2000) onExit() else {
                    lastBackAt = now
                    exitHint = true
                }
            }
        }
    }

    // GPS speed + direction (works without network; satellite GPS only).
    DisposableEffect(locationGranted) {
        if (!locationGranted) return@DisposableEffect onDispose {}
        val lm = context.getSystemService(Context.LOCATION_SERVICE) as LocationManager
        var prev: Location? = null
        val listener = object : LocationListener {
            override fun onLocationChanged(loc: Location) {
                val kmh = if (loc.hasSpeed()) loc.speed * 3.6f
                else prev?.let { p ->
                    val dt = (loc.time - p.time) / 1000f
                    if (dt > 0.5f) loc.distanceTo(p) / dt * 3.6f else 0f
                } ?: 0f
                speedKmh = kmh.roundToInt().coerceAtLeast(0)
                if (loc.hasBearing() && kmh > 4f) {
                    direction = compassName(loc.bearing)
                }
                prev?.let { p ->
                    val d = loc.distanceTo(p)
                    if (d in 1f..200f) tripDistanceM += d
                }
                prev = loc
            }
            @Deprecated("deprecated") override fun onStatusChanged(p: String?, s: Int, e: Bundle?) {}
            override fun onProviderEnabled(p: String) {}
            override fun onProviderDisabled(p: String) {}
        }
        try {
            lm.requestLocationUpdates(LocationManager.GPS_PROVIDER, 1000L, 1f, listener)
        } catch (_: Exception) {}
        try {
            lm.requestLocationUpdates(LocationManager.NETWORK_PROVIDER, 2000L, 2f, listener)
        } catch (_: Exception) {}
        onDispose { try { lm.removeUpdates(listener) } catch (_: Exception) {} }
    }

    DisposableEffect(Unit) {
        onDispose {
            warningPlayer.release()
            analysisExecutor.shutdown()
        }
    }

    val toggleRecording: () -> Unit = {
        if (recording) {
            activeRecording?.stop()
            activeRecording = null
            recording = false
        } else {
            val vc = videoCapture
            if (vc == null) {
                Toast.makeText(context, "Camera is starting…", Toast.LENGTH_SHORT).show()
            } else {
                val name = "VisiFog-" + SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
                val pending = if (Build.VERSION.SDK_INT >= 29) {
                    val values = ContentValues().apply {
                        put(MediaStore.Video.Media.DISPLAY_NAME, name)
                        put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
                        put(MediaStore.Video.Media.RELATIVE_PATH, "Movies/VisiFog")
                    }
                    vc.output.prepareRecording(
                        context,
                        MediaStoreOutputOptions.Builder(
                            context.contentResolver,
                            MediaStore.Video.Media.EXTERNAL_CONTENT_URI
                        ).setContentValues(values).build()
                    )
                } else {
                    val dir = File(context.getExternalFilesDir(null), "VisiFog").apply { mkdirs() }
                    vc.output.prepareRecording(
                        context,
                        androidx.camera.video.FileOutputOptions.Builder(File(dir, "$name.mp4")).build()
                    )
                }
                if (hasPermission(context, Manifest.permission.RECORD_AUDIO)) {
                    pending.withAudioEnabled()
                }
                tripDistanceM = 0f
                activeRecording = pending.start(ContextCompat.getMainExecutor(context)) { event ->
                    if (event is VideoRecordEvent.Finalize) {
                        recording = false
                        activeRecording = null
                        if (event.hasError()) {
                            Toast.makeText(context, "Recording failed", Toast.LENGTH_SHORT).show()
                        } else {
                            Toast.makeText(context, "Trip saved to Movies/VisiFog", Toast.LENGTH_SHORT).show()
                        }
                    }
                }
                recording = true
            }
        }
    }

    val takePhoto: () -> Unit = {
        val bmp = previewView?.bitmap
        if (bmp == null) {
            Toast.makeText(context, "Camera is starting…", Toast.LENGTH_SHORT).show()
        } else {
            try {
                val enhanced = android.graphics.Bitmap.createBitmap(bmp.width, bmp.height, bmp.config ?: android.graphics.Bitmap.Config.ARGB_8888)
                val canvas = android.graphics.Canvas(enhanced)
                val paint = Paint().apply {
                    colorFilter = ColorMatrixColorFilter(enhancementMatrix(mode, strength))
                }
                canvas.drawBitmap(bmp, 0f, 0f, paint)
                val name = "VisiFog-" + SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date()) + ".jpg"
                if (Build.VERSION.SDK_INT >= 29) {
                    val values = ContentValues().apply {
                        put(MediaStore.Images.Media.DISPLAY_NAME, name)
                        put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
                        put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/VisiFog")
                    }
                    val uri = context.contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
                    uri?.let {
                        context.contentResolver.openOutputStream(it)?.use { out ->
                            enhanced.compress(android.graphics.Bitmap.CompressFormat.JPEG, 92, out)
                        }
                    }
                } else {
                    val dir = File(context.getExternalFilesDir(null), "VisiFog").apply { mkdirs() }
                    FileOutputStream(File(dir, name)).use { out ->
                        enhanced.compress(android.graphics.Bitmap.CompressFormat.JPEG, 92, out)
                    }
                }
                Toast.makeText(context, "Photo saved", Toast.LENGTH_SHORT).show()
            } catch (e: Exception) {
                Toast.makeText(context, "Photo failed", Toast.LENGTH_SHORT).show()
            }
        }
    }

    Box(Modifier.fillMaxSize().background(Color.Black)) {
        // Live camera with enhancement colour matrix.
        AndroidView(
            factory = { ctx ->
                val pv = PreviewView(ctx).apply {
                    implementationMode = PreviewView.ImplementationMode.COMPATIBLE
                    scaleType = PreviewView.ScaleType.FILL_CENTER
                }
                previewView = pv
                val providerFuture = ProcessCameraProvider.getInstance(ctx)
                providerFuture.addListener({
                    try {
                        val provider = providerFuture.get()
                        val preview = Preview.Builder().build().also {
                            it.setSurfaceProvider(pv.surfaceProvider)
                        }
                        var lastObjectAt = 0L
                        var lastVisibilityAt = 0L
                        val analysis = ImageAnalysis.Builder()
                            .setTargetResolution(android.util.Size(640, 480))
                            .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                            .build()
                        analysis.setAnalyzer(analysisExecutor) { proxy ->
                            try {
                                val now = SystemClock.elapsedRealtime()
                                val rotation = proxy.imageInfo.rotationDegrees
                                val uprightW = if (rotation == 90 || rotation == 270) proxy.height else proxy.width
                                val uprightH = if (rotation == 90 || rotation == 270) proxy.width else proxy.height
                                frameAspect = uprightW.toFloat() / uprightH.toFloat()

                                val gray = proxy.toGrayFrame()
                                if (now - lastVisibilityAt > 700) {
                                    lastVisibilityAt = now
                                    visibility = visibilityScore(gray)
                                }
                                if (laneOn) {
                                    val result = laneDetector.detect(gray)
                                    lane = result
                                    if (result.departing) {
                                        warningText = "Warning: Lane departure detected"
                                        warningPlayer.play(R.raw.warning_lane, 9000)
                                    }
                                } else if (lane.detected) {
                                    lane = LaneResult(false)
                                }
                                if (alertsOn && now - lastObjectAt > 350) {
                                    lastObjectAt = now
                                    val bmp = proxy.toUprightBitmap()
                                    if (bmp != null) {
                                        val found = objectDetector.detect(bmp)
                                        boxes = found
                                        val closeVehicle = found.any {
                                            it.label == "Vehicle" && it.bottom > 0.5f &&
                                                (it.right - it.left) > 0.14f
                                        }
                                        val closePerson = found.any {
                                            it.label == "Person" && it.bottom > 0.45f &&
                                                (it.right - it.left) > 0.07f
                                        }
                                        when {
                                            closePerson -> {
                                                warningText = "Warning: Person ahead"
                                                warningPlayer.play(R.raw.warning_person, 8000)
                                            }
                                            closeVehicle -> {
                                                warningText = "Warning: Vehicle ahead"
                                                warningPlayer.play(R.raw.warning_vehicle, 8000)
                                            }
                                        }
                                    }
                                } else if (!alertsOn && boxes.isNotEmpty()) {
                                    boxes = emptyList()
                                }
                            } catch (_: Exception) {
                            } finally {
                                proxy.close()
                            }
                        }
                        val recorder = Recorder.Builder()
                            .setQualitySelector(
                                QualitySelector.from(
                                    Quality.HD,
                                    FallbackStrategy.higherQualityOrLowerThan(Quality.SD)
                                )
                            )
                            .build()
                        val vc = VideoCapture.withOutput(recorder)
                        videoCapture = vc
                        provider.unbindAll()
                        provider.bindToLifecycle(
                            lifecycleOwner,
                            CameraSelector.DEFAULT_BACK_CAMERA,
                            preview, analysis, vc
                        )
                    } catch (e: Exception) {
                        Toast.makeText(ctx, "Camera could not start", Toast.LENGTH_LONG).show()
                    }
                }, ContextCompat.getMainExecutor(ctx))
                pv
            },
            update = { pv ->
                val matrix = if (compareHeld) ColorMatrix() else enhancementMatrix(mode, strength)
                pv.setLayerType(
                    android.view.View.LAYER_TYPE_HARDWARE,
                    Paint().apply { colorFilter = ColorMatrixColorFilter(matrix) }
                )
            },
            modifier = Modifier.fillMaxSize()
        )

        // Lane + detection overlay (FILL_CENTER mapping).
        Canvas(Modifier.fillMaxSize()) {
            val viewW = size.width
            val viewH = size.height
            val scale = max(viewW / frameAspect, viewH)
            val drawnW = frameAspect * scale
            val drawnH = scale
            val offX = (viewW - drawnW) / 2f
            val offY = (viewH - drawnH) / 2f
            fun px(nx: Float) = offX + nx * drawnW
            fun py(ny: Float) = offY + ny * drawnH

            if (laneOn && lane.detected) {
                val laneColor = if (lane.departing) Color(0xFFEF4444) else Color(0xFF22C55E)
                val fill = Path().apply {
                    moveTo(px(lane.leftTopX), py(lane.topY))
                    lineTo(px(lane.rightTopX), py(lane.topY))
                    lineTo(px(lane.rightBottomX), py(lane.bottomY))
                    lineTo(px(lane.leftBottomX), py(lane.bottomY))
                    close()
                }
                drawPath(fill, laneColor.copy(alpha = 0.16f))
                drawLine(
                    laneColor,
                    Offset(px(lane.leftTopX), py(lane.topY)),
                    Offset(px(lane.leftBottomX), py(lane.bottomY)),
                    strokeWidth = 7f
                )
                drawLine(
                    laneColor,
                    Offset(px(lane.rightTopX), py(lane.topY)),
                    Offset(px(lane.rightBottomX), py(lane.bottomY)),
                    strokeWidth = 7f
                )
            }
            if (alertsOn) {
                for (box in boxes) {
                    val color = if (box.label == "Person") Color(0xFFF472B6) else Color(0xFF38BDF8)
                    drawRect(
                        color = color,
                        topLeft = Offset(px(box.left), py(box.top)),
                        size = androidx.compose.ui.geometry.Size(
                            px(box.right) - px(box.left),
                            py(box.bottom) - py(box.top)
                        ),
                        style = Stroke(width = 5f)
                    )
                }
            }
        }

        // Detection labels
        if (alertsOn && boxes.isNotEmpty()) {
            Box(Modifier.fillMaxSize()) {
                // Labels are drawn as chips near the top so they never hide the road centre.
                Row(
                    Modifier.align(Alignment.TopCenter).statusBarsPadding().padding(top = 118.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    boxes.take(3).forEach { box ->
                        val dist = estimateDistanceM(box)
                        GlassPill(
                            text = "${box.label} · ~${dist} m",
                            icon = if (box.label == "Person") Icons.Filled.Person else Icons.Filled.DirectionsCar,
                            accent = if (box.label == "Person") Color(0xFFF472B6) else Color(0xFF38BDF8)
                        )
                    }
                }
            }
        }

        // Top aurora scrim + header
        if (!fullscreen) {
            Box(
                Modifier.fillMaxWidth().height(190.dp).background(
                    Brush.verticalGradient(
                        listOf(Color(0xFF1E1B4B).copy(alpha = 0.72f), Color.Transparent)
                    )
                )
            )
            Column(Modifier.fillMaxWidth().statusBarsPadding().padding(horizontal = 18.dp, vertical = 10.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("VisiFog", color = Color.White, fontSize = 30.sp, fontWeight = FontWeight.Bold)
                    Spacer(Modifier.width(10.dp))
                    if (recording) {
                        GlassPill(
                            text = "REC ${formatDuration(recordSeconds)}",
                            icon = null,
                            accent = Color(0xFFEF4444)
                        )
                    }
                    Spacer(Modifier.weight(1f))
                    GlassPill(
                        text = speedText(speedKmh, direction),
                        icon = Icons.Filled.Speed,
                        accent = Color(0xFF22D3EE)
                    )
                }
                Spacer(Modifier.height(12.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FogMode.values().forEach { m ->
                        ModeChip(m.label, selected = mode == m) { mode = m }
                    }
                }
                Spacer(Modifier.height(10.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ToggleChip("Lane", Icons.Filled.Navigation, laneOn, Color(0xFF22C55E)) { laneOn = !laneOn }
                    ToggleChip("Alerts", Icons.Filled.DirectionsCar, alertsOn, Color(0xFF38BDF8)) { alertsOn = !alertsOn }
                    ToggleChip("Record", null, recording, Color(0xFFEF4444)) { toggleRecording() }
                }
            }
        } else {
            Row(
                Modifier.fillMaxWidth().statusBarsPadding().padding(16.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                GlassPill(speedText(speedKmh, direction), Icons.Filled.Speed, Color(0xFF22D3EE))
                if (recording) {
                    GlassPill("REC ${formatDuration(recordSeconds)}", null, Color(0xFFEF4444))
                }
            }
        }

        // Warning banner
        AnimatedVisibility(
            visible = warningText != null,
            enter = fadeIn(), exit = fadeOut(),
            modifier = Modifier.align(Alignment.TopCenter).padding(top = if (fullscreen) 86.dp else 196.dp)
        ) {
            Box(
                Modifier.clip(RoundedCornerShape(50))
                    .background(Brush.linearGradient(listOf(Color(0xFFDC2626), Color(0xFFF97316))))
                    .border(1.dp, Color.White.copy(alpha = 0.5f), RoundedCornerShape(50))
                    .padding(horizontal = 18.dp, vertical = 11.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Filled.WarningAmber, null, tint = Color.White, modifier = Modifier.size(20.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(warningText ?: "", color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.Bold)
                }
            }
        }

        if (exitHint) {
            Box(
                Modifier.align(Alignment.BottomCenter).padding(bottom = 150.dp)
                    .clip(RoundedCornerShape(50))
                    .background(Color.Black.copy(alpha = 0.72f))
                    .padding(horizontal = 16.dp, vertical = 9.dp)
            ) {
                Text("Press back again to exit", color = Color.White, fontSize = 13.sp)
            }
        }

        // Bottom controls
        if (!fullscreen) {
            Column(
                Modifier.align(Alignment.BottomCenter).fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 14.dp)
            ) {
                // Status line: lane + visibility
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    GlassPill(
                        text = when {
                            !laneOn -> "Lane off"
                            lane.detected && lane.departing -> "Lane departure"
                            lane.detected -> "Lane locked"
                            else -> "Lane not detected"
                        },
                        icon = Icons.Filled.Navigation,
                        accent = when {
                            lane.detected && lane.departing -> Color(0xFFEF4444)
                            lane.detected -> Color(0xFF22C55E)
                            else -> Color(0xFFFBBF24)
                        }
                    )
                    GlassPill(
                        text = visibilityText(visibility, speedKmh),
                        icon = Icons.Filled.Visibility,
                        accent = if (visibility < 0.35f) Color(0xFFF97316) else Color(0xFFA78BFA)
                    )
                }
                Spacer(Modifier.height(10.dp))
                // Enhancement slider card
                Box(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(26.dp))
                        .background(
                            Brush.linearGradient(
                                listOf(Color.White.copy(alpha = 0.20f), Color.White.copy(alpha = 0.07f))
                            )
                        )
                        .border(1.dp, Color.White.copy(alpha = 0.35f), RoundedCornerShape(26.dp))
                        .padding(horizontal = 16.dp, vertical = 8.dp)
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Enhance", color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                        Slider(
                            value = strength,
                            onValueChange = { strength = it },
                            modifier = Modifier.weight(1f).padding(horizontal = 10.dp),
                            colors = SliderDefaults.colors(
                                thumbColor = Color.White,
                                activeTrackColor = Color(0xFF22D3EE),
                                inactiveTrackColor = Color.White.copy(alpha = 0.3f)
                            )
                        )
                        Text(
                            "${(strength * 100).roundToInt()}%",
                            color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.SemiBold
                        )
                    }
                }
                if (recording) {
                    Spacer(Modifier.height(8.dp))
                    Text(
                        "Trip ${formatDuration(recordSeconds)} · ${(tripDistanceM / 1000f).let { String.format(Locale.US, "%.1f", it) }} km · ${speedText(speedKmh, direction)}",
                        color = Color.White.copy(alpha = 0.9f), fontSize = 13.sp,
                        modifier = Modifier.align(Alignment.CenterHorizontally)
                    )
                }
                Spacer(Modifier.height(10.dp))
                // Floating glass action bar — one Drive screen, no settings panel, no tabs.
                Box(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(34.dp))
                        .background(
                            Brush.linearGradient(
                                listOf(Color.White.copy(alpha = 0.22f), Color.White.copy(alpha = 0.08f))
                            )
                        )
                        .border(1.dp, Color.White.copy(alpha = 0.38f), RoundedCornerShape(34.dp))
                        .padding(horizontal = 14.dp, vertical = 10.dp)
                ) {
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        ActionButton("Compare", Icons.Filled.Visibility, compareHeld, holdAction = { compareHeld = it }) {}
                        Box(
                            Modifier.size(62.dp).clip(CircleShape)
                                .background(
                                    if (recording) Brush.linearGradient(listOf(Color(0xFFEF4444), Color(0xFFF97316)))
                                    else Brush.linearGradient(listOf(Color(0xFF06B6D4), Color(0xFF6366F1), Color(0xFFEC4899)))
                                )
                                .border(2.dp, Color.White.copy(alpha = 0.65f), CircleShape)
                                .clickable { toggleRecording() },
                            contentAlignment = Alignment.Center
                        ) {
                            if (recording) {
                                Box(Modifier.size(20.dp).clip(RoundedCornerShape(5.dp)).background(Color.White))
                            } else {
                                Box(Modifier.size(22.dp).clip(CircleShape).background(Color.White))
                            }
                        }
                        ActionButton("Photo", Icons.Filled.PhotoCamera, false) { takePhoto() }
                        ActionButton("Full", Icons.Filled.Fullscreen, false) { fullscreen = true }
                    }
                }
                Spacer(Modifier.height(6.dp))
                Text(
                    if (compareHeld) "Original view — release Compare for enhanced view"
                    else "Passenger / dashboard use only · driver must not watch the screen",
                    color = Color.White.copy(alpha = 0.75f), fontSize = 11.sp,
                    modifier = Modifier.align(Alignment.CenterHorizontally)
                )
            }
        } else {
            Box(
                Modifier.align(Alignment.BottomEnd).padding(18.dp)
                    .size(54.dp).clip(CircleShape)
                    .background(Color.White.copy(alpha = 0.18f))
                    .border(1.dp, Color.White.copy(alpha = 0.4f), CircleShape)
                    .clickable { fullscreen = false },
                contentAlignment = Alignment.Center
            ) {
                Icon(Icons.Filled.FullscreenExit, "Exit fullscreen", tint = Color.White)
            }
        }
    }
}

@Composable
private fun GlassPill(text: String, icon: ImageVector?, accent: Color) {
    Box(
        Modifier.clip(RoundedCornerShape(50))
            .background(Color.Black.copy(alpha = 0.42f))
            .border(1.dp, accent.copy(alpha = 0.75f), RoundedCornerShape(50))
            .padding(horizontal = 12.dp, vertical = 7.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (icon != null) {
                Icon(icon, null, tint = accent, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
            } else {
                Box(Modifier.size(8.dp).clip(CircleShape).background(accent))
                Spacer(Modifier.width(6.dp))
            }
            Text(text, color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
        }
    }
}

@Composable
private fun ModeChip(label: String, selected: Boolean, onClick: () -> Unit) {
    Box(
        Modifier.clip(RoundedCornerShape(50))
            .background(
                if (selected) Brush.linearGradient(listOf(Color(0xFF06B6D4), Color(0xFF6366F1)))
                else Brush.linearGradient(listOf(Color.White.copy(alpha = 0.18f), Color.White.copy(alpha = 0.08f)))
            )
            .border(1.dp, Color.White.copy(alpha = if (selected) 0.65f else 0.32f), RoundedCornerShape(50))
            .clickable { onClick() }
            .padding(horizontal = 14.dp, vertical = 9.dp)
    ) {
        Text(
            label,
            color = Color.White, fontSize = 13.sp,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium
        )
    }
}

@Composable
private fun ToggleChip(
    label: String,
    icon: ImageVector?,
    on: Boolean,
    accent: Color,
    onClick: () -> Unit
) {
    Box(
        Modifier.clip(RoundedCornerShape(50))
            .background(if (on) accent.copy(alpha = 0.32f) else Color.White.copy(alpha = 0.10f))
            .border(1.dp, if (on) accent else Color.White.copy(alpha = 0.3f), RoundedCornerShape(50))
            .clickable { onClick() }
            .padding(horizontal = 13.dp, vertical = 8.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (icon != null) {
                Icon(icon, null, tint = if (on) accent else Color.White.copy(alpha = 0.7f), modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
            } else {
                Box(
                    Modifier.size(8.dp).clip(CircleShape)
                        .background(if (on) accent else Color.White.copy(alpha = 0.5f))
                )
                Spacer(Modifier.width(6.dp))
            }
            Text(
                label, color = Color.White, fontSize = 13.sp,
                fontWeight = if (on) FontWeight.Bold else FontWeight.Medium
            )
        }
    }
}

@Composable
private fun ActionButton(
    label: String, icon: ImageVector, active: Boolean,
    holdAction: ((Boolean) -> Unit)? = null,
    onClick: () -> Unit
) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier.clip(RoundedCornerShape(18.dp))
            .then(
                if (holdAction != null) Modifier.pointerInput(Unit) {
                    detectTapGestures(onPress = {
                        holdAction(true)
                        tryAwaitRelease()
                        holdAction(false)
                    })
                } else Modifier.clickable { onClick() }
            )
            .padding(horizontal = 10.dp, vertical = 4.dp)
    ) {
        Icon(
            icon, label,
            tint = if (active) Color(0xFF22D3EE) else Color.White,
            modifier = Modifier.size(24.dp)
        )
        Text(label, color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Medium)
    }
}

private fun compassName(bearing: Float): String {
    val dirs = arrayOf("N", "NE", "E", "SE", "S", "SW", "W", "NW")
    val idx = (((bearing % 360f) + 360f) % 360f / 45f).roundToInt() % 8
    return dirs[idx]
}

private fun speedText(speedKmh: Int?, direction: String?): String {
    if (speedKmh == null) return "-- km/h"
    return if (direction != null) "$speedKmh km/h · $direction" else "$speedKmh km/h"
}

private fun visibilityText(visibility: Float, speedKmh: Int?): String {
    val label = when {
        visibility < 0.35f -> "Visibility low"
        visibility < 0.65f -> "Visibility moderate"
        else -> "Visibility good"
    }
    return if (visibility < 0.35f && (speedKmh ?: 0) > 40) "$label · slow down" else label
}

private fun estimateDistanceM(box: DetectedBox): Int {
    // Very rough size-based estimate, shown with a ~ in the UI.
    val h = max(0.02f, box.bottom - box.top)
    val realH = if (box.label == "Person") 1.7f else 1.5f
    val focal = 1.15f // normalized focal length guess for a phone main camera
    return (realH * focal / h).roundToInt().coerceIn(2, 120)
}

private fun formatDuration(seconds: Int): String {
    val m = seconds / 60
    val s = seconds % 60
    return String.format(Locale.US, "%02d:%02d", m, s)
}
