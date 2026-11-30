package com.example.procompcamera

import android.Manifest
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Bundle
import android.provider.MediaStore
import android.view.MotionEvent
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.*
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.video.*
import androidx.camera.view.PreviewView
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.concurrent.Executors
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                CameraPermissionWrapper()
            }
        }
    }
}

@Composable
fun CameraPermissionWrapper() {
    val context = LocalContext.current
    val requiredPermissions = arrayOf(
        Manifest.permission.CAMERA,
        Manifest.permission.RECORD_AUDIO
    )

    var hasPermissions by remember {
        mutableStateOf(
            requiredPermissions.all {
                ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED
            }
        )
    }

    val launcher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { results ->
        hasPermissions = results.values.all { it }
    }

    LaunchedEffect(Unit) {
        if (!hasPermissions) {
            launcher.launch(requiredPermissions)
        }
    }

    if (hasPermissions) {
        ProCompCameraScreen()
    } else {
        Box(
            modifier = Modifier.fillMaxSize().background(Color.Black),
            contentAlignment = Alignment.Center
        ) {
            Button(onClick = { launcher.launch(requiredPermissions) }) {
                Text("Izinkan Akses Kamera & Mikrofon")
            }
        }
    }
}

@Composable
fun ProCompCameraScreen() {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val cameraExecutor = remember { Executors.newSingleThreadExecutor() }

    var selectedMode by remember { mutableStateOf(CompositionMode.RULE_OF_THIRDS) }
    var guidance by remember { mutableStateOf(SubjectGuidance()) }
    var isVideoMode by remember { mutableStateOf(false) }
    var activeRecording by remember { mutableStateOf<Recording?>(null) }
    var lensFacing by remember { mutableIntStateOf(CameraSelector.LENS_FACING_BACK) }
    var zoomRatio by remember { mutableFloatStateOf(1f) }
    var rollDegrees by remember { mutableFloatStateOf(0f) }

    var cameraControl by remember { mutableStateOf<CameraControl?>(null) }
    var imageCapture by remember { mutableStateOf<ImageCapture?>(null) }
    var videoCapture by remember { mutableStateOf<VideoCapture<Recorder>?>(null) }
    var previewViewRef by remember { mutableStateOf<PreviewView?>(null) }

    DisposableEffect(Unit) {
        val sensorManager = context.getSystemService(Context.SENSOR_SERVICE) as SensorManager
        val accel = sensorManager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
        val listener = object : SensorEventListener {
            override fun onSensorChanged(event: SensorEvent) {
                val x = event.values[0]
                val y = event.values[1]
                val angle = Math.toDegrees(atan2(x.toDouble(), y.toDouble())).toFloat()
                rollDegrees = angle
            }
            override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}
        }
        sensorManager.registerListener(listener, accel, SensorManager.SENSOR_DELAY_UI)
        onDispose { sensorManager.unregisterListener(listener) }
    }

    LaunchedEffect(lensFacing, previewViewRef) {
        val previewView = previewViewRef ?: return@LaunchedEffect
        val providerFuture = ProcessCameraProvider.getInstance(context)
        providerFuture.addListener({
            val cameraProvider = providerFuture.get()

            val preview = Preview.Builder().build().also {
                it.setSurfaceProvider(previewView.surfaceProvider)
            }

            val imgCap = ImageCapture.Builder()
                .setCaptureMode(ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY)
                .build()

            val recorder = Recorder.Builder()
                .setQualitySelector(QualitySelector.from(Quality.FHD))
                .build()
            val vidCap = VideoCapture.withOutput(recorder)

            val imageAnalysis = ImageAnalysis.Builder()
                .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                .build()
                .also { analysis ->
                    analysis.setAnalyzer(
                        cameraExecutor,
                        CompositionAnalyzer(
                            getMode = { selectedMode },
                            onGuidanceUpdated = { guidance = it }
                        )
                    )
                }

            val selector = CameraSelector.Builder()
                .requireLensFacing(lensFacing)
                .build()

            cameraProvider.unbindAll()
            val camera = cameraProvider.bindToLifecycle(
                lifecycleOwner,
                selector,
                preview,
                imgCap,
                vidCap,
                imageAnalysis
            )

            cameraControl = camera.cameraControl
            imageCapture = imgCap
            videoCapture = vidCap
            zoomRatio = 1f

            previewView.setOnTouchListener { view, event ->
                if (event.action == MotionEvent.ACTION_UP) {
                    val point = previewView.meteringPointFactory.createPoint(event.x, event.y)
                    val action = FocusMeteringAction.Builder(point).build()
                    camera.cameraControl.startFocusAndMetering(action)
                    view.performClick()
                }
                true
            }
        }, ContextCompat.getMainExecutor(context))
    }

    Box(modifier = Modifier.fillMaxSize().background(Color.Black)) {
        AndroidView(
            factory = { ctx ->
                PreviewView(ctx).apply {
                    scaleType = PreviewView.ScaleType.FILL_CENTER
                    previewViewRef = this
                }
            },
            modifier = Modifier.fillMaxSize()
        )

        CompositionOverlayView(
            mode = selectedMode,
            guidance = guidance,
            rollDegrees = rollDegrees,
            modifier = Modifier.fillMaxSize()
        )

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .statusBarsPadding()
                .padding(horizontal = 12.dp, vertical = 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    CompositionMode.entries.forEach { mode ->
                        FilterChip(
                            selected = selectedMode == mode,
                            onClick = { selectedMode = mode },
                            label = { Text(mode.label, fontSize = 11.sp) }
                        )
                    }
                }

                FilledTonalButton(
                    onClick = {
                        lensFacing = if (lensFacing == CameraSelector.LENS_FACING_BACK) {
                            CameraSelector.LENS_FACING_FRONT
                        } else {
                            CameraSelector.LENS_FACING_BACK
                        }
                    },
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp)
                ) {
                    Text("Balik", fontSize = 12.sp)
                }
            }

            Spacer(modifier = Modifier.height(8.dp))

            val isHorizonLevel = kotlin.math.abs(rollDegrees) < 2.0f
            val bannerText = if (!isHorizonLevel) {
                "Ratakan Horizon (${String.format(Locale.US, "%.1f", rollDegrees)}°)"
            } else {
                guidance.hintText
            }

            Surface(
                shape = RoundedCornerShape(20.dp),
                color = if (guidance.isAligned && isHorizonLevel) Color(0xD91B5E20) else Color(0xCC121212)
            ) {
                Text(
                    text = bannerText,
                    color = Color.White,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(horizontal = 18.dp, vertical = 8.dp)
                )
            }
        }

        Column(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .navigationBarsPadding()
                .padding(bottom = 24.dp, start = 20.dp, end = 20.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth(0.85f)
            ) {
                Text("${String.format(Locale.US, "%.1f", zoomRatio)}x", color = Color.White, fontSize = 12.sp)
                Slider(
                    value = zoomRatio,
                    onValueChange = {
                        zoomRatio = it
                        cameraControl?.setZoomRatio(it)
                    },
                    valueRange = 1f..5f,
                    modifier = Modifier.weight(1f).padding(horizontal = 8.dp)
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceEvenly,
                verticalAlignment = Alignment.CenterVertically
            ) {
                TextButton(
                    onClick = {
                        if (activeRecording == null) isVideoMode = !isVideoMode
                    }
                ) {
                    Text(
                        text = if (isVideoMode) "MODE: VIDEO" else "MODE: FOTO",
                        color = Color(0xFFFFD54F),
                        fontWeight = FontWeight.Bold
                    )
                }

                Button(
                    onClick = {
                        if (!isVideoMode) {
                            takePhoto(context, imageCapture)
                        } else {
                            if (activeRecording != null) {
                                activeRecording?.stop()
                                activeRecording = null
                            } else {
                                activeRecording = startRecording(context, videoCapture) {
                                    activeRecording = null
                                }
                            }
                        }
                    },
                    shape = CircleShape,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = if (isVideoMode && activeRecording != null) Color.Red else Color.White
                    ),
                    modifier = Modifier
                        .size(76.dp)
                        .border(3.dp, Color.Gray, CircleShape),
                    contentPadding = PaddingValues(0.dp)
                ) {
                    Text(
                        text = when {
                            !isVideoMode -> "FOTO"
                            activeRecording != null -> "STOP"
                            else -> "REKAM"
                        },
                        color = if (isVideoMode && activeRecording != null) Color.White else Color.Black,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold
                    )
                }

                Spacer(modifier = Modifier.width(84.dp))
            }
        }
    }
}

