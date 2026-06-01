package com.srujan.procam.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.os.Build
import android.util.AttributeSet
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import androidx.core.content.ContextCompat
import com.google.android.material.tabs.TabLayout
import com.srujan.procam.R
import com.srujan.procam.util.Constants

/**
 * ManualControlsView: Custom compound view for camera parameter control.
 *
 * Displays a horizontal tab selector (AUTO | ISO | SHUTTER | WB | FOCUS)
 * with a seekbar and value readout for the selected parameter.
 * Provides haptic feedback on value changes.
 *
 * Layout structure:
 * ┌──────────────────────────────────────────────────┐
 * │  [AUTO] [ISO] [SHUTTER] [WB] [FOCUS]             │  ← Parameter tabs
 * ├──────────────────────────────────────────────────┤
 * │                 ISO 400                           │  ← Current value
 * │  ◄════════════════●════════════════►              │  ← SeekBar
 * │  40                              3200             │  ← Min / Max labels
 * └──────────────────────────────────────────────────┘
 */
class ManualControlsView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : LinearLayout(context, attrs, defStyleAttr) {

    // ── Active parameter ────────────────────────────────────────────────────
    enum class Parameter { AUTO, ISO, SHUTTER, WB, FOCUS }

    var activeParameter: Parameter = Parameter.AUTO
        private set

    // ── Listener ────────────────────────────────────────────────────────────
    interface OnControlChangeListener {
        fun onModeChanged(isManual: Boolean)
        fun onIsoChanged(iso: Int)
        fun onShutterSpeedChanged(exposureNs: Long)
        fun onWhiteBalanceChanged(kelvin: Int)
        fun onFocusDistanceChanged(distance: Float)
    }

    var listener: OnControlChangeListener? = null

    // ── Sensor limits (set by CameraFragment) ───────────────────────────────
    var isoMin: Int = Constants.ISO_MIN
    var isoMax: Int = Constants.ISO_MAX
    var maxFocusDistance: Float = 10f

    // ── UI Elements ─────────────────────────────────────────────────────────
    private val tabLayout: TabLayout
    private val valueLabel: TextView
    private val seekBar: SeekBar
    private val minLabel: TextView
    private val maxLabel: TextView
    private val sliderContainer: LinearLayout

