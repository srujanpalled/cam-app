package com.srujan.procam

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.ImageFormat
import android.graphics.SurfaceTexture
import android.hardware.camera2.*
import android.hardware.camera2.params.OutputConfiguration
import android.hardware.camera2.params.SessionConfiguration
import android.media.ImageReader
import android.os.Handler
import android.os.HandlerThread
import android.util.Log
import android.util.Range
import android.util.Size
import android.view.Surface
import com.srujan.procam.util.Constants
import java.util.concurrent.Executor
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit

/**
 * CameraEngine: Core Camera2 lifecycle manager for ProCam.
 *
 * Responsibilities:
 * - Enumerate all back-facing cameras (primary 50MP + ultrawide 8MP)
 * - Query hardware support level, sensor characteristics, ISO/exposure ranges
 * - Open camera device with proper state callbacks
 * - Create capture sessions with preview + still capture surfaces
 * - Handle camera errors, disconnections, and lifecycle cleanup
 *
 * From spec Section 1: The M35 Camera2 API is capped at LIMITED hardware level.
 */
class CameraEngine(private val context: Context) {

    companion object {
        private const val TAG = "CameraEngine"
        private const val CAMERA_OPEN_TIMEOUT_MS = 2500L
    }

    // ── System camera manager ───────────────────────────────────────────────
    private val cameraManager: CameraManager =
        context.getSystemService(Context.CAMERA_SERVICE) as CameraManager

    // ── Camera state ────────────────────────────────────────────────────────
    private var cameraDevice: CameraDevice? = null
    private var captureSession: CameraCaptureSession? = null
    private var previewRequestBuilder: CaptureRequest.Builder? = null

    // ── Still capture ImageReader (JPEG for Phase 1) ────────────────────────
    var imageReader: ImageReader? = null
        private set

    // ── Background thread for camera operations ─────────────────────────────
    private var backgroundThread: HandlerThread? = null
    private var backgroundHandler: Handler? = null

    // ── Semaphore to prevent the app from exiting before closing camera ─────
    private val cameraOpenCloseLock = Semaphore(1)

    // ── Discovered cameras ──────────────────────────────────────────────────
    data class CameraInfo(
        val cameraId: String,
        val label: String,
        val megapixels: Int,
        val isoRange: Range<Int>,
        val exposureRange: Range<Long>,
        val maxFocusDistance: Float,
        val focalLengths: FloatArray,
        val hardwareLevel: Int,
        val hardwareLevelName: String,
        val maxResolution: Size,
        val hasOIS: Boolean
    )

    var primaryCamera: CameraInfo? = null
        private set
    var ultrawideCamera: CameraInfo? = null
        private set
    var activeCameraInfo: CameraInfo? = null
        private set

    // ── Callbacks ───────────────────────────────────────────────────────────
    var onCameraOpened: ((CameraInfo) -> Unit)? = null
    var onCameraError: ((String) -> Unit)? = null
    var onCameraDisconnected: (() -> Unit)? = null

    // ══════════════════════════════════════════════════════════════════════════
    //  INITIALIZATION & ENUMERATION
    // ══════════════════════════════════════════════════════════════════════════

