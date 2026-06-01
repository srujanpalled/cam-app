package com.srujan.procam

import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.params.ColorSpaceTransform
import android.hardware.camera2.params.RggbChannelVector
import android.util.Log
import android.util.Rational
import com.srujan.procam.util.Constants
import kotlin.math.*

/**
 * CaptureController: Manages all Camera2 capture request parameters.
 *
 * From spec Section 5 (Pro-Enthusiast Nature Suite):
 * - Bypasses Exynos ISP destructive sharpening & noise reduction
 * - Provides granular manual control over ISO, shutter speed, WB, and focus
 * - Supports save/restore of parameter presets
 *
 * ISP Overrides applied (always active):
 *   CONTROL_EFFECT_MODE = OFF
 *   EDGE_MODE = OFF
 *   NOISE_REDUCTION_MODE = OFF
 *   TONE_MAP_MODE = CONTRAST_CURVE
 */
class CaptureController {

    companion object {
        private const val TAG = "CaptureController"
    }

    // ── Control Mode ────────────────────────────────────────────────────────
    enum class ControlMode {
        AUTO,     // Camera handles exposure, WB, focus
        MANUAL    // User controls everything
    }

    var controlMode: ControlMode = ControlMode.AUTO
        set(value) {
            field = value
            Log.d(TAG, "Control mode: $value")
            onParameterChanged?.invoke()
        }

    // ── Manual Parameters ───────────────────────────────────────────────────
    var currentIso: Int = Constants.DEFAULT_ISO
        set(value) {
            field = value.coerceIn(sensorIsoRange?.first ?: Constants.ISO_MIN,
                                   sensorIsoRange?.second ?: Constants.ISO_MAX)
            onParameterChanged?.invoke()
        }

    var currentExposureTimeNs: Long = Constants.DEFAULT_EXPOSURE_NS
        set(value) {
            field = value.coerceIn(sensorExposureRange?.first ?: Constants.EXPOSURE_MIN_NS,
                                   sensorExposureRange?.second ?: Constants.EXPOSURE_MAX_NS)
            onParameterChanged?.invoke()
        }

    var currentWhiteBalanceKelvin: Int = Constants.DEFAULT_WB_KELVIN
        set(value) {
            field = value.coerceIn(Constants.WB_MIN_KELVIN, Constants.WB_MAX_KELVIN)
            onParameterChanged?.invoke()
        }

    var currentFocusDistance: Float = Constants.DEFAULT_FOCUS_DISTANCE
        set(value) {
            field = value.coerceIn(0f, sensorMaxFocusDistance)
            onParameterChanged?.invoke()
        }

    // ── Flash Mode ──────────────────────────────────────────────────────────
    enum class FlashMode { OFF, ON, AUTO }

    var flashMode: FlashMode = FlashMode.OFF
        set(value) {
            field = value
            onParameterChanged?.invoke()
        }

    // ── Sensor limits (set from CameraEngine after enumeration) ─────────────
    var sensorIsoRange: Pair<Int, Int>? = null
    var sensorExposureRange: Pair<Long, Long>? = null
    var sensorMaxFocusDistance: Float = 10f

    // ── Callback when any parameter changes ─────────────────────────────────
    var onParameterChanged: (() -> Unit)? = null

    // ══════════════════════════════════════════════════════════════════════════
    //  ISP OVERRIDES — From Spec Section 5
    // ══════════════════════════════════════════════════════════════════════════

    /**
     * Apply ISP overrides to bypass Samsung's destructive processing.
     * These are ALWAYS applied regardless of auto/manual mode.
     *
     * From spec:
     *   captureRequestBuilder.set(CONTROL_EFFECT_MODE, OFF)
     *   captureRequestBuilder.set(EDGE_MODE, OFF)
     *   captureRequestBuilder.set(NOISE_REDUCTION_MODE, OFF)
     *   captureRequestBuilder.set(TONE_MAP_MODE, CONTRAST_CURVE)
     */
    fun applyIspOverrides(builder: CaptureRequest.Builder) {
        // Disable all post-processing effects
        builder.set(CaptureRequest.CONTROL_EFFECT_MODE,
            CaptureRequest.CONTROL_EFFECT_MODE_OFF)

        // Disable edge enhancement (ISP sharpening)
        builder.set(CaptureRequest.EDGE_MODE,
            CaptureRequest.EDGE_MODE_OFF)

        // Disable hardware noise reduction
        builder.set(CaptureRequest.NOISE_REDUCTION_MODE,
            CaptureRequest.NOISE_REDUCTION_MODE_OFF)

        // Use contrast curve tone mapping (allows custom tone curves later)
        builder.set(CaptureRequest.TONEMAP_MODE,
            CaptureRequest.TONEMAP_MODE_CONTRAST_CURVE)
    }

    // ══════════════════════════════════════════════════════════════════════════
    //  APPLY CONTROLS TO CAPTURE REQUEST
    // ══════════════════════════════════════════════════════════════════════════

