package com.srujan.procam.util

import android.util.Range

/**
 * Application-wide constants derived from the Samsung Galaxy M35 5G engineering specification.
 * Sensor limits, ISP parameters, MST color table, and default capture values.
 */
object Constants {

    // ── Camera Hardware (Galaxy M35 5G) ─────────────────────────────────────
    const val PRIMARY_SENSOR_MP = 50       // 50 MP primary (ISOCELL GN2)
    const val PRIMARY_BINNED_MP = 12       // Pixel-binned output: 12.5 MP
    const val ULTRAWIDE_SENSOR_MP = 8      // 8 MP ultrawide
    const val OIS_SUPPORTED = true

    // ── Default Capture Parameters ──────────────────────────────────────────
    const val DEFAULT_ISO = 100
    const val DEFAULT_EXPOSURE_NS = 33_333_333L   // 1/30s in nanoseconds
    const val DEFAULT_WB_KELVIN = 5500            // Daylight
    const val DEFAULT_FOCUS_DISTANCE = 0f         // Infinity (diopters)

    // ── ISO Range (Exynos 1380 typical limits) ──────────────────────────────
    const val ISO_MIN = 40
    const val ISO_MAX = 3200

    // ── Exposure Time Range (nanoseconds) ───────────────────────────────────
    const val EXPOSURE_MIN_NS = 125_000L          // 1/8000s
    const val EXPOSURE_MAX_NS = 125_000_000L      // 1/8s

    // ── White Balance Range (Kelvin) ────────────────────────────────────────
    const val WB_MIN_KELVIN = 2000
    const val WB_MAX_KELVIN = 10000

    // ── JPEG Export Quality (Phase 1) ───────────────────────────────────────
    const val JPEG_QUALITY = 97

    // ── Shutter Speed Display Values ────────────────────────────────────────
    // Maps of common exposure times in nanoseconds to human-readable strings
    val SHUTTER_SPEEDS: List<Pair<Long, String>> = listOf(
        125_000L to "1/8000",
        250_000L to "1/4000",
        500_000L to "1/2000",
        1_000_000L to "1/1000",
        2_000_000L to "1/500",
        4_000_000L to "1/250",
        8_000_000L to "1/125",
        16_666_667L to "1/60",
        33_333_333L to "1/30",
        66_666_667L to "1/15",
        125_000_000L to "1/8"
    )

    // ── Monk Skin Tone (MST) Scale ──────────────────────────────────────────
    // From spec Section 4: Color Science Equity
    data class MSTEntry(
        val level: Int,
        val hex: String,
        val r: Float, val g: Float, val b: Float,
        val description: String
    )

    val MST_TABLE: List<MSTEntry> = listOf(
        MSTEntry(5,  "#d7bd96", 0.843f, 0.741f, 0.588f, "Light Brown / Wheatish"),
        MSTEntry(6,  "#a07e56", 0.627f, 0.494f, 0.337f, "Medium Brown"),
        MSTEntry(7,  "#825c43", 0.510f, 0.361f, 0.263f, "South Asian / Olive / Tan"),
        MSTEntry(8,  "#604134", 0.376f, 0.255f, 0.204f, "Deep South Asian / Indian"),
        MSTEntry(9,  "#3a312a", 0.227f, 0.192f, 0.165f, "Very Dark / Melanin-Rich"),
        MSTEntry(10, "#292420", 0.161f, 0.141f, 0.125f, "Deepest Dark Complexions")
    )

    // ── Hardware Support Level Names ────────────────────────────────────────
    val HW_LEVEL_NAMES = mapOf(
        0 to "LIMITED",
        1 to "FULL",
        2 to "LEGACY",
        3 to "LEVEL_3",
        4 to "EXTERNAL"
    )

    /**
     * Find the nearest shutter speed display string for a given exposure time in nanoseconds.
     */
    fun exposureToString(exposureNs: Long): String {
        var closest = SHUTTER_SPEEDS[0]
        var minDiff = Long.MAX_VALUE
        for (entry in SHUTTER_SPEEDS) {
            val diff = kotlin.math.abs(entry.first - exposureNs)
            if (diff < minDiff) {
                minDiff = diff
                closest = entry
            }
        }
        return closest.second
    }

    /**
     * Convert a 0..1 slider position to a logarithmic ISO value within [min, max].
     * ISO perception is logarithmic, so we map linearly in log space.
     */
    fun sliderToIso(position: Float, min: Int = ISO_MIN, max: Int = ISO_MAX): Int {
        val logMin = kotlin.math.ln(min.toFloat())
        val logMax = kotlin.math.ln(max.toFloat())
        val logVal = logMin + position * (logMax - logMin)
        return kotlin.math.exp(logVal.toDouble()).toInt().coerceIn(min, max)
    }

    /**
     * Convert ISO value back to a 0..1 slider position.
     */
    fun isoToSlider(iso: Int, min: Int = ISO_MIN, max: Int = ISO_MAX): Float {
        val logMin = kotlin.math.ln(min.toFloat())
        val logMax = kotlin.math.ln(max.toFloat())
        val logVal = kotlin.math.ln(iso.toFloat())
        return ((logVal - logMin) / (logMax - logMin)).coerceIn(0f, 1f)
    }

    /**
     * Convert a 0..1 slider position to an exposure time (nanoseconds), log-scaled.
     */
    fun sliderToExposure(position: Float): Long {
        val logMin = kotlin.math.ln(EXPOSURE_MIN_NS.toFloat())
        val logMax = kotlin.math.ln(EXPOSURE_MAX_NS.toFloat())
        val logVal = logMin + position * (logMax - logMin)
        return kotlin.math.exp(logVal.toDouble()).toLong().coerceIn(EXPOSURE_MIN_NS, EXPOSURE_MAX_NS)
    }

    /**
     * Convert exposure time back to a 0..1 slider position.
     */
    fun exposureToSlider(exposureNs: Long): Float {
        val logMin = kotlin.math.ln(EXPOSURE_MIN_NS.toFloat())
        val logMax = kotlin.math.ln(EXPOSURE_MAX_NS.toFloat())
        val logVal = kotlin.math.ln(exposureNs.toFloat())
        return ((logVal - logMin) / (logMax - logMin)).coerceIn(0f, 1f)
    }
}