    /**
     * Enumerate all back-facing cameras and identify the primary (highest resolution)
     * and ultrawide (widest FOV / shortest focal length) sensors.
     */
    fun enumerateCameras() {
        val backCameras = mutableListOf<CameraInfo>()

        for (id in cameraManager.cameraIdList) {
            val characteristics = cameraManager.getCameraCharacteristics(id)
            val facing = characteristics.get(CameraCharacteristics.LENS_FACING)

            // Only interested in back-facing cameras
            if (facing != CameraCharacteristics.LENS_FACING_BACK) continue

            val configs = characteristics.get(
                CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP
            ) ?: continue

            // Get max JPEG output size
            val jpegSizes = configs.getOutputSizes(ImageFormat.JPEG)
            val maxSize = jpegSizes?.maxByOrNull { it.width * it.height }
                ?: Size(4000, 3000)
            val megapixels = (maxSize.width.toLong() * maxSize.height.toLong() / 1_000_000).toInt()

            // Sensor capabilities
            val isoRange = characteristics.get(
                CameraCharacteristics.SENSOR_INFO_SENSITIVITY_RANGE
            ) ?: Range(Constants.ISO_MIN, Constants.ISO_MAX)

            val exposureRange = characteristics.get(
                CameraCharacteristics.SENSOR_INFO_EXPOSURE_TIME_RANGE
            ) ?: Range(Constants.EXPOSURE_MIN_NS, Constants.EXPOSURE_MAX_NS)

            val maxFocusDistance = characteristics.get(
                CameraCharacteristics.LENS_INFO_MINIMUM_FOCUS_DISTANCE
            ) ?: 0f

            val focalLengths = characteristics.get(
                CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS
            ) ?: floatArrayOf(4.0f)

            val hwLevel = characteristics.get(
                CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL
            ) ?: CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_LEGACY

            val hasOIS = characteristics.get(
                CameraCharacteristics.LENS_INFO_AVAILABLE_OPTICAL_STABILIZATION
            )?.contains(CameraMetadata.LENS_OPTICAL_STABILIZATION_MODE_ON) ?: false

            val info = CameraInfo(
                cameraId = id,
                label = if (megapixels >= 40) "Main" else if (focalLengths[0] < 3f) "Ultra Wide" else "Camera $id",
                megapixels = megapixels,
                isoRange = isoRange,
                exposureRange = exposureRange,
                maxFocusDistance = maxFocusDistance,
                focalLengths = focalLengths,
                hardwareLevel = hwLevel,
                hardwareLevelName = Constants.HW_LEVEL_NAMES[hwLevel] ?: "UNKNOWN",
                maxResolution = maxSize,
                hasOIS = hasOIS
            )

            backCameras.add(info)
            Log.d(TAG, "Found camera: $id → ${info.label} (${megapixels}MP, " +
                    "ISO ${isoRange.lower}–${isoRange.upper}, " +
                    "focal ${focalLengths.contentToString()}, " +
                    "HW=${info.hardwareLevelName}, OIS=$hasOIS)")
        }

        // Identify primary (highest MP) and ultrawide (shortest focal length, lower MP)
        primaryCamera = backCameras.maxByOrNull { it.megapixels }
        ultrawideCamera = backCameras
            .filter { it != primaryCamera }
            .minByOrNull { it.focalLengths.firstOrNull() ?: Float.MAX_VALUE }

        activeCameraInfo = primaryCamera

        Log.i(TAG, "Primary: ${primaryCamera?.cameraId} (${primaryCamera?.megapixels}MP)")
        Log.i(TAG, "Ultrawide: ${ultrawideCamera?.cameraId} (${ultrawideCamera?.megapixels}MP)")
    }

    // ══════════════════════════════════════════════════════════════════════════
    //  CAMERA LIFECYCLE
    // ══════════════════════════════════════════════════════════════════════════

    /**
     * Start the background thread for camera operations.
     */
    fun startBackgroundThread() {
        backgroundThread = HandlerThread("ProCam-CameraThread").also { it.start() }
        backgroundHandler = Handler(backgroundThread!!.looper)
    }

    /**
     * Stop the background thread.
     */
    fun stopBackgroundThread() {
        backgroundThread?.quitSafely()
        try {
            backgroundThread?.join()
            backgroundThread = null
            backgroundHandler = null
        } catch (e: InterruptedException) {
            Log.e(TAG, "Background thread join interrupted", e)
        }
    }

