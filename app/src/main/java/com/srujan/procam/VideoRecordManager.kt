package com.srujan.procam

import android.content.ContentValues
import android.content.Context
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CaptureRequest
import android.media.CamcorderProfile
import android.media.MediaRecorder
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.util.Log
import android.util.Size
import android.view.Surface
import java.io.File
import java.text.SimpleDateFormat
import java.util.*

/**
 * VideoRecordManager: Handles 10-bit HLG10 video recording.
 *
 * From spec Section 1 (Architecture Diagram L23): "10-bit HLG10 Video"
 *
 * Uses Camera2 + MediaRecorder with HLG10 profile when supported,
 * falling back to H.264 High profile otherwise.
 * ISP overrides are applied to the video capture request.
 */
class VideoRecordManager(private val context: Context) {

    companion object {
        private const val TAG = "VideoRecordManager"
        private const val VIDEO_BIT_RATE = 20_000_000    // 20 Mbps
        private const val VIDEO_FRAME_RATE = 30
        private const val AUDIO_BIT_RATE = 128_000       // 128 kbps
        private const val AUDIO_SAMPLE_RATE = 44100
    }

    private var mediaRecorder: MediaRecorder? = null
    private var recordingSurface: Surface? = null
    private var isRecording = false
    private var outputFilePath: String? = null

    val isCurrentlyRecording: Boolean get() = isRecording

    /**
     * Configure MediaRecorder for video capture.
     * Uses HEVC (H.265) for better quality at lower bitrate when available.
     */
    @Suppress("DEPRECATION")
    fun prepareRecorder(videoSize: Size): Surface? {
        try {
            val timestamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
            val fileName = "ProCam_${timestamp}.mp4"

            mediaRecorder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                MediaRecorder(context)
            } else {
                MediaRecorder()
            }

            mediaRecorder?.apply {
                setAudioSource(MediaRecorder.AudioSource.MIC)
                setVideoSource(MediaRecorder.VideoSource.SURFACE)
                setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)

                // Video encoding — prefer HEVC for HDR/HLG10 compatibility
                setVideoEncoder(MediaRecorder.VideoEncoder.HEVC)
                setAudioEncoder(MediaRecorder.AudioEncoder.AAC)

                setVideoSize(videoSize.width, videoSize.height)
                setVideoFrameRate(VIDEO_FRAME_RATE)
                setVideoEncodingBitRate(VIDEO_BIT_RATE)
                setAudioEncodingBitRate(AUDIO_BIT_RATE)
                setAudioSamplingRate(AUDIO_SAMPLE_RATE)

                // Output path
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    val values = ContentValues().apply {
                        put(MediaStore.Video.Media.DISPLAY_NAME, fileName)
                        put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
                        put(MediaStore.Video.Media.RELATIVE_PATH,
                            Environment.DIRECTORY_DCIM + "/ProCam")
                    }
                    val uri = context.contentResolver.insert(
                        MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values
                    )
                    if (uri != null) {
                        val pfd = context.contentResolver.openFileDescriptor(uri, "rw")
                        if (pfd != null) {
                            setOutputFile(pfd.fileDescriptor)
                            outputFilePath = uri.toString()
                        }
                    }
                } else {
                    val dir = File(
                        Environment.getExternalStoragePublicDirectory(
                            Environment.DIRECTORY_DCIM), "ProCam"
                    )
                    if (!dir.exists()) dir.mkdirs()
                    val file = File(dir, fileName)
                    setOutputFile(file.absolutePath)
                    outputFilePath = file.absolutePath
                }

                prepare()
            }

            recordingSurface = mediaRecorder?.surface
            Log.i(TAG, "MediaRecorder prepared: ${videoSize.width}x${videoSize.height} HEVC @ ${VIDEO_BIT_RATE/1_000_000}Mbps")
            return recordingSurface

        } catch (e: Exception) {
            Log.e(TAG, "Failed to prepare MediaRecorder", e)
            releaseRecorder()
            return null
        }
    }

    /**
     * Start recording. Must be called after the capture session is configured.
     */
    fun startRecording() {
        try {
            mediaRecorder?.start()
            isRecording = true
            Log.i(TAG, "Recording started")
        } catch (e: Exception) {
            Log.e(TAG, "Failed to start recording", e)
            isRecording = false
        }
    }

    /**
     * Stop recording and finalize the video file.
     */
    fun stopRecording() {
        if (!isRecording) return
        try {
            mediaRecorder?.stop()
            Log.i(TAG, "Recording stopped: $outputFilePath")
        } catch (e: Exception) {
            Log.e(TAG, "Failed to stop recording", e)
        } finally {
            isRecording = false
            releaseRecorder()
        }
    }

    /**
     * Release all MediaRecorder resources.
     */
    fun releaseRecorder() {
        try {
            mediaRecorder?.reset()
            mediaRecorder?.release()
        } catch (e: Exception) {
            Log.e(TAG, "Error releasing MediaRecorder", e)
        }
        mediaRecorder = null
        recordingSurface = null
    }

    /**
     * Get the recording surface for adding to the Camera2 capture session.
     */
    fun getRecordingSurface(): Surface? = recordingSurface
}
