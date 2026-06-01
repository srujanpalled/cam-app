package com.srujan.procam

import android.app.*
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.util.Log
import androidx.core.app.NotificationCompat
import kotlinx.coroutines.*

/**
 * IntervalometerService: Foreground service for automated timelapse capture.
 *
 * From spec Section 6: Intervalometer & Automated Timelapse.
 * Runs as a foreground service to prevent the OS from killing the process
 * while the screen is off. Triggers captures at user-defined intervals.
 */
class IntervalometerService : Service() {

    companion object {
        private const val TAG = "Intervalometer"
        const val CHANNEL_ID = "procam_intervalometer"
        const val NOTIFICATION_ID = 1001

        const val EXTRA_INTERVAL_MS = "interval_ms"
        const val EXTRA_DURATION_MS = "duration_ms"
        const val EXTRA_TOTAL_FRAMES = "total_frames"

        const val ACTION_START = "com.srujan.procam.INTERVALOMETER_START"
        const val ACTION_STOP = "com.srujan.procam.INTERVALOMETER_STOP"

        var isRunning = false
            private set

        var capturedFrames = 0
            private set

        var onFrameCaptured: ((frameNumber: Int, totalFrames: Int) -> Unit)? = null
        var onCaptureTrigger: (() -> Unit)? = null
        var onCompleted: (() -> Unit)? = null
    }

    private var intervalMs = 5000L // Default: 5 seconds
    private var totalFrames = 720  // Default: 1 hour at 5s intervals
    private var job: Job? = null
    private var wakeLock: PowerManager.WakeLock? = null

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> {
                intervalMs = intent.getLongExtra(EXTRA_INTERVAL_MS, 5000L)
                val durationMs = intent.getLongExtra(EXTRA_DURATION_MS, 3_600_000L)
                totalFrames = intent.getIntExtra(EXTRA_TOTAL_FRAMES,
                    (durationMs / intervalMs).toInt())

                startForeground(NOTIFICATION_ID, buildNotification("Starting timelapse..."))
                acquireWakeLock()
                startIntervalometer()
            }
            ACTION_STOP -> {
                stopIntervalometer()
                stopSelf()
            }
        }
        return START_NOT_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        stopIntervalometer()
        releaseWakeLock()
        super.onDestroy()
    }

    private fun startIntervalometer() {
        if (isRunning) return
        isRunning = true
        capturedFrames = 0

        Log.i(TAG, "Intervalometer started: ${intervalMs}ms interval, $totalFrames total frames")

        job = CoroutineScope(Dispatchers.Default).launch {
            for (frame in 1..totalFrames) {
                if (!isActive) break

                capturedFrames = frame
                Log.d(TAG, "Capture $frame/$totalFrames")

                // Trigger capture via callback
                withContext(Dispatchers.Main) {
                    onCaptureTrigger?.invoke()
                    onFrameCaptured?.invoke(frame, totalFrames)
                    updateNotification("Timelapse: $frame/$totalFrames frames")
                }

                if (frame < totalFrames) {
                    delay(intervalMs)
                }
            }

            withContext(Dispatchers.Main) {
                Log.i(TAG, "Intervalometer completed: $capturedFrames frames")
                onCompleted?.invoke()
                stopSelf()
            }
        }
    }

    private fun stopIntervalometer() {
        job?.cancel()
        job = null
        isRunning = false
        Log.i(TAG, "Intervalometer stopped after $capturedFrames frames")
    }

    private fun acquireWakeLock() {
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        wakeLock = pm.newWakeLock(
            PowerManager.PARTIAL_WAKE_LOCK,
            "ProCam:IntervalometerWakeLock"
        ).apply { acquire(4 * 60 * 60 * 1000L) } // Max 4 hours
    }

    private fun releaseWakeLock() {
        wakeLock?.let { if (it.isHeld) it.release() }
        wakeLock = null
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID, "Intervalometer",
                NotificationManager.IMPORTANCE_LOW
            ).apply { description = "Timelapse capture progress" }
            (getSystemService(NOTIFICATION_SERVICE) as NotificationManager)
                .createNotificationChannel(channel)
        }
    }

    private fun buildNotification(text: String): Notification {
        val stopIntent = Intent(this, IntervalometerService::class.java).apply {
            action = ACTION_STOP
        }
        val stopPending = PendingIntent.getService(
            this, 0, stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("ProCam Timelapse")
            .setContentText(text)
            .setSmallIcon(android.R.drawable.ic_menu_camera)
            .setOngoing(true)
            .addAction(android.R.drawable.ic_media_pause, "Stop", stopPending)
            .build()
    }

    private fun updateNotification(text: String) {
        (getSystemService(NOTIFICATION_SERVICE) as NotificationManager)
            .notify(NOTIFICATION_ID, buildNotification(text))
    }
}
