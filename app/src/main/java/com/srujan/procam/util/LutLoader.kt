package com.srujan.procam.util

import android.content.Context
import android.opengl.GLES30
import android.util.Log
import java.io.BufferedReader
import java.io.InputStreamReader
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * LutLoader: Generates and manages 3D LUT textures for the GPU shader pipeline.
 *
 * From spec Section 4: Color Science Equity.
 * Generates 33×33×33 3D LUT textures programmatically based on MST color profiles
 * and scene presets. Also supports loading .cube files from assets.
 *
 * Each LUT is uploaded as a GL_TEXTURE_3D with GL_RGB16F format.
 */
object LutLoader {

    private const val TAG = "LutLoader"
    private const val LUT_SIZE = 33 // 33×33×33 as per spec Section 4 (35937 entries)

    // Cache of generated LUT texture IDs
    private val lutCache = mutableMapOf<String, Int>()

    /**
     * Generate a 3D LUT texture for the given MST skin tone level.
     * Applies warm tone preservation and shadow lift specific to the MST level.
     */
    fun generateMstLut(mstLevel: Int): Int {
        val key = "mst_$mstLevel"
        lutCache[key]?.let { return it }

        val mstEntry = Constants.MST_TABLE.find { it.level == mstLevel } ?: return 0

        val data = FloatArray(LUT_SIZE * LUT_SIZE * LUT_SIZE * 3)
        var idx = 0

        for (b in 0 until LUT_SIZE) {
            for (g in 0 until LUT_SIZE) {
                for (r in 0 until LUT_SIZE) {
                    val rf = r.toFloat() / (LUT_SIZE - 1)
                    val gf = g.toFloat() / (LUT_SIZE - 1)
                    val bf = b.toFloat() / (LUT_SIZE - 1)

                    // Calculate skin tone proximity
                    val skinDist = Math.sqrt(
                        ((rf - mstEntry.r) * (rf - mstEntry.r) +
                         (gf - mstEntry.g) * (gf - mstEntry.g) +
                         (bf - mstEntry.b) * (bf - mstEntry.b)).toDouble()
                    ).toFloat()

                    // Apply correction only near skin tones (smooth falloff)
                    val influence = Math.max(0f, 1f - skinDist * 3f)

                    // Warm tone preservation: boost red/green, reduce blue slightly
                    val warmShift = influence * 0.03f
                    // Shadow lift for darker skin tones
                    val shadowLift = if (mstLevel >= 8) influence * 0.05f else 0f

                    data[idx++] = Math.min(1f, rf + warmShift + shadowLift)
                    data[idx++] = Math.min(1f, gf + warmShift * 0.5f + shadowLift)
                    data[idx++] = Math.min(1f, bf - warmShift * 0.3f + shadowLift * 0.5f)
                }
            }
        }

        val texId = uploadLutTexture(data)
        lutCache[key] = texId
        Log.d(TAG, "Generated MST $mstLevel LUT → texture $texId")
        return texId
    }

    /**
     * Generate a preset LUT (Golden Hour, Night Sky, Waterfall).
     */
    fun generatePresetLut(presetName: String): Int {
        lutCache[presetName]?.let { return it }

        val data = FloatArray(LUT_SIZE * LUT_SIZE * LUT_SIZE * 3)
        var idx = 0

        for (b in 0 until LUT_SIZE) {
            for (g in 0 until LUT_SIZE) {
                for (r in 0 until LUT_SIZE) {
                    var rf = r.toFloat() / (LUT_SIZE - 1)
                    var gf = g.toFloat() / (LUT_SIZE - 1)
                    var bf = b.toFloat() / (LUT_SIZE - 1)

                    when (presetName) {
                        "golden_hour" -> {
                            // Warm tones: boost red/yellow, increase contrast on midtones
                            val luma = 0.2126f * rf + 0.7152f * gf + 0.0722f * bf
                            val contrastBoost = (luma - 0.5f) * 0.15f
                            rf = Math.min(1f, rf * 1.08f + contrastBoost + 0.02f)
                            gf = Math.min(1f, gf * 1.03f + contrastBoost)
                            bf = Math.max(0f, bf * 0.92f + contrastBoost)
                        }
                        "night_sky" -> {
                            // Cold tones: preserve deep blues, reduce warm tones
                            rf = Math.max(0f, rf * 0.90f)
                            gf = Math.max(0f, gf * 0.93f)
                            bf = Math.min(1f, bf * 1.10f + 0.02f)
                            // Noise compensation: slight shadow lift
                            val shadowLift = Math.max(0f, 0.03f - rf * 0.03f)
                            rf += shadowLift; gf += shadowLift; bf += shadowLift
                        }
                        "waterfall" -> {
                            // Slightly cool, high clarity, smooth tones
                            val luma = 0.2126f * rf + 0.7152f * gf + 0.0722f * bf
                            rf = Math.min(1f, rf * 0.97f + luma * 0.03f)
                            gf = Math.min(1f, gf * 1.02f + luma * 0.02f)
                            bf = Math.min(1f, bf * 1.05f)
                        }
                        else -> { /* Identity LUT */ }
                    }

                    data[idx++] = rf.coerceIn(0f, 1f)
                    data[idx++] = gf.coerceIn(0f, 1f)
                    data[idx++] = bf.coerceIn(0f, 1f)
                }
            }
        }

        val texId = uploadLutTexture(data)
        lutCache[presetName] = texId
        Log.d(TAG, "Generated preset '$presetName' LUT → texture $texId")
        return texId
    }