@Composable
private fun CompositionOverlayView(
    mode: CompositionMode,
    guidance: SubjectGuidance,
    rollDegrees: Float,
    modifier: Modifier = Modifier
) {
    Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height
        val gridColor = Color.White.copy(alpha = 0.42f)

        when (mode) {
            CompositionMode.RULE_OF_THIRDS -> {
                listOf(w / 3f, 2f * w / 3f).forEach { x ->
                    drawLine(gridColor, Offset(x, 0f), Offset(x, h), strokeWidth = 2f)
                }
                listOf(h / 3f, 2f * h / 3f).forEach { y ->
                    drawLine(gridColor, Offset(0f, y), Offset(w, y), strokeWidth = 2f)
                }
            }
            CompositionMode.GOLDEN_RATIO -> {
                val phi = 0.618f
                listOf(w * (1f - phi), w * phi).forEach { x ->
                    drawLine(gridColor, Offset(x, 0f), Offset(x, h), strokeWidth = 2f)
                }
                listOf(h * (1f - phi), h * phi).forEach { y ->
                    drawLine(gridColor, Offset(0f, y), Offset(w, y), strokeWidth = 2f)
                }
            }
            CompositionMode.CENTER -> {
                drawLine(gridColor, Offset(w / 2f, h * 0.2f), Offset(w / 2f, h * 0.8f), strokeWidth = 2f)
                drawLine(gridColor, Offset(w * 0.2f, h / 2f), Offset(w * 0.8f, h / 2f), strokeWidth = 2f)
            }
        }

        val isLevel = kotlin.math.abs(rollDegrees) < 2.0f
        val levelColor = if (isLevel) Color(0xFF69F0AE) else Color.White.copy(alpha = 0.7f)
        val rad = Math.toRadians((-rollDegrees).toDouble())
        val lineHalf = 65f
        val cx = w / 2f
        val cy = h / 2f
        drawLine(
            color = levelColor,
            start = Offset(cx - (lineHalf * cos(rad)).toFloat(), cy - (lineHalf * sin(rad)).toFloat()),
            end = Offset(cx + (lineHalf * cos(rad)).toFloat(), cy + (lineHalf * sin(rad)).toFloat()),
            strokeWidth = 3f
        )

        guidance.subjectBoxNorm?.let { rect ->
            drawRect(
                color = Color.Cyan.copy(alpha = 0.65f),
                topLeft = Offset(rect.left * w, rect.top * h),
                size = Size((rect.right - rect.left) * w, (rect.bottom - rect.top) * h),
                style = Stroke(width = 3f)
            )
        }

        val tx = guidance.targetX * w
        val ty = guidance.targetY * h
        val targetColor = if (guidance.isAligned) Color(0xFF69F0AE) else Color(0xFFFFD54F)

        drawCircle(
            color = targetColor,
            radius = 26f,
            center = Offset(tx, ty),
            style = Stroke(width = 4f)
        )
        drawCircle(
            color = targetColor,
            radius = 6f,
            center = Offset(tx, ty)
        )

        if (guidance.hasSubject && !guidance.isAligned) {
            val sx = guidance.currentX * w
            val sy = guidance.currentY * h

            drawLine(
                color = Color(0xFFFFD54F),
                start = Offset(sx, sy),
                end = Offset(tx, ty),
                strokeWidth = 5f
            )

            val angle = atan2((ty - sy).toDouble(), (tx - sx).toDouble())
            val arrowLen = 24f
            val arrowAngle = Math.toRadians(28.0)

            val p1 = Offset(
                tx - (arrowLen * cos(angle - arrowAngle)).toFloat(),
                ty - (arrowLen * sin(angle - arrowAngle)).toFloat()
            )
            val p2 = Offset(
                tx - (arrowLen * cos(angle + arrowAngle)).toFloat(),
                ty - (arrowLen * sin(angle + arrowAngle)).toFloat()
            )

            val path = Path().apply {
                moveTo(tx, ty)
                lineTo(p1.x, p1.y)
                lineTo(p2.x, p2.y)
                close()
            }
            drawPath(path = path, color = Color(0xFFFFD54F))
        }
    }
}

