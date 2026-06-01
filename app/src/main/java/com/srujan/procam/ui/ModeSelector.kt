package com.srujan.procam.ui

import android.content.Context
import android.graphics.Typeface
import android.util.AttributeSet
import android.view.Gravity
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import com.srujan.procam.R

/**
 * ModeSelector: Horizontal scrollable mode strip widget.
 * From spec Section 4: Photo | Night | Beauty | Timelapse | Pro
 * Each mode configures the full pipeline (capture params + shader chain + export format).
 */
class ModeSelector @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null, defStyleAttr: Int = 0
) : HorizontalScrollView(context, attrs, defStyleAttr) {

    enum class CameraMode { PHOTO, VIDEO, NIGHT, BEAUTY, TIMELAPSE, PRO }

    var activeMode: CameraMode = CameraMode.PHOTO
        private set

    var onModeChanged: ((CameraMode) -> Unit)? = null

    private val modeContainer: LinearLayout
    private val modeViews = mutableMapOf<CameraMode, TextView>()

    private val modeLabels = mapOf(
        CameraMode.PHOTO to "Photo",
        CameraMode.VIDEO to "Video",
        CameraMode.NIGHT to "Night",
        CameraMode.BEAUTY to "Beauty",
        CameraMode.TIMELAPSE to "Timelapse",
        CameraMode.PRO to "Pro"
    )

    init {
        isHorizontalScrollBarEnabled = false
        isFillViewport = true

        modeContainer = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
            setPadding(dp(16), dp(8), dp(16), dp(8))
        }

        for (mode in CameraMode.entries) {
            val tv = TextView(context).apply {
                text = modeLabels[mode]
                textSize = 13f
                setTypeface(null, Typeface.NORMAL)
                gravity = Gravity.CENTER
                setPadding(dp(16), dp(8), dp(16), dp(8))
                setOnClickListener { selectMode(mode) }
            }
            modeViews[mode] = tv
            modeContainer.addView(tv)
        }

        addView(modeContainer)
        updateHighlight()
    }

    fun selectMode(mode: CameraMode) {
        if (mode == activeMode) return
        activeMode = mode
        updateHighlight()
        onModeChanged?.invoke(mode)
    }

    private fun updateHighlight() {
        val accentColor = ContextCompat.getColor(context, R.color.accent_primary)
        val dimColor = ContextCompat.getColor(context, R.color.text_secondary)

        for ((mode, tv) in modeViews) {
            if (mode == activeMode) {
                tv.setTextColor(accentColor)
                tv.textSize = 14f
                tv.setTypeface(null, Typeface.BOLD)
            } else {
                tv.setTextColor(dimColor)
                tv.textSize = 13f
                tv.setTypeface(null, Typeface.NORMAL)
            }
        }
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
}
