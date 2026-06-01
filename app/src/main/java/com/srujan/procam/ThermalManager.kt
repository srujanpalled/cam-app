package com.srujan.procam

import android.os.Handler
import android.os.Looper
import android.util.Log

/**
 * ThermalManager: Kotlin wrapper for native SoC temperature monitoring.
 *
 * From spec Section 8: Intelligent Thermal Throttling Manager.
 * Queries temperature at 1Hz and dispatches throttle events to the pipeline.
 *
 * Thresholds:
 *   Normal:   10-frame burst, ML every 2nd frame
 *   Warning (>45°C):  6-frame burst, ML every 5th frame
 *   Critical (>50°C): 1-frame capture, ML every 10th frame + UI warning
 */
class ThermalManager {

    companion object {
        private const val TAG = "ThermalManager"
        private const val POLL_INTERVAL_MS = 1000L // 1 Hz
    }

    enum class ThermalLevel { NORMAL, WARNING, CRITICAL }

    var currentLevel: ThermalLevel = ThermalLevel.NORMAL
        private set
    var currentTemperature: Float = 25f
        private set

    var onThermalLevelChanged: ((ThermalLevel, Float) -> Unit)? = null

    // Throttle parameters per level (from spec Section 8)
    data class ThrottleConfig(
        val maxStackFrames: Int,
        val mlInferenceInterval: Int
    )

    val throttleConfig: ThrottleConfig
        get() = when (currentLevel) {
            ThermalLevel.NORMAL -> ThrottleConfig(maxStackFrames = 10, mlInferenceInterval = 2)
            ThermalLevel.WARNING -> ThrottleConfig(maxStackFrames = 6, mlInferenceInterval = 5)
            ThermalLevel.CRITICAL -> ThrottleConfig(maxStackFrames = 1, mlInferenceInterval = 10)
        }

    private val handler = Handler(Looper.getMainLooper())
    private var isMonitoring = false

    private val pollRunnable = object : Runnable {
        override fun run() {
            if (!isMonitoring) return

            currentTemperature = NativeBridge.nativeGetSoCTemperature()
            val nativeLevel = NativeBridge.nativeGetThermalLevel()

            val newLevel = when (nativeLevel) {
                2 -> ThermalLevel.CRITICAL
                1 -> ThermalLevel.WARNING
                else -> ThermalLevel.NORMAL
            }

            if (newLevel != currentLevel) {
                currentLevel = newLevel
                Log.w(TAG, "Thermal level changed: $newLevel (${currentTemperature}°C)")
                onThermalLevelChanged?.invoke(newLevel, currentTemperature)
            }

            handler.postDelayed(this, POLL_INTERVAL_MS)
        }
    }

    fun startMonitoring() {
        if (isMonitoring) return
        isMonitoring = true
        handler.post(pollRunnable)
        Log.i(TAG, "Thermal monitoring started (1 Hz)")
    }

    fun stopMonitoring() {
        isMonitoring = false
        handler.removeCallbacks(pollRunnable)
        Log.i(TAG, "Thermal monitoring stopped")
    }
}