    /**
     * Open the currently active camera and start preview on the provided SurfaceTexture.
     * Sets up both preview surface and still capture ImageReader.
     */
    @SuppressLint("MissingPermission")
    fun openCamera(surfaceTexture: SurfaceTexture, previewSize: Size) {
        val cameraInfo = activeCameraInfo ?: run {
            onCameraError?.invoke("No camera available")
            return
        }

        try {
            if (!cameraOpenCloseLock.tryAcquire(CAMERA_OPEN_TIMEOUT_MS, TimeUnit.MILLISECONDS)) {
                throw RuntimeException("Timed out waiting to lock camera opening")
            }

            // Configure preview size on the SurfaceTexture
            surfaceTexture.setDefaultBufferSize(previewSize.width, previewSize.height)

            // Create ImageReader for still capture (JPEG for Phase 1)
            imageReader = ImageReader.newInstance(
                cameraInfo.maxResolution.width,
                cameraInfo.maxResolution.height,
                ImageFormat.JPEG,
                2 // max images
            )

            cameraManager.openCamera(cameraInfo.cameraId, stateCallback, backgroundHandler)

        } catch (e: CameraAccessException) {
            Log.e(TAG, "Camera access exception", e)
            onCameraError?.invoke("Cannot access camera: ${e.message}")
            cameraOpenCloseLock.release()
        } catch (e: SecurityException) {
            Log.e(TAG, "Camera permission denied", e)
            onCameraError?.invoke("Camera permission denied")
            cameraOpenCloseLock.release()
        }
    }

    /**
     * Close the active camera and release all resources.
     */
    fun closeCamera() {
        try {
            cameraOpenCloseLock.acquire()
            captureSession?.close()
            captureSession = null
            cameraDevice?.close()
            cameraDevice = null
            imageReader?.close()
            imageReader = null
        } catch (e: InterruptedException) {
            Log.e(TAG, "Interrupted while closing camera", e)
        } finally {
            cameraOpenCloseLock.release()
        }
    }

    /**
     * Switch between primary and ultrawide cameras.
     * Returns the new active camera info, or null if only one camera is available.
     */
    fun switchCamera(): CameraInfo? {
        activeCameraInfo = if (activeCameraInfo == primaryCamera && ultrawideCamera != null) {
            ultrawideCamera
        } else {
            primaryCamera
        }
        return activeCameraInfo
    }

    // ══════════════════════════════════════════════════════════════════════════
    //  CAPTURE SESSION
    // ══════════════════════════════════════════════════════════════════════════

    /**
     * Create a capture session targeting the preview surface and still capture ImageReader.
     * Once the session is configured, starts the repeating preview request.
     */
    fun createCaptureSession(
        previewSurface: Surface,
        captureController: CaptureController
    ) {
        val device = cameraDevice ?: return
        val reader = imageReader ?: return

        try {
            val surfaces = listOf(previewSurface, reader.surface)

            @Suppress("DEPRECATION")
            device.createCaptureSession(
                surfaces,
                object : CameraCaptureSession.StateCallback() {
                    override fun onConfigured(session: CameraCaptureSession) {
                        if (cameraDevice == null) return

                        captureSession = session
                        previewRequestBuilder = device.createCaptureRequest(
                            CameraDevice.TEMPLATE_PREVIEW
                        ).apply {
                            addTarget(previewSurface)
                            // Apply ISP overrides from spec Section 5
                            captureController.applyIspOverrides(this)
                            // Apply current control settings
                            captureController.applyToRequest(this)
                        }

                        try {
                            session.setRepeatingRequest(
                                previewRequestBuilder!!.build(),
                                captureCallback,
                                backgroundHandler
                            )
                        } catch (e: CameraAccessException) {
                            Log.e(TAG, "Failed to start preview", e)
                            onCameraError?.invoke("Failed to start preview")
                        }
                    }

                    override fun onConfigureFailed(session: CameraCaptureSession) {
                        Log.e(TAG, "Capture session configuration failed")
                        onCameraError?.invoke("Camera session configuration failed")
                    }
                },
                backgroundHandler
            )
        } catch (e: CameraAccessException) {
            Log.e(TAG, "Failed to create capture session", e)
            onCameraError?.invoke("Failed to create capture session")
        }
    }

