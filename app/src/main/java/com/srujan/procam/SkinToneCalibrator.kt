package com.srujan.procam

import android.graphics.Bitmap
import android.graphics.Rect
import android.util.Log
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.face.Face
import com.google.mlkit.vision.face.FaceDetection
import com.google.mlkit.vision.face.FaceDetectorOptions
import com.srujan.procam.util.Constants
import kotlin.math.sqrt

/**
 * SkinToneCalibrator: ML Kit face detection → Monk Skin Tone (MST) mapping.
 *
 * From spec Section 4: Color Science Equity.
 * - Runs ML Kit face detection on every Nth preview frame (controlled by thermal manager)
 * - Extracts mean skin RGB within face bounding box
 * - Maps to closest MST level using Euclidean distance
 * - Signals PreviewRenderer to swap active 3D LUT texture
 */
class SkinToneCalibrator {

    companion object {
        private const val TAG = "SkinToneCalibrator"
    }

    // ML Kit face detector configured for speed (spec: PERFORMANCE_MODE_FAST)
    private val faceDetector = FaceDetection.getClient(
        FaceDetectorOptions.Builder()
            .setPerformanceMode(FaceDetectorOptions.PERFORMANCE_MODE_FAST)
            .setLandmarkMode(FaceDetectorOptions.LANDMARK_MODE_NONE)
            .setContourMode(FaceDetectorOptions.CONTOUR_MODE_NONE)
            .setClassificationMode(FaceDetectorOptions.CLASSIFICATION_MODE_NONE)
            .setMinFaceSize(0.15f)
            .build()
    )

    // Current detection state
    var detectedMstLevel: Int = -1
        private set
    var faceBoundingBox: Rect? = null
        private set
    var normalizedFaceBBox: FloatArray = floatArrayOf(0f, 0f, 0f, 0f) // x, y, w, h normalized
        private set

    // Callback
    var onSkinToneDetected: ((mstLevel: Int, faceBBox: Rect) -> Unit)? = null

    // Frame skip counter (controlled by thermal manager)
    var inferenceInterval: Int = 2 // Process every Nth frame
    private var frameCounter = 0

    /**
     * Process a camera frame for face detection and skin tone analysis.
     * Call this from the preview callback.
     */
    fun processFrame(bitmap: Bitmap, rotation: Int = 0) {
        frameCounter++
        if (frameCounter % inferenceInterval != 0) return

        val inputImage = InputImage.fromBitmap(bitmap, rotation)

        faceDetector.process(inputImage)
            .addOnSuccessListener { faces ->
                if (faces.isNotEmpty()) {
                    // Use the largest face
                    val face = faces.maxByOrNull {
                        it.boundingBox.width() * it.boundingBox.height()
                    } ?: return@addOnSuccessListener

                    analyzeSkinTone(bitmap, face)
                } else {
                    detectedMstLevel = -1
                    faceBoundingBox = null
                }
            }
            .addOnFailureListener { e ->
                Log.e(TAG, "Face detection failed", e)
            }
    }

    /**
     * Extract mean skin tone RGB from within the face bounding box,
     * then map to the closest MST level using Euclidean distance.
     */
    private fun analyzeSkinTone(bitmap: Bitmap, face: Face) {
        val bbox = face.boundingBox

        // Clamp bbox to image bounds
        val left = bbox.left.coerceIn(0, bitmap.width - 1)
        val top = bbox.top.coerceIn(0, bitmap.height - 1)
        val right = bbox.right.coerceIn(left + 1, bitmap.width)
        val bottom = bbox.bottom.coerceIn(top + 1, bitmap.height)

        faceBoundingBox = Rect(left, top, right, bottom)

        // Calculate normalized bbox for shader
        normalizedFaceBBox = floatArrayOf(
            left.toFloat() / bitmap.width,
            top.toFloat() / bitmap.height,
            (right - left).toFloat() / bitmap.width,
            (bottom - top).toFloat() / bitmap.height
        )

        // Sample center region of face (avoid hair/chin — use 40% center crop)
        val sampleLeft = left + (right - left) * 3 / 10
        val sampleTop = top + (bottom - top) * 3 / 10
        val sampleRight = left + (right - left) * 7 / 10
        val sampleBottom = top + (bottom - top) * 7 / 10

        var rSum = 0L; var gSum = 0L; var bSum = 0L; var count = 0L

        // Sample every 4th pixel for speed
        for (y in sampleTop until sampleBottom step 4) {
            for (x in sampleLeft until sampleRight step 4) {
                if (x in 0 until bitmap.width && y in 0 until bitmap.height) {
                    val pixel = bitmap.getPixel(x, y)
                    rSum += (pixel shr 16) and 0xFF
                    gSum += (pixel shr 8) and 0xFF
                    bSum += pixel and 0xFF
                    count++
                }
            }
        }

        if (count == 0L) return

        // Normalize to 0..1
        val meanR = (rSum.toFloat() / count) / 255f
        val meanG = (gSum.toFloat() / count) / 255f
        val meanB = (bSum.toFloat() / count) / 255f

        // Find closest MST level using Euclidean distance
        var closestLevel = -1
        var minDist = Float.MAX_VALUE

        for (entry in Constants.MST_TABLE) {
            val dist = sqrt(
                (meanR - entry.r) * (meanR - entry.r) +
                (meanG - entry.g) * (meanG - entry.g) +
                (meanB - entry.b) * (meanB - entry.b)
            )
            if (dist < minDist) {
                minDist = dist
                closestLevel = entry.level
            }
        }

        if (closestLevel != detectedMstLevel) {
            Log.d(TAG, "Skin tone: R=%.2f G=%.2f B=%.2f → MST $closestLevel (dist=%.3f)"
                .format(meanR, meanG, meanB, minDist))
            detectedMstLevel = closestLevel
            onSkinToneDetected?.invoke(closestLevel, faceBoundingBox!!)
        }
    }

    fun release() {
        faceDetector.close()
    }
}
