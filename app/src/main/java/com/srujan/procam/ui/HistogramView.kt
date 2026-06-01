package com.srujan.procam.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.util.AttributeSet
import android.view.View
import com.srujan.procam.R

/**
 * HistogramView: Live histogram overlay widget.
 * From spec Section 5: Reads 256-bin histogram data from GPU compute shader SSBO.
 * Renders semi-transparent RGB + luminance line chart overlay at 60fps.
 */
class HistogramView @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null, defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private val lumaData = IntArray(256)
    private val redData = IntArray(256)
    private val greenData = IntArray(256)
    private val blueData = IntArray(256)

    private val lumaPath = Path()
    private val redPath = Path()
    private val greenPath = Path()
    private val bluePath = Path()

    private val lumaPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE; style = Paint.Style.STROKE; strokeWidth = 1.5f; alpha = 200
    }
    private val redPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.RED; style = Paint.Style.FILL; alpha = 80
    }
    private val greenPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.GREEN; style = Paint.Style.FILL; alpha = 60
    }
    private val bluePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.BLUE; style = Paint.Style.FILL; alpha = 60
    }
    private val bgPaint = Paint().apply {
        color = Color.BLACK; alpha = 120
    }
    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE; style = Paint.Style.STROKE; strokeWidth = 1f; alpha = 60
    }

    /**
     * Update histogram data from GPU SSBO readback.
     * histogramBuffer layout: [0..255]=luma, [256..511]=R, [512..767]=G, [768..1023]=B
     */
    fun updateData(histogramBuffer: IntArray) {
        if (histogramBuffer.size < 1024) return
        System.arraycopy(histogramBuffer, 0, lumaData, 0, 256)
        System.arraycopy(histogramBuffer, 256, redData, 0, 256)
        System.arraycopy(histogramBuffer, 512, greenData, 0, 256)
        System.arraycopy(histogramBuffer, 768, blueData, 0, 256)
        invalidate()
    }

    /** Update with just luminance data (simpler mode). */
    fun updateLumaOnly(data: IntArray) {
        if (data.size < 256) return
        System.arraycopy(data, 0, lumaData, 0, 256)
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat(); val h = height.toFloat()
        if (w <= 0 || h <= 0) return

        // Background
        canvas.drawRoundRect(0f, 0f, w, h, 8f, 8f, bgPaint)
        canvas.drawRoundRect(0f, 0f, w, h, 8f, 8f, borderPaint)

        // Find max value for normalization
        val maxVal = maxOf(
            lumaData.max(), redData.max(), greenData.max(), blueData.max(), 1
        )

        val binW = w / 256f
        val pad = 4f

        // Draw filled RGB channels
        drawFilledHistogram(canvas, redData, maxVal, binW, w, h, pad, redPaint)
        drawFilledHistogram(canvas, greenData, maxVal, binW, w, h, pad, greenPaint)
        drawFilledHistogram(canvas, blueData, maxVal, binW, w, h, pad, bluePaint)

        // Draw luminance line on top
        lumaPath.reset()
        lumaPath.moveTo(pad, h - pad)
        for (i in 0 until 256) {
            val x = pad + i * binW
            val y = h - pad - (lumaData[i].toFloat() / maxVal) * (h - 2 * pad)
            if (i == 0) lumaPath.moveTo(x, y) else lumaPath.lineTo(x, y)
        }
        canvas.drawPath(lumaPath, lumaPaint)
    }

    private fun drawFilledHistogram(
        canvas: Canvas, data: IntArray, maxVal: Int,
        binW: Float, w: Float, h: Float, pad: Float, paint: Paint
    ) {
        val path = Path()
        path.moveTo(pad, h - pad)
        for (i in 0 until 256) {
            val x = pad + i * binW
            val y = h - pad - (data[i].toFloat() / maxVal) * (h - 2 * pad)
            path.lineTo(x, y)
        }
        path.lineTo(w - pad, h - pad)
        path.close()
        canvas.drawPath(path, paint)
    }
}