    /**
     * Create a video recording session targeting preview + MediaRecorder surfaces.
     * From spec Section 1 (L23): "10-bit HLG10 Video" capture path.
     * ISP overrides are applied to the repeating request for consistent look.
     */
    fun createVideoSession(
        previewSurface: Surface,
        recordingSurface: Surface,
        captureController: CaptureController
    ) {
        val device = cameraDevice ?: return

        try {
            val surfaces = listOf(previewSurface, recordingSurface)

            @Suppress("DEPRECATION")
            device.createCaptureSession(
                surfaces,
                object : CameraCaptureSession.StateCallback() {
                    override fun onConfigured(session: CameraCaptureSession) {
                        if (cameraDevice == null) return

                        captureSession = session
                        previewRequestBuilder = device.createCaptureRequest(
                            CameraDevice.TEMPLATE_RECORD
                        ).apply {
                            addTarget(previewSurface)
                            addTarget(recordingSurface)
                            // Apply ISP overrides for video (spec Section 5)
                            captureController.applyIspOverrides(this)
                            captureController.applyToRequest(this)
                        }

                        try {
                            session.setRepeatingRequest(
                                previewRequestBuilder!!.build(),
                                captureCallback,
                                backgroundHandler
                            )
                            Log.i(TAG, "Video session started")
                        } catch (e: CameraAccessException) {
                            Log.e(TAG, "Failed to start video preview", e)
                            onCameraError?.invoke("Failed to start video preview")
                        }
                    }

                    override fun onConfigureFailed(session: CameraCaptureSession) {
                        Log.e(TAG, "Video session configuration failed")
                        onCameraError?.invoke("Video session configuration failed")
                    }
                },
                backgroundHandler
            )
        } catch (e: CameraAccessException) {
            Log.e(TAG, "Failed to create video session", e)
            onCameraError?.invoke("Failed to create video session")
        }
    }

    /**
     * Update the repeating preview request with new capture parameters.
     * Called when manual controls change (ISO, shutter, WB, focus).
     */
    fun updatePreviewRequest(captureController: CaptureController) {
        val session = captureSession ?: return
        val builder = previewRequestBuilder ?: return

        captureController.applyIspOverrides(builder)
        captureController.applyToRequest(builder)

        try {
            session.setRepeatingRequest(builder.build(), captureCallback, backgroundHandler)
        } catch (e: CameraAccessException) {
            Log.e(TAG, "Failed to update preview", e)
        }
    }

    /**
     * Capture a still photo. Uses the still capture template with current manual settings.
     */
    fun captureStillPhoto(
        captureController: CaptureController,
        onCaptureComplete: () -> Unit
    ) {
        val device = cameraDevice ?: return
        val session = captureSession ?: return
        val reader = imageReader ?: return

        try {
            val captureBuilder = device.createCaptureRequest(
                CameraDevice.TEMPLATE_STILL_CAPTURE
            ).apply {
                addTarget(reader.surface)
                // Apply same ISP overrides and manual controls as preview
                captureController.applyIspOverrides(this)
                captureController.applyToRequest(this)
                // JPEG quality from spec
                set(CaptureRequest.JPEG_QUALITY, Constants.JPEG_QUALITY.toByte())
            }

            // Stop repeating preview during capture
            session.stopRepeating()

            session.capture(
                captureBuilder.build(),
                object : CameraCaptureSession.CaptureCallback() {
                    override fun onCaptureCompleted(
                        session: CameraCaptureSession,
                        request: CaptureRequest,
                        result: TotalCaptureResult
                    ) {
                        Log.d(TAG, "Still capture completed")
                        onCaptureComplete()

                        // Resume preview
                        try {
                            previewRequestBuilder?.let {
                                session.setRepeatingRequest(
                                    it.build(), this@CameraEngine.captureCallback, backgroundHandler
                                )
                            }
                        } catch (e: CameraAccessException) {
                            Log.e(TAG, "Failed to resume preview after capture", e)
                        }
                    }

                    override fun onCaptureFailed(
                        session: CameraCaptureSession,
                        request: CaptureRequest,
                        failure: CaptureFailure
                    ) {
                        Log.e(TAG, "Still capture failed: ${failure.reason}")
                        onCaptureComplete()
                    }
                },
                backgroundHandler
            )
        } catch (e: CameraAccessException) {
            Log.e(TAG, "Failed to capture still photo", e)
        }
    }

