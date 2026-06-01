package com.srujan.procam.ui

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.*
import androidx.fragment.app.Fragment
import com.srujan.procam.ExportManager
import com.srujan.procam.R
import com.srujan.procam.StorageCalculator

/**
 * SettingsFragment: Full settings panel for ProCam.
 * From spec Sections 7, 11, 12: Export format, GPS privacy, beauty mode toggle,
 * TIFF archive mode, grid overlay, and storage usage display.
 */
class SettingsFragment : Fragment() {

    companion object {
        private const val TAG = "SettingsFragment"
        const val PREFS_NAME = "procam_settings"
    }

    interface SettingsListener {
        fun onExportFormatChanged(format: ExportManager.ExportFormat)
        fun onGeotagToggled(enabled: Boolean)
        fun onBeautyModeToggled(enabled: Boolean)
        fun onGridToggled(enabled: Boolean)
        fun onZebraToggled(enabled: Boolean)
        fun onFocusPeakingToggled(enabled: Boolean)
        fun onHistogramToggled(enabled: Boolean)
        fun onSettingsClosed()
    }

    var listener: SettingsListener? = null
    private val storageCalculator = StorageCalculator()

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        val root = LinearLayout(requireContext()).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(resources.getColor(R.color.surface_primary, null))
            setPadding(dp(24), dp(48), dp(24), dp(24))
        }

        val prefs = requireContext().getSharedPreferences(PREFS_NAME, 0)

        // Title
        root.addView(createTitle("Settings"))
        root.addView(createDivider())

        // ── Export Format ────────────────────────────────────────────────────
        root.addView(createSectionHeader("Export Format"))
        val formatGroup = RadioGroup(requireContext()).apply {
            orientation = RadioGroup.VERTICAL
        }
        val formats = listOf(
            "Standard (JPEG, ~8MB)" to ExportManager.ExportFormat.JPEG,
            "Enhanced (Lossless WebP, ~15MB)" to ExportManager.ExportFormat.WEBP_LOSSLESS,
            "Archive (TIFF 16-bit, ~75MB)" to ExportManager.ExportFormat.TIFF
        )
        val savedFormat = prefs.getString("export_format", "JPEG")
        formats.forEachIndexed { _, (label, format) ->
            val rb = RadioButton(requireContext()).apply {
                text = label
                setTextColor(resources.getColor(R.color.text_primary, null))
                id = View.generateViewId()
                isChecked = format.name == savedFormat
            }
            formatGroup.addView(rb)
        }
        formatGroup.setOnCheckedChangeListener { group, checkedId ->
            val idx = (0 until group.childCount).first { group.getChildAt(it).id == checkedId }
            val format = formats[idx].second
            prefs.edit().putString("export_format", format.name).apply()
            listener?.onExportFormatChanged(format)
        }
        root.addView(formatGroup)
        root.addView(createDivider())

        // ── Pro Tools Toggles ───────────────────────────────────────────────
        root.addView(createSectionHeader("Pro Tools"))
        root.addView(createToggle("Live Histogram", prefs.getBoolean("histogram", false)) { enabled ->
            prefs.edit().putBoolean("histogram", enabled).apply()
            listener?.onHistogramToggled(enabled)
        })
        root.addView(createToggle("Zebra Stripes", prefs.getBoolean("zebra", false)) { enabled ->
            prefs.edit().putBoolean("zebra", enabled).apply()
            listener?.onZebraToggled(enabled)
        })
        root.addView(createToggle("Focus Peaking", prefs.getBoolean("focus_peaking", false)) { enabled ->
            prefs.edit().putBoolean("focus_peaking", enabled).apply()
            listener?.onFocusPeakingToggled(enabled)
        })
        root.addView(createToggle("Grid Overlay", prefs.getBoolean("grid", false)) { enabled ->
            prefs.edit().putBoolean("grid", enabled).apply()
            listener?.onGridToggled(enabled)
        })
        root.addView(createDivider())

        // ── Beauty Mode ─────────────────────────────────────────────────────
        root.addView(createSectionHeader("Portrait"))
        root.addView(createToggle("Beauty Mode (Opt-In)", prefs.getBoolean("beauty", false)) { enabled ->
            prefs.edit().putBoolean("beauty", enabled).apply()
            listener?.onBeautyModeToggled(enabled)
        })
        root.addView(createDivider())

        // ── Privacy ─────────────────────────────────────────────────────────
        root.addView(createSectionHeader("Privacy"))
        root.addView(createToggle("GPS Geotagging", prefs.getBoolean("geotag", true)) { enabled ->
            prefs.edit().putBoolean("geotag", enabled).apply()
            listener?.onGeotagToggled(enabled)
        })
        root.addView(createDivider())

        // ── Storage Info ────────────────────────────────────────────────────
        root.addView(createSectionHeader("Storage"))
        val storageInfo = storageCalculator.getStorageInfo()
        val storageText = """
            Available: ${storageCalculator.formatSize(storageInfo.availableBytes)}
            Est. JPEG shots: ${storageInfo.estimatedShotsJpeg}
            Est. WebP shots: ${storageInfo.estimatedShotsWebP}
            Est. TIFF shots: ${storageInfo.estimatedShotsTiff}
        """.trimIndent()
        root.addView(TextView(requireContext()).apply {
            text = storageText
            setTextColor(when (storageInfo.level) {
                StorageCalculator.StorageLevel.CRITICAL -> resources.getColor(R.color.status_warning, null)
                StorageCalculator.StorageLevel.WARNING -> resources.getColor(R.color.accent_primary, null)
                else -> resources.getColor(R.color.text_secondary, null)
            })
            textSize = 13f
            setPadding(0, dp(8), 0, dp(8))
        })

        // ── Close Button ────────────────────────────────────────────────────
        root.addView(createDivider())
        root.addView(Button(requireContext()).apply {
            text = "Close"
            setOnClickListener { listener?.onSettingsClosed() }
            setBackgroundColor(resources.getColor(R.color.accent_primary, null))
            setTextColor(resources.getColor(R.color.black, null))
            setPadding(dp(16), dp(12), dp(16), dp(12))
        })

        val scrollView = ScrollView(requireContext()).apply {
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            addView(root)
        }

        return scrollView
    }

    // ── UI Helpers ───────────────────────────────────────────────────────────

    private fun createTitle(text: String) = TextView(requireContext()).apply {
        this.text = text
        textSize = 22f
        setTextColor(resources.getColor(R.color.text_primary, null))
        setPadding(0, 0, 0, dp(16))
    }

    private fun createSectionHeader(text: String) = TextView(requireContext()).apply {
        this.text = text
        textSize = 14f
        setTextColor(resources.getColor(R.color.accent_primary, null))
        setPadding(0, dp(12), 0, dp(8))
        setTypeface(null, android.graphics.Typeface.BOLD)
    }

    private fun createToggle(label: String, checked: Boolean, onChange: (Boolean) -> Unit): View {
        return LinearLayout(requireContext()).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
            setPadding(0, dp(4), 0, dp(4))

            addView(TextView(requireContext()).apply {
                text = label
                textSize = 15f
                setTextColor(resources.getColor(R.color.text_primary, null))
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            })

            addView(Switch(requireContext()).apply {
                isChecked = checked
                setOnCheckedChangeListener { _, isChecked -> onChange(isChecked) }
            })
        }
    }

    private fun createDivider() = View(requireContext()).apply {
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, dp(1)
        ).apply { setMargins(0, dp(8), 0, dp(8)) }
        setBackgroundColor(resources.getColor(R.color.surface_controls, null))
    }

    private fun dp(value: Int): Int =
        (value * resources.displayMetrics.density).toInt()
}
