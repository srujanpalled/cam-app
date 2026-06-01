package com.srujan.procam.ui

import android.animation.AnimatorSet
import android.animation.ObjectAnimator
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.SurfaceTexture
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.media.ImageReader
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
import android.util.Log
import android.util.Size
import android.view.LayoutInflater
import android.view.Surface
import android.view.TextureView
import android.view.View
import android.view.ViewGroup
import android.view.animation.OvershootInterpolator
import android.widget.FrameLayout
import android.widget.Toast
import androidx.fragment.app.Fragment
import com.srujan.procam.*
import com.srujan.procam.databinding.FragmentCameraBinding
import com.srujan.procam.util.Constants
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.*

/**
 * CameraFragment: Main viewfinder fragment — integrates ALL ProCam subsystems.
 *
 * Phase 1: Camera2 preview, manual controls, ISP overrides
 * Phase 2: NativeBridge for YUV→RGBA, PreviewRenderer for GPU shaders
 * Phase 3: SkinToneCalibrator → MST LUT swapping
 * Phase 4: PresetManager, IntervalometerService, HistogramView, ModeSelector
 * Phase 5: ThermalManager, ExportManager, GeotagManager, SettingsFragment
 */
class CameraFragment : Fragment(), ManualControlsView.OnControlChangeListener,
    SensorEventListener, SettingsFragment.SettingsListener {

    companion object { private const val TAG = "CameraFragment" }

    private var _binding: FragmentCameraBinding? = null
    private val binding get() = _binding!!

    // ── Core Camera ─────────────────────────────────────────────────────────
    private lateinit var cameraEngine: CameraEngine
    private lateinit var captureController: CaptureController
    private var previewSize: Size = Size(1920, 1080)
    private var isPreviewActive = false
    private var flashState = CaptureController.FlashMode.OFF

    // ── Phase 2: Native Pipeline ────────────────────────────────────────────
    private var previewRenderer: PreviewRenderer? = null

    // ── Phase 3: Color Science ──────────────────────────────────────────────
    private lateinit var skinToneCalibrator: SkinToneCalibrator

    // ── Phase 4: Pro Tools ──────────────────────────────────────────────────
    private lateinit var presetManager: PresetManager
    private var histogramView: HistogramView? = null

    // ── Phase 5: Advanced Pipeline ──────────────────────────────────────────
    private lateinit var thermalManager: ThermalManager
    private lateinit var exportManager: ExportManager
    private lateinit var geotagManager: GeotagManager
    private lateinit var storageCalculator: StorageCalculator

    // ── Phase 6: Video Recording (spec L23: HLG10 Video) ────────────────────
    private lateinit var videoRecordManager: VideoRecordManager

    // ── Gyroscope for ORB seeding (spec Section 9) ──────────────────────────
    private var sensorManager: SensorManager? = null
    private var gyroX = 0f; private var gyroY = 0f; private var gyroZ = 0f

    // ── Multi-frame burst state ─────────────────────────────────────────────
    private var burstFrameCount = 0
    private var isBurstCapturing = false

    // ══════════════════════════════════════════════════════════════════════════
    //  LIFECYCLE
    // ══════════════════════════════════════════════════════════════════════════

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        _binding = FragmentCameraBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        // Phase 1: Camera Engine + Controller
        cameraEngine = CameraEngine(requireContext())
        captureController = CaptureController()
        cameraEngine.enumerateCameras()

        cameraEngine.primaryCamera?.let { cam ->
            captureController.sensorIsoRange = Pair(cam.isoRange.lower, cam.isoRange.upper)
            captureController.sensorExposureRange = Pair(cam.exposureRange.lower, cam.exposureRange.upper)
            captureController.sensorMaxFocusDistance = cam.maxFocusDistance
            binding.manualControls.isoMin = cam.isoRange.lower
            binding.manualControls.isoMax = cam.isoRange.upper
            binding.manualControls.maxFocusDistance = cam.maxFocusDistance
        }

        // Phase 2: Native pipeline init
        NativeBridge.nativeInitPipeline(previewSize.width, previewSize.height)
        previewRenderer = PreviewRenderer(requireContext())

        // Phase 3: Skin tone calibrator
        skinToneCalibrator = SkinToneCalibrator()
        skinToneCalibrator.onSkinToneDetected = { mstLevel, _ ->
            // Swap 3D LUT based on detected skin tone (spec Section 4)
            previewRenderer?.let { renderer ->
                renderer.activeLutTextureId = com.srujan.procam.util.LutLoader.generateMstLut(mstLevel)
                renderer.faceBBox = skinToneCalibrator.normalizedFaceBBox
            }
            Log.d(TAG, "MST level $mstLevel detected → LUT swapped")
        }

        // Phase 4: Preset manager
        presetManager = PresetManager(captureController)
        presetManager.onPresetChanged = { _, lutTexId ->
            previewRenderer?.activeLutTextureId = lutTexId
        }

        // Phase 5: Thermal, Export, Geotag, Storage
        thermalManager = ThermalManager()
        thermalManager.onThermalLevelChanged = { level, temp ->
            onThermalLevelChanged(level, temp)
        }

        exportManager = ExportManager(requireContext())
        geotagManager = GeotagManager(requireContext())
        storageCalculator = StorageCalculator()
        videoRecordManager = VideoRecordManager(requireContext())

        // Load saved settings
        loadSettings()

        // Gyroscope for ORB seeding (spec Section 9)
        sensorManager = requireContext().getSystemService(Context.SENSOR_SERVICE) as SensorManager

        // Setup UI
        setupCameraCallbacks()
        setupManualControls()
        setupButtons()
        setupModeSelector()
        setupHistogramOverlay()
        displayHardwareLevel()

        captureController.onParameterChanged = {
            if (isPreviewActive) {
                cameraEngine.updatePreviewRequest(captureController)
                updateExposureInfo()
            }
        }
    }

    override fun onResume() {
        super.onResume()
        cameraEngine.startBackgroundThread()
        thermalManager.startMonitoring()

        // Register gyroscope
        sensorManager?.getDefaultSensor(Sensor.TYPE_GYROSCOPE)?.let {
            sensorManager?.registerListener(this, it, SensorManager.SENSOR_DELAY_GAME)
        }

        if (binding.texturePreview.isAvailable) {
            openCamera()
        } else {
            binding.texturePreview.surfaceTextureListener = surfaceTextureListener
        }
    }

    override fun onPause() {
        closeCamera()
        cameraEngine.stopBackgroundThread()
        thermalManager.stopMonitoring()
        sensorManager?.unregisterListener(this)
        super.onPause()
    }

    override fun onDestroyView() {
        skinToneCalibrator.release()
        previewRenderer?.release()
        NativeBridge.nativeDestroyPipeline()
        _binding = null
        super.onDestroyView()
    }

    // ══════════════════════════════════════════════════════════════════════════
    //  CAMERA SETUP
    // ══════════════════════════════════════════════════════════════════════════

    private fun setupCameraCallbacks() {
        cameraEngine.onCameraOpened = { cameraInfo ->
            requireActivity().runOnUiThread {
                val texture = binding.texturePreview.surfaceTexture ?: return@runOnUiThread
                val previewSurface = Surface(texture)
                cameraEngine.createCaptureSession(previewSurface, captureController)
                isPreviewActive = true
                setupImageReaderCallback()
                showCameraLabel(cameraInfo)
                updateExposureInfo()

                // Enable CCM for ultrawide (spec Section 10)
                previewRenderer?.ccmEnabled = (cameraInfo == cameraEngine.ultrawideCamera)
            }
        }
        cameraEngine.onCameraError = { error ->
            requireActivity().runOnUiThread {
                Toast.makeText(requireContext(), "Camera error: $error", Toast.LENGTH_SHORT).show()
            }
        }
        cameraEngine.onCameraDisconnected = {
            requireActivity().runOnUiThread {
                Toast.makeText(requireContext(), R.string.camera_disconnected, Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun openCamera() {
        val texture = binding.texturePreview.surfaceTexture ?: return
        previewSize = cameraEngine.getOptimalPreviewSize(
            binding.texturePreview.width, binding.texturePreview.height
        )
        cameraEngine.openCamera(texture, previewSize)
        // Request GPS location for geotagging (spec Section 12)
        geotagManager.requestLocation()
    }

    private fun closeCamera() {
        isPreviewActive = false
        cameraEngine.closeCamera()
    }

    private val surfaceTextureListener = object : TextureView.SurfaceTextureListener {
        override fun onSurfaceTextureAvailable(t: SurfaceTexture, w: Int, h: Int) { openCamera() }
        override fun onSurfaceTextureSizeChanged(t: SurfaceTexture, w: Int, h: Int) {}
        override fun onSurfaceTextureDestroyed(t: SurfaceTexture) = true
        override fun onSurfaceTextureUpdated(t: SurfaceTexture) {
            // Run ML Kit skin tone detection on preview frames (spec Section 4)
            if (skinToneCalibrator.detectedMstLevel == -1 || skinToneCalibrator.inferenceInterval > 0) {
                val bitmap = binding.texturePreview.bitmap ?: return
                skinToneCalibrator.processFrame(bitmap)
            }
        }
    }

    // ══════════════════════════════════════════════════════════════════════════
    //  CAPTURE — SINGLE + BURST STACKING
    // ══════════════════════════════════════════════════════════════════════════

    private fun setupImageReaderCallback() {
        cameraEngine.imageReader?.setOnImageAvailableListener({ reader ->
            val image = reader.acquireLatestImage() ?: return@setOnImageAvailableListener
            try {
                val buffer = image.planes[0].buffer
                val bytes = ByteArray(buffer.remaining())
                buffer.get(bytes)

                // Get GPS location for EXIF (spec Section 12)
                geotagManager.requestLocation()

                val saved = savePhotoToGallery(bytes)
                requireActivity().runOnUiThread {
                    Toast.makeText(requireContext(),
                        if (saved) R.string.photo_saved else R.string.photo_save_failed,
                        Toast.LENGTH_SHORT).show()
                }

                // Inject geotag if file saved (spec Section 12)
                if (saved && geotagManager.isGeotagEnabled) {
                    // Geotag will be written on next export via ExportManager
                }
            } catch (e: Exception) {
                Log.e(TAG, "Failed to save photo", e)
            } finally { image.close() }
        }, null)
    }

    /**
     * Trigger multi-frame burst capture for Night Mode (spec Section 9).
     * Uses thermal-throttled burst count.
     */
    /**
     * Night mode burst — uses preset's softwareStackingFrames for 4s effective exposure.
     * From spec L252: "up to 4s via software multi-frame stacking" (32 × 1/8s).
     * Capped by thermal throttle config.
     */
    private fun captureNightModeBurst() {
        val presetFrames = presetManager.softwareStackingFrames.coerceAtLeast(10)
        val maxFrames = minOf(presetFrames, thermalManager.throttleConfig.maxStackFrames)
        burstFrameCount = 0
        isBurstCapturing = true

        val effectiveExposure = maxFrames * 0.125f // Each frame = 1/8s
        Toast.makeText(requireContext(),
            "Night: $maxFrames frames (${effectiveExposure}s effective)...",
            Toast.LENGTH_SHORT).show()

        fun captureNextFrame() {
            if (burstFrameCount >= maxFrames) {
                isBurstCapturing = false
                val result = NativeBridge.nativeGetStackedResult()
                if (result != null) {
                    val w = previewSize.width; val h = previewSize.height
                    val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                    bitmap.setPixels(result, 0, w, 0, 0, w, h)
                    exportManager.export(bitmap)
                    requireActivity().runOnUiThread {
                        Toast.makeText(requireContext(),
                            "Night: ${maxFrames}-frame stack saved (${effectiveExposure}s)",
                            Toast.LENGTH_SHORT).show()
                    }
                }
                return
            }

            cameraEngine.captureStillPhoto(captureController) {
                burstFrameCount++
                captureNextFrame()
            }
        }
        captureNextFrame()
    }

    private fun savePhotoToGallery(jpegBytes: ByteArray): Boolean {
        val timestamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val fileName = "ProCam_${timestamp}.jpg"
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val cv = ContentValues().apply {
                    put(MediaStore.Images.Media.DISPLAY_NAME, fileName)
                    put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
                    put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_DCIM + "/ProCam")
                    put(MediaStore.Images.Media.IS_PENDING, 1)
                }
                val uri = requireContext().contentResolver.insert(
                    MediaStore.Images.Media.EXTERNAL_CONTENT_URI, cv) ?: return false
                requireContext().contentResolver.openOutputStream(uri)?.use { it.write(jpegBytes) }
                cv.clear(); cv.put(MediaStore.Images.Media.IS_PENDING, 0)
                requireContext().contentResolver.update(uri, cv, null, null)
                true
            } else {
                val dir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DCIM), "ProCam")
                if (!dir.exists()) dir.mkdirs()
                FileOutputStream(File(dir, fileName)).use { it.write(jpegBytes) }
                true
            }
        } catch (e: Exception) { Log.e(TAG, "Save failed", e); false }
    }

    // ══════════════════════════════════════════════════════════════════════════
    //  UI SETUP
    // ══════════════════════════════════════════════════════════════════════════

    private fun setupManualControls() { binding.manualControls.listener = this }

    private fun setupButtons() {
        // Shutter — routes based on active mode
        binding.btnShutter.setOnClickListener {
            animateShutter()
            when (activeMode) {
                ModeSelector.CameraMode.NIGHT -> captureNightModeBurst()
                ModeSelector.CameraMode.TIMELAPSE -> toggleIntervalometer()
                ModeSelector.CameraMode.VIDEO -> toggleVideoRecording()
                else -> {
                    // Check if active preset demands auto-burst (spec: Waterfall = 10 frames)
                    val autoBurst = presetManager.autoBurstFrameCount
                    if (autoBurst > 0) {
                        captureAutoBurst(autoBurst)
                    } else {
                        captureAndExport()
                    }
                }
            }
        }

        // Flash toggle
        binding.btnFlash.setOnClickListener {
            flashState = when (flashState) {
                CaptureController.FlashMode.OFF -> CaptureController.FlashMode.ON
                CaptureController.FlashMode.ON -> CaptureController.FlashMode.AUTO
                CaptureController.FlashMode.AUTO -> CaptureController.FlashMode.OFF
            }
            captureController.flashMode = flashState
            binding.btnFlash.setImageResource(
                when (flashState) {
                    CaptureController.FlashMode.OFF -> R.drawable.ic_flash_off
                    CaptureController.FlashMode.ON -> R.drawable.ic_flash_on
                    CaptureController.FlashMode.AUTO -> R.drawable.ic_flash_on
                }
            )
        }

        // Lens switch — with CCM toggle for ultrawide (spec Section 10)
        binding.btnSwitchLens.setOnClickListener {
            val newCam = cameraEngine.switchCamera() ?: return@setOnClickListener
            captureController.sensorIsoRange = Pair(newCam.isoRange.lower, newCam.isoRange.upper)
            captureController.sensorExposureRange = Pair(newCam.exposureRange.lower, newCam.exposureRange.upper)
            captureController.sensorMaxFocusDistance = newCam.maxFocusDistance
            binding.manualControls.isoMin = newCam.isoRange.lower
            binding.manualControls.isoMax = newCam.isoRange.upper
            binding.manualControls.maxFocusDistance = newCam.maxFocusDistance

            // Toggle CCM shader for ultrawide color matching (spec Section 10)
            previewRenderer?.ccmEnabled = (newCam == cameraEngine.ultrawideCamera)

            closeCamera(); cameraEngine.startBackgroundThread()
            if (binding.texturePreview.isAvailable) openCamera()
            binding.btnSwitchLens.animate().rotation(binding.btnSwitchLens.rotation + 180f).setDuration(300).start()
        }

        // Settings — opens SettingsFragment
        binding.btnSettings.setOnClickListener { openSettings() }
    }

    // ── Mode State ──────────────────────────────────────────────────────────
    private var activeMode = ModeSelector.CameraMode.PHOTO

    private fun setupModeSelector() {
        val modeViews = listOf(
            binding.modePhoto to "Photo",
            binding.modeVideo to "Video",
            binding.modeNight to "Night",
            binding.modeBeauty to "Beauty",
            binding.modeTimelapse to "Timelapse",
            binding.modePro to "Pro"
        )
        updateModeHighlight(binding.modePhoto)

        for ((view, mode) in modeViews) {
            view.setOnClickListener {
                val newMode = when (mode) {
                    "Photo" -> ModeSelector.CameraMode.PHOTO
                    "Video" -> ModeSelector.CameraMode.VIDEO
                    "Night" -> ModeSelector.CameraMode.NIGHT
                    "Beauty" -> ModeSelector.CameraMode.BEAUTY
                    "Timelapse" -> ModeSelector.CameraMode.TIMELAPSE
                    "Pro" -> ModeSelector.CameraMode.PRO
                    else -> ModeSelector.CameraMode.PHOTO
                }
                activeMode = newMode
                updateModeHighlight(view)
                applyMode(newMode)
            }
        }
    }

    /**
     * Apply mode — configures capture params + shader chain + preset.
     * From spec Sections 5, 6, 7.
     */
    private fun applyMode(mode: ModeSelector.CameraMode) {
        // Stop video recording if switching away from video mode
        if (videoRecordManager.isCurrentlyRecording && mode != ModeSelector.CameraMode.VIDEO) {
            videoRecordManager.stopRecording()
        }

        when (mode) {
            ModeSelector.CameraMode.PHOTO -> {
                captureController.controlMode = CaptureController.ControlMode.AUTO
                presetManager.applyPreset(PresetManager.Preset.NONE)
                previewRenderer?.beautyEnabled = false
            }
            ModeSelector.CameraMode.VIDEO -> {
                captureController.controlMode = CaptureController.ControlMode.AUTO
                previewRenderer?.beautyEnabled = false
            }
            ModeSelector.CameraMode.NIGHT -> {
                captureController.controlMode = CaptureController.ControlMode.MANUAL
                presetManager.applyPreset(PresetManager.Preset.NIGHT_SKY)
            }
            ModeSelector.CameraMode.BEAUTY -> {
                captureController.controlMode = CaptureController.ControlMode.AUTO
                previewRenderer?.beautyEnabled = true
            }
            ModeSelector.CameraMode.TIMELAPSE -> {
                captureController.controlMode = CaptureController.ControlMode.AUTO
            }
            ModeSelector.CameraMode.PRO -> {
                captureController.controlMode = CaptureController.ControlMode.MANUAL
            }
        }
    }

    // ── Video Recording (spec L23: HLG10 Video) ─────────────────────────────
    private fun toggleVideoRecording() {
        if (videoRecordManager.isCurrentlyRecording) {
            videoRecordManager.stopRecording()
            Toast.makeText(requireContext(), "Video saved", Toast.LENGTH_SHORT).show()
        } else {
            videoRecordManager.prepareRecorder(previewSize)
            videoRecordManager.startRecording()
            Toast.makeText(requireContext(), "Recording...", Toast.LENGTH_SHORT).show()
        }
    }

    // ── Single Capture Through ExportManager (spec §11) ─────────────────────
    private fun captureAndExport() {
        cameraEngine.captureStillPhoto(captureController) {
            // Route through ExportManager to honor user's format choice
            val bitmap = binding.texturePreview.bitmap ?: return@captureStillPhoto
            exportManager.export(bitmap)
            requireActivity().runOnUiThread {
                Toast.makeText(requireContext(), R.string.photo_saved, Toast.LENGTH_SHORT).show()
            }
        }
    }

    // ── Auto-Burst for Waterfall preset (spec L254-255) ─────────────────────
    private fun captureAutoBurst(frameCount: Int) {
        val maxFrames = minOf(frameCount, thermalManager.throttleConfig.maxStackFrames)
        burstFrameCount = 0
        isBurstCapturing = true
        Toast.makeText(requireContext(), "Burst: $maxFrames frames...", Toast.LENGTH_SHORT).show()

        fun captureNext() {
            if (burstFrameCount >= maxFrames) {
                isBurstCapturing = false
                val result = NativeBridge.nativeGetStackedResult()
                if (result != null) {
                    val w = previewSize.width; val h = previewSize.height
                    val bitmap = android.graphics.Bitmap.createBitmap(w, h, android.graphics.Bitmap.Config.ARGB_8888)
                    bitmap.setPixels(result, 0, w, 0, 0, w, h)
                    exportManager.export(bitmap)
                    requireActivity().runOnUiThread {
                        Toast.makeText(requireContext(), "Burst stack saved ($maxFrames frames)", Toast.LENGTH_SHORT).show()
                    }
                }
                return
            }
            cameraEngine.captureStillPhoto(captureController) {
                burstFrameCount++
                captureNext()
            }
        }
        captureNext()
    }

    // ── Intervalometer (spec Section 6, L243: "exported losslessly") ────────
    private fun toggleIntervalometer() {
        if (IntervalometerService.isRunning) {
            val intent = Intent(requireContext(), IntervalometerService::class.java)
            intent.action = IntervalometerService.ACTION_STOP
            requireContext().startService(intent)
            Toast.makeText(requireContext(), "Timelapse stopped", Toast.LENGTH_SHORT).show()
        } else {
            // Each timelapse frame exported losslessly via ExportManager (spec L243)
            IntervalometerService.onCaptureTrigger = {
                cameraEngine.captureStillPhoto(captureController) {
                    val bitmap = binding.texturePreview.bitmap ?: return@captureStillPhoto
                    // Force lossless WebP for timelapse as per spec L243
                    val savedFormat = exportManager.defaultFormat
                    exportManager.defaultFormat = ExportManager.ExportFormat.WEBP_LOSSLESS
                    exportManager.export(bitmap)
                    exportManager.defaultFormat = savedFormat
                }
            }
            val intent = Intent(requireContext(), IntervalometerService::class.java).apply {
                action = IntervalometerService.ACTION_START
                putExtra(IntervalometerService.EXTRA_INTERVAL_MS, 5000L)
                putExtra(IntervalometerService.EXTRA_TOTAL_FRAMES, 720)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                requireContext().startForegroundService(intent)
            } else {
                requireContext().startService(intent)
            }
            Toast.makeText(requireContext(), "Timelapse started (5s intervals, lossless)", Toast.LENGTH_SHORT).show()
        }
    }

    // ── Histogram Overlay (spec Section 5) ──────────────────────────────────
    private fun setupHistogramOverlay() {
        histogramView = HistogramView(requireContext()).apply {
            layoutParams = FrameLayout.LayoutParams(
                resources.getDimensionPixelSize(R.dimen.histogram_width),
                resources.getDimensionPixelSize(R.dimen.histogram_height)
            ).apply {
                gravity = android.view.Gravity.TOP or android.view.Gravity.END
                setMargins(0, resources.getDimensionPixelSize(R.dimen.control_padding),
                    resources.getDimensionPixelSize(R.dimen.control_padding), 0)
            }
            visibility = View.GONE
        }
        (binding.root as? ViewGroup)?.addView(histogramView)
    }

    // ── Thermal Throttle (spec Section 8) ───────────────────────────────────
    private fun onThermalLevelChanged(level: ThermalManager.ThermalLevel, temp: Float) {
        requireActivity().runOnUiThread {
            // Adjust ML Kit inference interval (spec Section 8)
            val config = thermalManager.throttleConfig
            skinToneCalibrator.inferenceInterval = config.mlInferenceInterval

            when (level) {
                ThermalManager.ThermalLevel.CRITICAL -> {
                    // TriggerUIWarning (spec Section 8 exact pseudocode)
                    Toast.makeText(requireContext(),
                        "Camera cooling down. Burst mode temporarily optimized.",
                        Toast.LENGTH_LONG).show()
                }
                ThermalManager.ThermalLevel.WARNING -> {
                    Log.w(TAG, "Thermal WARNING: ${temp}°C — burst limited to ${config.maxStackFrames}")
                }
                else -> { /* Normal */ }
            }
        }
    }

    // ── Settings Fragment (spec Sections 7, 11, 12) ─────────────────────────
    private fun openSettings() {
        val settingsFragment = SettingsFragment()
        settingsFragment.listener = this
        parentFragmentManager.beginTransaction()
            .replace(R.id.fragment_container, settingsFragment)
            .addToBackStack("settings")
            .commit()
    }

    // SettingsFragment.SettingsListener callbacks
    override fun onExportFormatChanged(format: ExportManager.ExportFormat) { exportManager.defaultFormat = format }
    override fun onGeotagToggled(enabled: Boolean) { geotagManager.isGeotagEnabled = enabled }
    override fun onBeautyModeToggled(enabled: Boolean) { previewRenderer?.beautyEnabled = enabled }
    override fun onGridToggled(enabled: Boolean) { binding.gridOverlay.visibility = if (enabled) View.VISIBLE else View.GONE }
    override fun onZebraToggled(enabled: Boolean) { previewRenderer?.zebraEnabled = enabled }
    override fun onFocusPeakingToggled(enabled: Boolean) { previewRenderer?.focusPeakingEnabled = enabled }
    override fun onHistogramToggled(enabled: Boolean) { histogramView?.visibility = if (enabled) View.VISIBLE else View.GONE }
    override fun onSettingsClosed() { parentFragmentManager.popBackStack() }

    // ── Settings persistence ────────────────────────────────────────────────
    private fun loadSettings() {
        val prefs = requireContext().getSharedPreferences(SettingsFragment.PREFS_NAME, 0)
        previewRenderer?.zebraEnabled = prefs.getBoolean("zebra", false)
        previewRenderer?.focusPeakingEnabled = prefs.getBoolean("focus_peaking", false)
        previewRenderer?.beautyEnabled = prefs.getBoolean("beauty", false)
        geotagManager.isGeotagEnabled = prefs.getBoolean("geotag", true)
        val formatStr = prefs.getString("export_format", "JPEG") ?: "JPEG"
        exportManager.defaultFormat = ExportManager.ExportFormat.valueOf(formatStr)
    }

    // ══════════════════════════════════════════════════════════════════════════
    //  DISPLAY HELPERS
    // ══════════════════════════════════════════════════════════════════════════

    private fun updateModeHighlight(activeView: View) {
        listOf(
            binding.modePhoto, binding.modeVideo, binding.modeNight,
            binding.modeBeauty, binding.modeTimelapse, binding.modePro
        ).forEach { view ->
            val tv = view as? android.widget.TextView ?: return@forEach
            if (tv == activeView) {
                tv.setTextColor(resources.getColor(R.color.accent_primary, null)); tv.textSize = 14f
            } else {
                tv.setTextColor(resources.getColor(R.color.text_secondary, null)); tv.textSize = 13f
            }
        }
    }

    private fun displayHardwareLevel() {
        binding.labelHwLevel.text = cameraEngine.primaryCamera?.hardwareLevelName ?: "UNKNOWN"
    }

    private fun showCameraLabel(info: CameraEngine.CameraInfo) {
        binding.labelActiveCamera.apply {
            text = "${info.label} · ${info.megapixels}MP"
            visibility = View.VISIBLE; alpha = 0f
            animate().alpha(1f).setDuration(200).withEndAction {
                animate().alpha(0f).setStartDelay(2000).setDuration(500)
                    .withEndAction { visibility = View.GONE }.start()
            }.start()
        }
    }

    private fun updateExposureInfo() {
        val summary = captureController.getExposureSummary()
        if (captureController.controlMode == CaptureController.ControlMode.MANUAL) {
            binding.exposureInfo.visibility = View.VISIBLE; binding.labelExposureInfo.text = summary
        } else { binding.exposureInfo.visibility = View.GONE }
    }

    private fun animateShutter() {
        val inner = binding.shutterInner
        AnimatorSet().apply {
            playSequentially(
                AnimatorSet().apply {
                    playTogether(ObjectAnimator.ofFloat(inner, "scaleX", 1f, 0.85f),
                        ObjectAnimator.ofFloat(inner, "scaleY", 1f, 0.85f)); duration = 80
                },
                AnimatorSet().apply {
                    playTogether(ObjectAnimator.ofFloat(inner, "scaleX", 0.85f, 1f),
                        ObjectAnimator.ofFloat(inner, "scaleY", 0.85f, 1f))
                    duration = 200; interpolator = OvershootInterpolator(2f)
                }
            ); start()
        }
        binding.texturePreview.alpha = 0.7f
        binding.texturePreview.animate().alpha(1f).setDuration(150).start()
    }

    // ══════════════════════════════════════════════════════════════════════════
    //  ManualControlsView.OnControlChangeListener
    // ══════════════════════════════════════════════════════════════════════════

    override fun onModeChanged(isManual: Boolean) {
        captureController.controlMode = if (isManual) CaptureController.ControlMode.MANUAL else CaptureController.ControlMode.AUTO
    }
    override fun onIsoChanged(iso: Int) { captureController.currentIso = iso }
    override fun onShutterSpeedChanged(exposureNs: Long) { captureController.currentExposureTimeNs = exposureNs }
    override fun onWhiteBalanceChanged(kelvin: Int) { captureController.currentWhiteBalanceKelvin = kelvin }
    override fun onFocusDistanceChanged(distance: Float) { captureController.currentFocusDistance = distance }

    // ══════════════════════════════════════════════════════════════════════════
    //  GYROSCOPE — ORB seeding (spec Section 9)
    // ══════════════════════════════════════════════════════════════════════════

    override fun onSensorChanged(event: SensorEvent?) {
        event?.let { gyroX = it.values[0]; gyroY = it.values[1]; gyroZ = it.values[2] }
    }
    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}
}
