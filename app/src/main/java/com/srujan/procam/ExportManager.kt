package com.srujan.procam

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.util.Log
import androidx.exifinterface.media.ExifInterface
import java.io.*
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.text.SimpleDateFormat
import java.util.*

/**
 * ExportManager: Tiered Smart Export System.
 *
 * From spec Section 11:
 * - Standard (JPEG): 97% quality, ~8MB
 * - Enhanced (Lossless WebP): ~15MB, 40% smaller than PNG
 * - Archive (TIFF): 16-bit uncompressed, ~75MB (hidden in settings)
 */
class ExportManager(private val context: Context) {

    companion object {
        private const val TAG = "ExportManager"
    }

    enum class ExportFormat {
        JPEG,           // Standard: 97% quality, ~8MB
        WEBP_LOSSLESS,  // Enhanced: lossless WebP, ~15MB
        TIFF            // Archive: 16-bit uncompressed, ~75MB
    }

    var defaultFormat: ExportFormat = ExportFormat.JPEG

    /**
     * Export a bitmap in the specified format. Returns the saved URI or null.
     */
    fun export(bitmap: Bitmap, format: ExportFormat = defaultFormat): String? {
        val timestamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val dateTimeExif = SimpleDateFormat("yyyy:MM:dd HH:mm:ss", Locale.US).format(Date())

        val result = when (format) {
            ExportFormat.JPEG -> exportJpeg(bitmap, timestamp)
            ExportFormat.WEBP_LOSSLESS -> exportWebP(bitmap, timestamp)
            ExportFormat.TIFF -> exportTiff(bitmap, timestamp)
        }

        // Privacy: strip ALL metadata, keep only date/time
        if (result != null && format != ExportFormat.TIFF) {
            try {
                val path = resolveFilePath(result)
                if (path != null) {
                    val exif = ExifInterface(path)
                    // Write date/time first
                    exif.setAttribute(ExifInterface.TAG_DATETIME, dateTimeExif)
                    exif.setAttribute(ExifInterface.TAG_DATETIME_ORIGINAL, dateTimeExif)
                    exif.setAttribute(ExifInterface.TAG_DATETIME_DIGITIZED, dateTimeExif)
                    exif.saveAttributes()
                    // Then strip everything else
                    stripAllExifExceptDateTime(path)
                }
            } catch (e: Exception) {
                Log.w(TAG, "EXIF strip skipped: ${e.message}")
            }
        }

        return result
    }

    /**
     * Resolve a content URI or file path to a filesystem path for EXIF editing.
     */
    private fun resolveFilePath(uriOrPath: String): String? {
        return if (uriOrPath.startsWith("content://")) {
            try {
                val uri = android.net.Uri.parse(uriOrPath)
                val pfd = context.contentResolver.openFileDescriptor(uri, "rw")
                // ExifInterface can work with FileDescriptor
                pfd?.close()
                // For content URIs on Q+, use the URI directly
                null // ExifInterface needs file path, skip for content URIs
            } catch (e: Exception) { null }
        } else {
            uriOrPath // Direct file path
        }
    }

    private fun exportJpeg(bitmap: Bitmap, timestamp: String): String? {
        val fileName = "ProCam_${timestamp}.jpg"
        return saveToMediaStore(bitmap, fileName, "image/jpeg") { outputStream ->
            bitmap.compress(Bitmap.CompressFormat.JPEG, 97, outputStream)
        }
    }