    /**
     * Apply the current control settings to a CaptureRequest.Builder.
     * In AUTO mode, uses 3A algorithms. In MANUAL mode, overrides everything.
     */
    fun applyToRequest(builder: CaptureRequest.Builder) {
        // Flash
        when (flashMode) {
            FlashMode.OFF -> {
                builder.set(CaptureRequest.FLASH_MODE, CaptureRequest.FLASH_MODE_OFF)
                builder.set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON)
            }
            FlashMode.ON -> {
                builder.set(CaptureRequest.FLASH_MODE, CaptureRequest.FLASH_MODE_SINGLE)
                builder.set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON_ALWAYS_FLASH)
            }
            FlashMode.AUTO -> {
                builder.set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON_AUTO_FLASH)
            }
        }

        when (controlMode) {
            ControlMode.AUTO -> applyAutoMode(builder)
            ControlMode.MANUAL -> applyManualMode(builder)
        }
    }

    /**
     * AUTO mode: Let Camera2 3A handle exposure, WB, and focus.
     */
    private fun applyAutoMode(builder: CaptureRequest.Builder) {
        builder.set(CaptureRequest.CONTROL_MODE, CaptureRequest.CONTROL_MODE_AUTO)
        builder.set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON)
        builder.set(CaptureRequest.CONTROL_AWB_MODE, CaptureRequest.CONTROL_AWB_MODE_AUTO)
        builder.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE)
    }

    /**
     * MANUAL mode: Full manual control over ISO, exposure, WB, and focus.
     */
    private fun applyManualMode(builder: CaptureRequest.Builder) {
        // Disable all automatic controls
        builder.set(CaptureRequest.CONTROL_MODE, CaptureRequest.CONTROL_MODE_OFF)

        // ── ISO ─────────────────────────────────────────────────────────────
        builder.set(CaptureRequest.SENSOR_SENSITIVITY, currentIso)

        // ── Exposure Time ───────────────────────────────────────────────────
        builder.set(CaptureRequest.SENSOR_EXPOSURE_TIME, currentExposureTimeNs)

        // ── White Balance (manual via color correction gains) ────────────────
        builder.set(CaptureRequest.CONTROL_AWB_MODE, CaptureRequest.CONTROL_AWB_MODE_OFF)
        builder.set(CaptureRequest.COLOR_CORRECTION_MODE,
            CaptureRequest.COLOR_CORRECTION_MODE_TRANSFORM_MATRIX)

        val gains = colorTemperatureToGains(currentWhiteBalanceKelvin)
        builder.set(CaptureRequest.COLOR_CORRECTION_GAINS, gains)

        // Identity color correction transform (gains handle the WB shift)
        val identity = ColorSpaceTransform(intArrayOf(
            1, 1,   0, 1,   0, 1,
            0, 1,   1, 1,   0, 1,
            0, 1,   0, 1,   1, 1
        ))
        builder.set(CaptureRequest.COLOR_CORRECTION_TRANSFORM, identity)

        // ── Focus ───────────────────────────────────────────────────────────
        builder.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_OFF)
        builder.set(CaptureRequest.LENS_FOCUS_DISTANCE, currentFocusDistance)
    }

    // ══════════════════════════════════════════════════════════════════════════
    //  WHITE BALANCE CONVERSION
    // ══════════════════════════════════════════════════════════════════════════

    /**
     * Convert color temperature (Kelvin) to Camera2 RggbChannelVector gains.
     * Uses the Tanner Helland approximation of the Planckian locus.
     *
     * This allows precise manual white balance control without relying on the
     * stock Samsung AWB which produces inaccurate skin tones.
     */
    private fun colorTemperatureToGains(kelvin: Int): RggbChannelVector {
        val temp = kelvin / 100.0

        // Calculate RGB values using Tanner Helland algorithm
        val red: Double
        val green: Double
        val blue: Double

        // Red channel
        red = if (temp <= 66) {
            255.0
        } else {
            329.698727446 * (temp - 60).pow(-0.1332047592)
        }

        // Green channel
        green = if (temp <= 66) {
            99.4708025861 * ln(temp) - 161.1195681661
        } else {
            288.1221695283 * (temp - 60).pow(-0.0755148492)
        }

        // Blue channel
        blue = if (temp >= 66) {
            255.0
        } else if (temp <= 19) {
            0.0
        } else {
            138.5177312231 * ln(temp - 10) - 305.0447927307
        }

        // Normalize to 0..1 range
        val rNorm = red.coerceIn(0.0, 255.0) / 255.0
        val gNorm = green.coerceIn(0.0, 255.0) / 255.0
        val bNorm = blue.coerceIn(0.0, 255.0) / 255.0

        // Convert to Camera2 gains (inverse, normalized to green channel)
        // Lower gain = more of that color (warm = low blue gain, high red gain)
        val rGain = (gNorm / rNorm).toFloat().coerceIn(0.1f, 10f)
        val bGain = (gNorm / bNorm).toFloat().coerceIn(0.1f, 10f)

        return RggbChannelVector(rGain, 1.0f, 1.0f, bGain)
    }

    // ══════════════════════════════════════════════════════════════════════════
    //  PRESETS (Save / Restore)
    // ══════════════════════════════════════════════════════════════════════════

    data class Preset(
        val name: String,
        val iso: Int,
        val exposureTimeNs: Long,
        val whiteBalanceKelvin: Int,
        val focusDistance: Float,
        val controlMode: ControlMode
    )

    /**
     * Save current settings as a named preset.
     */
    fun savePreset(name: String): Preset {
        return Preset(
            name = name,
            iso = currentIso,
            exposureTimeNs = currentExposureTimeNs,
            whiteBalanceKelvin = currentWhiteBalanceKelvin,
            focusDistance = currentFocusDistance,
            controlMode = controlMode
        )
    }

    /**
     * Restore settings from a saved preset.
     */
    fun loadPreset(preset: Preset) {
        controlMode = preset.controlMode
        currentIso = preset.iso
        currentExposureTimeNs = preset.exposureTimeNs
        currentWhiteBalanceKelvin = preset.whiteBalanceKelvin
        currentFocusDistance = preset.focusDistance
    }

    /**
     * Get a human-readable summary of current exposure settings.
     */
    fun getExposureSummary(): String {
        val shutterStr = Constants.exposureToString(currentExposureTimeNs)
        return if (controlMode == ControlMode.AUTO) {
            "AUTO"
        } else {
            "ISO $currentIso  ${shutterStr}s  ${currentWhiteBalanceKelvin}K"
        }
    }
}
