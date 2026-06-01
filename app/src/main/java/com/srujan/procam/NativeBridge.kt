package com.srujan.procam

/**
 * NativeBridge: Kotlin interface to the native C++ processing pipeline.
 * Loads libprocam_native.so and exposes JNI methods for all native operations.
 */
object NativeBridge {

    init {
        System.loadLibrary("procam_native")
    }

    // Pipeline lifecycle
    external fun nativeInitPipeline(width: Int, height: Int): Boolean
    external fun nativeDestroyPipeline()

    // YUV → RGBA conversion (NEON-optimized, spec Section 3)
    external fun nativeConvertYuvToRgba(
        yPlane: ByteArray, uvPlane: ByteArray,
        yRowStride: Int, uvRowStride: Int, uvPixelStride: Int,
        width: Int, height: Int,
        outputRgba: IntArray
    )

    // Multi-frame alignment & stacking (spec Section 9)
    external fun nativeAddFrameToStack(
        rgbaFrame: IntArray, width: Int, height: Int,
        gyroX: Float, gyroY: Float, gyroZ: Float
    )
    external fun nativeGetStackedResult(): IntArray?

    // Thermal monitoring (spec Section 8)
    external fun nativeGetSoCTemperature(): Float
    external fun nativeGetThermalLevel(): Int
}