private fun takePhoto(context: Context, imageCapture: ImageCapture?) {
    val capture = imageCapture ?: return
    val name = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(System.currentTimeMillis())
    val contentValues = ContentValues().apply {
        put(MediaStore.MediaColumns.DISPLAY_NAME, "PROCOMP_$name")
        put(MediaStore.MediaColumns.MIME_TYPE, "image/jpeg")
        put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/ProCompCamera")
    }

    val outputOptions = ImageCapture.OutputFileOptions.Builder(
        context.contentResolver,
        MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
        contentValues
    ).build()

    capture.takePicture(
        outputOptions,
        ContextCompat.getMainExecutor(context),
        object : ImageCapture.OnImageSavedCallback {
            override fun onImageSaved(output: ImageCapture.OutputFileResults) {
                Toast.makeText(context, "Foto tersimpan di Galeri", Toast.LENGTH_SHORT).show()
            }
            override fun onError(exc: ImageCaptureException) {
                Toast.makeText(context, "Gagal menyimpan foto: ${exc.message}", Toast.LENGTH_SHORT).show()
            }
        }
    )
}

private fun startRecording(
    context: Context,
    videoCapture: VideoCapture<Recorder>?,
    onFinished: () -> Unit
): Recording? {
    val capture = videoCapture ?: return null
    val name = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(System.currentTimeMillis())
    val contentValues = ContentValues().apply {
        put(MediaStore.MediaColumns.DISPLAY_NAME, "PROCOMP_VID_$name")
        put(MediaStore.MediaColumns.MIME_TYPE, "video/mp4")
        put(MediaStore.Video.Media.RELATIVE_PATH, "Movies/ProCompCamera")
    }

    val mediaStoreOutput = MediaStoreOutputOptions.Builder(
        context.contentResolver,
        MediaStore.Video.Media.EXTERNAL_CONTENT_URI
    ).setContentValues(contentValues).build()

    return capture.output
        .prepareRecording(context, mediaStoreOutput)
        .apply {
            if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
                PackageManager.PERMISSION_GRANTED
            ) {
                withAudioEnabled()
            }
        }
        .start(ContextCompat.getMainExecutor(context)) { event ->
            if (event is VideoRecordEvent.Finalize) {
                onFinished()
                if (!event.hasError()) {
                    Toast.makeText(context, "Video tersimpan di Galeri", Toast.LENGTH_SHORT).show()
                }
            }
        }
}