    // ── Haptic vibrator ─────────────────────────────────────────────────────
    private val vibrator: Vibrator? by lazy {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val manager = context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager
            manager?.defaultVibrator
        } else {
            @Suppress("DEPRECATION")
            context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
        }
    }

    // Track last haptic tick value to avoid over-vibrating
    private var lastHapticTick = -1

    init {
        orientation = VERTICAL

        // ── Tab Layout (Parameter Selector) ─────────────────────────────────
        tabLayout = TabLayout(context).apply {
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
            tabMode = TabLayout.MODE_SCROLLABLE
            tabGravity = TabLayout.GRAVITY_FILL
            setSelectedTabIndicatorColor(ContextCompat.getColor(context, R.color.accent_primary))
            setTabTextColors(
                ContextCompat.getColor(context, R.color.tab_inactive_text),
                ContextCompat.getColor(context, R.color.accent_primary)
            )
            setBackgroundColor(0x00000000) // Transparent
        }

        // Add tabs for each parameter
        val tabs = listOf("AUTO", "ISO", "SS", "WB", "MF")
        for (label in tabs) {
            tabLayout.addTab(tabLayout.newTab().setText(label))
        }
        addView(tabLayout)

        // ── Slider Container (hidden in AUTO mode) ──────────────────────────
        sliderContainer = LinearLayout(context).apply {
            orientation = VERTICAL
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
            setPadding(0, dpToPx(8), 0, dpToPx(4))
            visibility = GONE
        }

        // ── Value Label ─────────────────────────────────────────────────────
        valueLabel = TextView(context).apply {
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
            gravity = Gravity.CENTER
            textSize = 16f
            setTextColor(ContextCompat.getColor(context, R.color.accent_primary))
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setPadding(0, 0, 0, dpToPx(4))
        }
        sliderContainer.addView(valueLabel)

        // ── SeekBar ─────────────────────────────────────────────────────────
        seekBar = SeekBar(context).apply {
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, dpToPx(40))
            max = 1000 // Use 0..1000 for fine-grained control, map to actual values
            progress = 500
            progressTintList = ContextCompat.getColorStateList(context, R.color.accent_primary)
            thumbTintList = ContextCompat.getColorStateList(context, R.color.slider_thumb)
            progressBackgroundTintList = ContextCompat.getColorStateList(context, R.color.slider_track)
        }
        sliderContainer.addView(seekBar)

        // ── Min/Max Labels Row ──────────────────────────────────────────────
        val minMaxRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
            setPadding(dpToPx(16), 0, dpToPx(16), 0)
        }

        minLabel = TextView(context).apply {
            layoutParams = LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f)
            textSize = 10f
            setTextColor(ContextCompat.getColor(context, R.color.text_secondary))
            typeface = Typeface.MONOSPACE
        }
        minMaxRow.addView(minLabel)

        maxLabel = TextView(context).apply {
            layoutParams = LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f)
            gravity = Gravity.END
            textSize = 10f
            setTextColor(ContextCompat.getColor(context, R.color.text_secondary))
            typeface = Typeface.MONOSPACE
        }
        minMaxRow.addView(maxLabel)

        sliderContainer.addView(minMaxRow)
        addView(sliderContainer)

        // ── Wire up listeners ───────────────────────────────────────────────
        setupTabListener()
        setupSeekBarListener()
    }

    private fun setupTabListener() {
        tabLayout.addOnTabSelectedListener(object : TabLayout.OnTabSelectedListener {
            override fun onTabSelected(tab: TabLayout.Tab) {
                activeParameter = Parameter.entries[tab.position]
                performHapticTick()

                if (activeParameter == Parameter.AUTO) {
                    sliderContainer.visibility = GONE
                    listener?.onModeChanged(false)
                } else {
                    sliderContainer.visibility = VISIBLE
                    listener?.onModeChanged(true)
                    updateSliderForParameter()
                }
            }

            override fun onTabUnselected(tab: TabLayout.Tab) {}
            override fun onTabReselected(tab: TabLayout.Tab) {}
        })
    }

    private fun setupSeekBarListener() {
        seekBar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar, progress: Int, fromUser: Boolean) {
                if (!fromUser) return
                val position = progress / 1000f

                when (activeParameter) {
                    Parameter.ISO -> {
                        val iso = Constants.sliderToIso(position, isoMin, isoMax)
                        valueLabel.text = "ISO $iso"
                        hapticOnMajorChange(iso / 100)
                        listener?.onIsoChanged(iso)
                    }
                    Parameter.SHUTTER -> {
                        val exposureNs = Constants.sliderToExposure(position)
                        val shutterStr = Constants.exposureToString(exposureNs)
                        valueLabel.text = "${shutterStr}s"
                        hapticOnMajorChange((position * 20).toInt())
                        listener?.onShutterSpeedChanged(exposureNs)
                    }
                    Parameter.WB -> {
                        val kelvin = (Constants.WB_MIN_KELVIN +
                                position * (Constants.WB_MAX_KELVIN - Constants.WB_MIN_KELVIN)).toInt()
                        valueLabel.text = "${kelvin}K"
                        hapticOnMajorChange(kelvin / 500)
                        listener?.onWhiteBalanceChanged(kelvin)
                    }
                    Parameter.FOCUS -> {
                        val distance = position * maxFocusDistance
                        valueLabel.text = if (distance < 0.01f) "∞ (Infinity)" else String.format("%.2f diopters", distance)
                        hapticOnMajorChange((position * 20).toInt())
                        listener?.onFocusDistanceChanged(distance)
                    }
                    else -> {}
                }
            }

            override fun onStartTrackingTouch(seekBar: SeekBar) {
                performHapticTick()
            }

            override fun onStopTrackingTouch(seekBar: SeekBar) {}
        })
    }

    /**
     * Update the slider range, labels, and current position for the active parameter.
     */
    private fun updateSliderForParameter() {
        when (activeParameter) {
            Parameter.ISO -> {
                minLabel.text = isoMin.toString()
                maxLabel.text = isoMax.toString()
                valueLabel.text = "ISO ${Constants.DEFAULT_ISO}"
                seekBar.progress = (Constants.isoToSlider(Constants.DEFAULT_ISO, isoMin, isoMax) * 1000).toInt()
            }
            Parameter.SHUTTER -> {
                minLabel.text = "1/8000"
                maxLabel.text = "1/8"
                val shutterStr = Constants.exposureToString(Constants.DEFAULT_EXPOSURE_NS)
                valueLabel.text = "${shutterStr}s"
                seekBar.progress = (Constants.exposureToSlider(Constants.DEFAULT_EXPOSURE_NS) * 1000).toInt()
            }
            Parameter.WB -> {
                minLabel.text = "${Constants.WB_MIN_KELVIN}K"
                maxLabel.text = "${Constants.WB_MAX_KELVIN}K"
                valueLabel.text = "${Constants.DEFAULT_WB_KELVIN}K"
                val position = (Constants.DEFAULT_WB_KELVIN - Constants.WB_MIN_KELVIN).toFloat() /
                        (Constants.WB_MAX_KELVIN - Constants.WB_MIN_KELVIN)
                seekBar.progress = (position * 1000).toInt()
            }
            Parameter.FOCUS -> {
                minLabel.text = "∞"
                maxLabel.text = "Macro"
                valueLabel.text = "∞ (Infinity)"
                seekBar.progress = 0
            }
            else -> {}
        }
    }

    /**
     * Update the displayed value externally (e.g., when loading a preset).
     */
    fun setIsoValue(iso: Int) {
        if (activeParameter == Parameter.ISO) {
            valueLabel.text = "ISO $iso"
            seekBar.progress = (Constants.isoToSlider(iso, isoMin, isoMax) * 1000).toInt()
        }
    }

    fun setShutterValue(exposureNs: Long) {
        if (activeParameter == Parameter.SHUTTER) {
            valueLabel.text = "${Constants.exposureToString(exposureNs)}s"
            seekBar.progress = (Constants.exposureToSlider(exposureNs) * 1000).toInt()
        }
    }

    fun setWhiteBalanceValue(kelvin: Int) {
        if (activeParameter == Parameter.WB) {
            valueLabel.text = "${kelvin}K"
            val position = (kelvin - Constants.WB_MIN_KELVIN).toFloat() /
                    (Constants.WB_MAX_KELVIN - Constants.WB_MIN_KELVIN)
            seekBar.progress = (position * 1000).toInt()
        }
    }

    fun setFocusValue(distance: Float) {
        if (activeParameter == Parameter.FOCUS) {
            valueLabel.text = if (distance < 0.01f) "∞ (Infinity)" else String.format("%.2f diopters", distance)
            seekBar.progress = ((distance / maxFocusDistance) * 1000).toInt()
        }
    }

    // ══════════════════════════════════════════════════════════════════════════
    //  HAPTIC FEEDBACK
    // ══════════════════════════════════════════════════════════════════════════

    /**
     * Provide a subtle haptic tick when crossing major value boundaries.
     * Prevents over-vibrating by only firing when the quantized value changes.
     */
    private fun hapticOnMajorChange(quantizedValue: Int) {
        if (quantizedValue != lastHapticTick) {
            lastHapticTick = quantizedValue
            performHapticTick()
        }
    }

    private fun performHapticTick() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            vibrator?.vibrate(VibrationEffect.createOneShot(10, VibrationEffect.DEFAULT_AMPLITUDE))
        } else {
            performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        }
    }

    // ── Utility ─────────────────────────────────────────────────────────────
    private fun dpToPx(dp: Int): Int =
        (dp * context.resources.displayMetrics.density).toInt()
}
