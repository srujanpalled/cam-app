package com.srujan.procam

import android.util.Log
import com.srujan.procam.util.LutLoader

/**
 * PresetManager: Scenic presets from spec Section 6.
 * Each preset modifies both capture parameters and GPU LUT profiles.
 *
 * - Golden Hour: AWB 5800K-6500K, midtone contrast boost, warm LUT
 * - Night Sky (Astro): Focus infinity, long exposure, ISO 1600, cold LUT
 *   Supports up to 4s effective exposure via 32× 1/8s multi-frame stacking
 * - Waterfall: ISO 40, max exposure 1/8s, triggers 10-frame burst stack
 *   for smooth, silky motion blur
 */
class PresetManager(
    private val captureController: CaptureController
) {
    companion object {
        private const val TAG = "PresetManager"
    }

    enum class Preset { NONE, GOLDEN_HOUR, NIGHT_SKY, WATERFALL }

    var activePreset: Preset = Preset.NONE
        private set

    var onPresetChanged: ((Preset, Int) -> Unit)? = null // (preset, lutTextureId)

    /**
     * Number of frames to auto-burst on shutter press.
     * From spec L254-255: Waterfall "triggers a fast 10-frame burst stack".
     * 0 = no auto-burst (standard single capture).
     */
    val autoBurstFrameCount: Int
        get() = when (activePreset) {
            Preset.WATERFALL -> 10
            else -> 0
        }

    /**
     * Number of frames for software multi-frame stacking (long-exposure simulation).
     * From spec L252: Night Sky "up to 4s via software multi-frame stacking"
     * = 32 × 1/8s hardware exposures = 4 seconds effective.
     * 0 = no stacking (standard single capture).
     */
    val softwareStackingFrames: Int
        get() = when (activePreset) {
            Preset.NIGHT_SKY -> 32  // 32 × 1/8s = 4s effective exposure
            Preset.WATERFALL -> 10  // 10-frame motion blur stack
            else -> 0
        }

    /**
     * Apply a scene preset — updates capture parameters AND loads the matching LUT.
     */
    fun applyPreset(preset: Preset) {
        activePreset = preset
        captureController.controlMode = CaptureController.ControlMode.MANUAL

        when (preset) {
            Preset.GOLDEN_HOUR -> {
                // AWB lock 5800K–6500K, midtone contrast, warm LUT
                captureController.currentWhiteBalanceKelvin = 6200
                captureController.currentIso = 200
                captureController.currentExposureTimeNs = 8_000_000L // 1/125s
                captureController.currentFocusDistance = 0f // AF
                Log.d(TAG, "Applied Golden Hour preset")
            }
            Preset.NIGHT_SKY -> {
                // Focus infinity, ISO 1600, long exposure (1/8s hardware)
                // Effective 4s via 32-frame stacking (spec L252)
                captureController.currentWhiteBalanceKelvin = 4000
                captureController.currentIso = 1600
                captureController.currentExposureTimeNs = 125_000_000L // 1/8s
                captureController.currentFocusDistance = 0f // Infinity
                Log.d(TAG, "Applied Night Sky (Astro): 1/8s × ${softwareStackingFrames} = 4s effective")
            }
            Preset.WATERFALL -> {
                // ISO 40, max exposure, 10-frame burst stack for motion blur (spec L254-255)
                captureController.currentWhiteBalanceKelvin = 5500
                captureController.currentIso = 40
                captureController.currentExposureTimeNs = 125_000_000L // 1/8s
                captureController.currentFocusDistance = 0f
                Log.d(TAG, "Applied Waterfall: auto-burst ${autoBurstFrameCount} frames")
            }
            Preset.NONE -> {
                captureController.controlMode = CaptureController.ControlMode.AUTO
                Log.d(TAG, "Cleared preset — back to AUTO")
            }
        }

        // Generate and load the corresponding LUT
        val lutTexId = when (preset) {
            Preset.GOLDEN_HOUR -> LutLoader.generatePresetLut("golden_hour")
            Preset.NIGHT_SKY -> LutLoader.generatePresetLut("night_sky")
            Preset.WATERFALL -> LutLoader.generatePresetLut("waterfall")
            Preset.NONE -> LutLoader.generateIdentityLut()
        }

        onPresetChanged?.invoke(preset, lutTexId)
    }
}
