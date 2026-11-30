package com.example.procompcamera

import android.graphics.RectF
import androidx.annotation.OptIn
import androidx.camera.core.ExperimentalGetImage
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.objects.ObjectDetection
import com.google.mlkit.vision.objects.defaults.ObjectDetectorOptions
import kotlin.math.hypot

enum class CompositionMode(val label: String) {
    RULE_OF_THIRDS("Rule of Thirds"),
    GOLDEN_RATIO("Golden Ratio"),
    CENTER("Center")
}

data class SubjectGuidance(
    val hasSubject: Boolean = false,
    val subjectBoxNorm: RectF? = null,
    val currentX: Float = 0.5f,
    val currentY: Float = 0.5f,
    val targetX: Float = 0.333f,
    val targetY: Float = 0.333f,
    val hintText: String = "Arahkan kamera ke subjek",
    val isAligned: Boolean = false
)

class CompositionAnalyzer(
    private val getMode: () -> CompositionMode,
    private val onGuidanceUpdated: (SubjectGuidance) -> Unit
) : ImageAnalysis.Analyzer {

    private val options = ObjectDetectorOptions.Builder()
        .setDetectorMode(ObjectDetectorOptions.STREAM_MODE)
        .enableClassification()
        .build()

    private val detector = ObjectDetection.getClient(options)

    @OptIn(ExperimentalGetImage::class)
    override fun analyze(imageProxy: ImageProxy) {
        val mediaImage = imageProxy.image
        if (mediaImage == null) {
            imageProxy.close()
            return
        }

        val rotationDegrees = imageProxy.imageInfo.rotationDegrees
        val inputImage = InputImage.fromMediaImage(mediaImage, rotationDegrees)

        val isRotated = rotationDegrees == 90 || rotationDegrees == 270
        val imgW = if (isRotated) imageProxy.height.toFloat() else imageProxy.width.toFloat()
        val imgH = if (isRotated) imageProxy.width.toFloat() else imageProxy.height.toFloat()

        detector.process(inputImage)
            .addOnSuccessListener { detectedObjects ->
                val mode = getMode()
                if (detectedObjects.isEmpty()) {
                    val defaultTarget = getTargetPoints(mode).first()
                    onGuidanceUpdated(
                        SubjectGuidance(
                            hasSubject = false,
                            targetX = defaultTarget.first,
                            targetY = defaultTarget.second,
                            hintText = "Arahkan kamera ke subjek utama"
                        )
                    )
                    return@addOnSuccessListener
                }

                val mainObj = detectedObjects.maxByOrNull { it.boundingBox.width() * it.boundingBox.height() }!!
                val box = mainObj.boundingBox

                val normLeft = (box.left / imgW).coerceIn(0f, 1f)
                val normTop = (box.top / imgH).coerceIn(0f, 1f)
                val normRight = (box.right / imgW).coerceIn(0f, 1f)
                val normBottom = (box.bottom / imgH).coerceIn(0f, 1f)

                val cx = (normLeft + normRight) / 2f
                val cy = (normTop + normBottom) / 2f

                val targets = getTargetPoints(mode)
                val bestTarget = targets.minByOrNull { (tx, ty) ->
                    hypot(cx - tx, cy - ty)
                } ?: (0.5f to 0.5f)

                val dx = bestTarget.first - cx
                val dy = bestTarget.second - cy
                val distance = hypot(dx, dy)
                val tolerance = 0.065f

                val (hint, aligned) = buildDirectionalHint(dx, dy, distance, tolerance, normTop)

                onGuidanceUpdated(
                    SubjectGuidance(
                        hasSubject = true,
                        subjectBoxNorm = RectF(normLeft, normTop, normRight, normBottom),
                        currentX = cx,
                        currentY = cy,
                        targetX = bestTarget.first,
                        targetY = bestTarget.second,
                        hintText = hint,
                        isAligned = aligned
                    )
                )
            }
            .addOnCompleteListener {
                imageProxy.close()
            }
    }

    private fun getTargetPoints(mode: CompositionMode): List<Pair<Float, Float>> {
        return when (mode) {
            CompositionMode.RULE_OF_THIRDS -> listOf(
                0.333f to 0.333f,
                0.667f to 0.333f,
                0.333f to 0.667f,
                0.667f to 0.667f
            )
            CompositionMode.GOLDEN_RATIO -> listOf(
                0.382f to 0.382f,
                0.618f to 0.382f,
                0.382f to 0.618f,
                0.618f to 0.618f
            )
            CompositionMode.CENTER -> listOf(0.5f to 0.5f)
        }
    }

    private fun buildDirectionalHint(
        dx: Float,
        dy: Float,
        distance: Float,
        tolerance: Float,
        normTop: Float
    ): Pair<String, Boolean> {
        if (normTop < 0.04f) {
            return "↓ Turunkan Kamera (Beri Headroom)" to false
        }
        if (distance <= tolerance) {
            return "✓ Komposisi Pas — Siap Jepret / Rekam" to true
        }

        val horizontalHint = when {
            dx > tolerance -> "Geser Kamera ke Kiri ←"
            dx < -tolerance -> "Geser Kamera ke Kanan →"
            else -> ""
        }

        val verticalHint = when {
            dy > tolerance -> "Naikkan Sudut Kamera ↑"
            dy < -tolerance -> "Turunkan Sudut Kamera ↓"
            else -> ""
        }

        val combined = listOf(horizontalHint, verticalHint)
            .filter { it.isNotEmpty() }
            .joinToString(" • ")

        return combined to false
    }
}
