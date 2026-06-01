package com.srujan.procam

import android.os.Environment
import android.os.StatFs
import android.util.Log

/**
 * StorageCalculator: Active storage monitoring with shot estimates per export tier.
 * From spec Section 11: Storage Calculator Warning.
 *
 * Warning thresholds: Yellow at 1GB, Red at 500MB remaining.
 */
class StorageCalculator {

    companion object {
        private const val TAG = "StorageCalculator"
        const val WARNING_THRESHOLD_BYTES = 1_073_741_824L   // 1 GB
        const val CRITICAL_THRESHOLD_BYTES = 524_288_000L     // 500 MB
    }

    enum class StorageLevel { NORMAL, WARNING, CRITICAL }

    data class StorageInfo(
        val availableBytes: Long,
        val totalBytes: Long,
        val level: StorageLevel,
        val estimatedShotsJpeg: Int,
        val estimatedShotsWebP: Int,
        val estimatedShotsTiff: Int
    )

    // Average file sizes from spec Section 11
    private val avgJpegSize = 8_000_000L    // ~8 MB
    private val avgWebPSize = 15_000_000L   // ~15 MB
    private val avgTiffSize = 75_000_000L   // ~75 MB

    /**
     * Query current storage status and calculate remaining shot estimates.
     */
    fun getStorageInfo(): StorageInfo {
        val stat = StatFs(Environment.getDataDirectory().path)
        val available = stat.availableBlocksLong * stat.blockSizeLong
        val total = stat.blockCountLong * stat.blockSizeLong

        val level = when {
            available < CRITICAL_THRESHOLD_BYTES -> StorageLevel.CRITICAL
            available < WARNING_THRESHOLD_BYTES -> StorageLevel.WARNING
            else -> StorageLevel.NORMAL
        }

        return StorageInfo(
            availableBytes = available,
            totalBytes = total,
            level = level,
            estimatedShotsJpeg = (available / avgJpegSize).toInt(),
            estimatedShotsWebP = (available / avgWebPSize).toInt(),
            estimatedShotsTiff = (available / avgTiffSize).toInt()
        )
    }

    /**
     * Format storage size for display.
     */
    fun formatSize(bytes: Long): String {
        return when {
            bytes >= 1_073_741_824 -> "%.1f GB".format(bytes / 1_073_741_824.0)
            bytes >= 1_048_576 -> "%.0f MB".format(bytes / 1_048_576.0)
            else -> "%.0f KB".format(bytes / 1024.0)
        }
    }
}