    private fun exportWebP(bitmap: Bitmap, timestamp: String): String? {
        val fileName = "ProCam_${timestamp}.webp"
        return saveToMediaStore(bitmap, fileName, "image/webp") { outputStream ->
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                bitmap.compress(Bitmap.CompressFormat.WEBP_LOSSLESS, 100, outputStream)
            } else {
                @Suppress("DEPRECATION")
                bitmap.compress(Bitmap.CompressFormat.WEBP, 100, outputStream)
            }
        }
    }

    /**
     * Export as uncompressed TIFF (16-bit per channel).
     * Writes a minimal TIFF header + raw pixel data.
     */
    private fun exportTiff(bitmap: Bitmap, timestamp: String): String? {
        val fileName = "ProCam_${timestamp}.tiff"
        return saveToMediaStore(bitmap, fileName, "image/tiff") { outputStream ->
            writeTiff(bitmap, outputStream)
        }
    }

    private fun writeTiff(bitmap: Bitmap, outputStream: OutputStream) {
        val w = bitmap.width
        val h = bitmap.height
        val bitsPerSample = 16
        val samplesPerPixel = 3
        val rowBytes = w * samplesPerPixel * 2 // 16-bit = 2 bytes per sample
        val imageDataSize = rowBytes * h
        val ifdOffset = 8 // Right after the header
        val ifdSize = 2 + 10 * 12 + 4 // count + entries + next IFD pointer
        val dataOffset = ifdOffset + ifdSize + 24 // extra space for value arrays

        val buffer = ByteBuffer.allocate(dataOffset + imageDataSize)
            .order(ByteOrder.LITTLE_ENDIAN)

        // TIFF Header
        buffer.put('I'.code.toByte()); buffer.put('I'.code.toByte()) // Little-endian
        buffer.putShort(42)
        buffer.putInt(ifdOffset)

        // IFD - 10 entries
        buffer.putShort(10)

        // Helper to write IFD entry
        fun writeEntry(tag: Short, type: Short, count: Int, value: Int) {
            buffer.putShort(tag)
            buffer.putShort(type)
            buffer.putInt(count)
            buffer.putInt(value)
        }

        writeEntry(256, 3, 1, w)                    // ImageWidth
        writeEntry(257, 3, 1, h)                    // ImageLength
        writeEntry(258, 3, 3, ifdOffset + ifdSize)  // BitsPerSample (offset to array)
        writeEntry(259, 3, 1, 1)                    // Compression: None
        writeEntry(262, 3, 1, 2)                    // PhotometricInterpretation: RGB
        writeEntry(273, 4, 1, dataOffset)           // StripOffsets
        writeEntry(277, 3, 1, samplesPerPixel)      // SamplesPerPixel
        writeEntry(278, 3, 1, h)                    // RowsPerStrip
        writeEntry(279, 4, 1, imageDataSize)        // StripByteCounts
        writeEntry(282, 5, 1, ifdOffset + ifdSize + 6) // XResolution (offset)

        buffer.putInt(0) // Next IFD: none

        // BitsPerSample array (3 x 16-bit values)
        buffer.putShort(bitsPerSample.toShort())
        buffer.putShort(bitsPerSample.toShort())
        buffer.putShort(bitsPerSample.toShort())

        // XResolution rational (72/1)
        buffer.putInt(72); buffer.putInt(1)
        // YResolution rational (72/1)
        buffer.putInt(72); buffer.putInt(1)

        // Pad to dataOffset
        while (buffer.position() < dataOffset) buffer.put(0)

        // Write pixel data (convert 8-bit ARGB to 16-bit RGB)
        val pixels = IntArray(w)
        for (y in 0 until h) {
            bitmap.getPixels(pixels, 0, w, 0, y, w, 1)
            for (x in 0 until w) {
                val px = pixels[x]
                val r = ((px shr 16) and 0xFF) * 257 // Scale 8-bit to 16-bit
                val g = ((px shr 8) and 0xFF) * 257
                val b = (px and 0xFF) * 257
                buffer.putShort(r.toShort())
                buffer.putShort(g.toShort())
                buffer.putShort(b.toShort())
            }
        }

        outputStream.write(buffer.array(), 0, buffer.position())
        Log.d(TAG, "TIFF exported: ${w}x${h}, ${buffer.position()} bytes")
    }

    @Suppress("UNUSED_PARAMETER")
    private fun saveToMediaStore(
        bitmap: Bitmap, fileName: String, mimeType: String,
        writer: (OutputStream) -> Unit
    ): String? {
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val values = ContentValues().apply {
                    put(MediaStore.Images.Media.DISPLAY_NAME, fileName)
                    put(MediaStore.Images.Media.MIME_TYPE, mimeType)
                    put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_DCIM + "/ProCam")
                    put(MediaStore.Images.Media.IS_PENDING, 1)
                }
                val uri = context.contentResolver.insert(
                    MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values
                ) ?: return null

                context.contentResolver.openOutputStream(uri)?.use { writer(it) }

                values.clear()
                values.put(MediaStore.Images.Media.IS_PENDING, 0)
                context.contentResolver.update(uri, values, null, null)

                Log.d(TAG, "Exported: $fileName ($mimeType)")
                uri.toString()
            } else {
                val dir = File(Environment.getExternalStoragePublicDirectory(
                    Environment.DIRECTORY_DCIM), "ProCam")
                if (!dir.exists()) dir.mkdirs()
                val file = File(dir, fileName)
                FileOutputStream(file).use { writer(it) }
                file.absolutePath
            }
        } catch (e: Exception) {
            Log.e(TAG, "Export failed: $fileName", e)
            null
        }
    }

    /**
     * Get estimated file size for the given format and resolution.
     */
    fun estimateFileSize(format: ExportFormat, width: Int, height: Int): Long {
        return when (format) {
            ExportFormat.JPEG -> (width.toLong() * height * 3 * 0.15).toLong() // ~8MB for 50MP
            ExportFormat.WEBP_LOSSLESS -> (width.toLong() * height * 3 * 0.30).toLong() // ~15MB
            ExportFormat.TIFF -> width.toLong() * height * 6 // 16-bit RGB = 6 bytes/px
        }
    }

    /**
     * Strip ALL EXIF metadata from a file, keeping ONLY date and time.
     *
     * Privacy requirement: exported images must contain only image data + date/time.
     * No GPS, camera model, software name, lens info, focal length, or any other
     * identifying information is stored.
     */
    fun stripAllExifExceptDateTime(filePath: String) {
        try {
            val exif = ExifInterface(filePath)

            // Save date/time before stripping
            val dateTime = exif.getAttribute(ExifInterface.TAG_DATETIME)
            val dateTimeOriginal = exif.getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL)
            val dateTimeDigitized = exif.getAttribute(ExifInterface.TAG_DATETIME_DIGITIZED)

            // Strip ALL metadata tags
            val tagsToStrip = listOf(
                // GPS
                ExifInterface.TAG_GPS_LATITUDE,
                ExifInterface.TAG_GPS_LATITUDE_REF,
                ExifInterface.TAG_GPS_LONGITUDE,
                ExifInterface.TAG_GPS_LONGITUDE_REF,
                ExifInterface.TAG_GPS_ALTITUDE,
                ExifInterface.TAG_GPS_ALTITUDE_REF,
                ExifInterface.TAG_GPS_DATESTAMP,
                ExifInterface.TAG_GPS_TIMESTAMP,
                ExifInterface.TAG_GPS_PROCESSING_METHOD,
                // Camera identification
                ExifInterface.TAG_MAKE,
                ExifInterface.TAG_MODEL,
                ExifInterface.TAG_SOFTWARE,
                ExifInterface.TAG_ARTIST,
                ExifInterface.TAG_COPYRIGHT,
                // Lens & exposure details
                ExifInterface.TAG_FOCAL_LENGTH,
                ExifInterface.TAG_FOCAL_LENGTH_IN_35MM_FILM,
                ExifInterface.TAG_F_NUMBER,
                ExifInterface.TAG_APERTURE_VALUE,
                ExifInterface.TAG_EXPOSURE_TIME,
                ExifInterface.TAG_ISO_SPEED_RATINGS,
                ExifInterface.TAG_SHUTTER_SPEED_VALUE,
                ExifInterface.TAG_FLASH,
                ExifInterface.TAG_WHITE_BALANCE,
                ExifInterface.TAG_METERING_MODE,
                ExifInterface.TAG_EXPOSURE_MODE,
                ExifInterface.TAG_EXPOSURE_PROGRAM,
                ExifInterface.TAG_SCENE_TYPE,
                ExifInterface.TAG_SENSING_METHOD,
                // Image metadata
                ExifInterface.TAG_IMAGE_UNIQUE_ID,
                ExifInterface.TAG_BODY_SERIAL_NUMBER,
                ExifInterface.TAG_LENS_MAKE,
                ExifInterface.TAG_LENS_MODEL,
                ExifInterface.TAG_LENS_SERIAL_NUMBER,
                ExifInterface.TAG_LENS_SPECIFICATION,
                ExifInterface.TAG_CAMERA_OWNER_NAME,
                ExifInterface.TAG_USER_COMMENT,
                ExifInterface.TAG_IMAGE_DESCRIPTION,
                ExifInterface.TAG_EXIF_VERSION,
                // Thumbnail
                ExifInterface.TAG_THUMBNAIL_IMAGE_LENGTH,
                ExifInterface.TAG_THUMBNAIL_IMAGE_WIDTH,
            )

            for (tag in tagsToStrip) {
                exif.setAttribute(tag, null)
            }

            // Restore ONLY date/time
            if (dateTime != null) exif.setAttribute(ExifInterface.TAG_DATETIME, dateTime)
            if (dateTimeOriginal != null) exif.setAttribute(ExifInterface.TAG_DATETIME_ORIGINAL, dateTimeOriginal)
            if (dateTimeDigitized != null) exif.setAttribute(ExifInterface.TAG_DATETIME_DIGITIZED, dateTimeDigitized)

            exif.saveAttributes()
            Log.d(TAG, "EXIF stripped (date/time only): $filePath")
        } catch (e: Exception) {
            Log.e(TAG, "Failed to strip EXIF", e)
        }
    }
}