    // ══════════════════════════════════════════════════════════════════════════
    //  OPTIMAL SIZE SELECTION
    // ══════════════════════════════════════════════════════════════════════════

    /**
     * Choose the optimal preview size from available output sizes.
     * Prefers 16:9 aspect ratio to fill modern phone screens.
     */
    @Suppress("UNUSED_PARAMETER")
    fun getOptimalPreviewSize(targetWidth: Int, targetHeight: Int): Size {
        val cameraInfo = activeCameraInfo ?: return Size(1920, 1080)
        val characteristics = cameraManager.getCameraCharacteristics(cameraInfo.cameraId)
        val map = characteristics.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
            ?: return Size(1920, 1080)

        val outputSizes = map.getOutputSizes(SurfaceTexture::class.java)

        // Target 16:9 aspect ratio
        val targetRatio = 16.0 / 9.0
        val tolerance = 0.1

        // Filter sizes matching aspect ratio and not exceeding 1920x1080 (for smooth preview)
        val candidates = outputSizes.filter { size ->
            val ratio = size.width.toDouble() / size.height.toDouble()
            kotlin.math.abs(ratio - targetRatio) < tolerance &&
                    size.width <= 1920 && size.height <= 1080
        }

        // Pick largest matching candidate, or fallback to 1920x1080
        return candidates.maxByOrNull { it.width * it.height }
            ?: outputSizes.firstOrNull { it.width == 1920 && it.height == 1080 }
            ?: outputSizes.first()
    }

    // ══════════════════════════════════════════════════════════════════════════
    //  CALLBACKS
    // ══════════════════════════════════════════════════════════════════════════

    private val stateCallback = object : CameraDevice.StateCallback() {
        override fun onOpened(camera: CameraDevice) {
            cameraOpenCloseLock.release()
            cameraDevice = camera
            Log.i(TAG, "Camera opened: ${camera.id}")
            activeCameraInfo?.let { onCameraOpened?.invoke(it) }
        }

        override fun onDisconnected(camera: CameraDevice) {
            cameraOpenCloseLock.release()
            camera.close()
            cameraDevice = null
            Log.w(TAG, "Camera disconnected: ${camera.id}")
            onCameraDisconnected?.invoke()
        }

        override fun onError(camera: CameraDevice, error: Int) {
            cameraOpenCloseLock.release()
            camera.close()
            cameraDevice = null
            val errorMsg = when (error) {
                ERROR_CAMERA_IN_USE -> "Camera is in use"
                ERROR_MAX_CAMERAS_IN_USE -> "Too many cameras open"
                ERROR_CAMERA_DISABLED -> "Camera disabled"
                ERROR_CAMERA_DEVICE -> "Camera device error"
                ERROR_CAMERA_SERVICE -> "Camera service error"
                else -> "Unknown error ($error)"
            }
            Log.e(TAG, "Camera error: $errorMsg")
            onCameraError?.invoke(errorMsg)
        }
    }

    private val captureCallback = object : CameraCaptureSession.CaptureCallback() {
        override fun onCaptureCompleted(
            session: CameraCaptureSession,
            request: CaptureRequest,
            result: TotalCaptureResult
        ) {
            // Preview frame captured — can be used for exposure metering feedback in the future
        }
    }
}