    /**
     * Generate identity LUT (no color change — used as default).
     */
    fun generateIdentityLut(): Int {
        lutCache["identity"]?.let { return it }

        val data = FloatArray(LUT_SIZE * LUT_SIZE * LUT_SIZE * 3)
        var idx = 0
        for (b in 0 until LUT_SIZE) {
            for (g in 0 until LUT_SIZE) {
                for (r in 0 until LUT_SIZE) {
                    data[idx++] = r.toFloat() / (LUT_SIZE - 1)
                    data[idx++] = g.toFloat() / (LUT_SIZE - 1)
                    data[idx++] = b.toFloat() / (LUT_SIZE - 1)
                }
            }
        }

        val texId = uploadLutTexture(data)
        lutCache["identity"] = texId
        return texId
    }

    /**
     * Parse a .cube LUT file from assets and upload as 3D texture.
     */
    fun loadCubeFile(context: Context, assetPath: String): Int {
        lutCache[assetPath]?.let { return it }

        try {
            val reader = BufferedReader(InputStreamReader(context.assets.open(assetPath)))
            var lutSize = 0
            val values = mutableListOf<Float>()

            reader.forEachLine { line ->
                val trimmed = line.trim()
                when {
                    trimmed.startsWith("LUT_3D_SIZE") -> {
                        lutSize = trimmed.split("\\s+".toRegex()).last().toInt()
                    }
                    trimmed.isNotEmpty() && !trimmed.startsWith("#") &&
                    !trimmed.startsWith("TITLE") && !trimmed.startsWith("DOMAIN") -> {
                        val parts = trimmed.split("\\s+".toRegex())
                        if (parts.size == 3) {
                            values.add(parts[0].toFloat())
                            values.add(parts[1].toFloat())
                            values.add(parts[2].toFloat())
                        }
                    }
                }
            }
            reader.close()

            if (lutSize > 0 && values.size == lutSize * lutSize * lutSize * 3) {
                val texId = uploadLutTexture(values.toFloatArray(), lutSize)
                lutCache[assetPath] = texId
                Log.d(TAG, "Loaded .cube LUT '$assetPath' (${lutSize}³) → texture $texId")
                return texId
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to load .cube file: $assetPath", e)
        }
        return 0
    }

    /**
     * Upload float RGB data as a GL_TEXTURE_3D.
     */
    private fun uploadLutTexture(data: FloatArray, size: Int = LUT_SIZE): Int {
        val texIds = IntArray(1)
        GLES30.glGenTextures(1, texIds, 0)
        val texId = texIds[0]

        GLES30.glBindTexture(GLES30.GL_TEXTURE_3D, texId)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_3D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_3D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_3D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_3D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_3D, GLES30.GL_TEXTURE_WRAP_R, GLES30.GL_CLAMP_TO_EDGE)

        val buffer = ByteBuffer.allocateDirect(data.size * 4)
            .order(ByteOrder.nativeOrder())
            .asFloatBuffer()
            .put(data)
            .position(0)

        GLES30.glTexImage3D(
            GLES30.GL_TEXTURE_3D, 0,
            GLES30.GL_RGB16F,
            size, size, size, 0,
            GLES30.GL_RGB, GLES30.GL_FLOAT,
            buffer
        )

        GLES30.glBindTexture(GLES30.GL_TEXTURE_3D, 0)
        return texId
    }

    /**
     * Release all cached LUT textures.
     */
    fun releaseAll() {
        val texIds = lutCache.values.toIntArray()
        if (texIds.isNotEmpty()) {
            GLES30.glDeleteTextures(texIds.size, texIds, 0)
        }
        lutCache.clear()
    }
}
