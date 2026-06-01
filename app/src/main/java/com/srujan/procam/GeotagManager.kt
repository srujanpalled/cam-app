package com.srujan.procam

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.util.Log
import androidx.core.content.ContextCompat
import androidx.exifinterface.media.ExifInterface
import com.google.android.gms.location.FusedLocationProviderClient
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import com.google.android.gms.tasks.CancellationTokenSource

/**
 * GeotagManager: GPS EXIF injection with Privacy Guard.
 *
 * From spec Section 12: GPS Geotagging & Privacy Guard.
 * Uses Google Play Services FusedLocationProvider for GPS data.
 * Injects lat/lon/altitude into EXIF headers.
 * Privacy toggle allows stripping all GPS metadata before export/share.
 */
class GeotagManager(private val context: Context) {

    companion object {
        private const val TAG = "GeotagManager"
    }

    private val fusedLocationClient: FusedLocationProviderClient =
        LocationServices.getFusedLocationProviderClient(context)

    var isGeotagEnabled: Boolean = true
    var lastLocation: Location? = null
        private set

    /**
     * Request current GPS location (non-blocking).
     * Call before/after capturing a photo.
     */
    fun requestLocation(callback: ((Location?) -> Unit)? = null) {
        if (!isGeotagEnabled) {
            callback?.invoke(null)
            return
        }

        if (ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION)
            != PackageManager.PERMISSION_GRANTED) {
            Log.w(TAG, "Location permission not granted")
            callback?.invoke(null)
            return
        }

        val cts = CancellationTokenSource()

        fusedLocationClient.getCurrentLocation(
            Priority.PRIORITY_HIGH_ACCURACY,
            cts.token
        ).addOnSuccessListener { location ->
            lastLocation = location
            if (location != null) {
                Log.d(TAG, "Location: ${location.latitude}, ${location.longitude}, alt=${location.altitude}")
            }
            callback?.invoke(location)
        }.addOnFailureListener { e ->
            Log.e(TAG, "Location request failed", e)
            callback?.invoke(null)
        }
    }

    /**
     * Inject GPS data into a JPEG/WebP file's EXIF header.
     */
    fun writeGeotagToExif(filePath: String, location: Location? = lastLocation) {
        if (!isGeotagEnabled || location == null) return

        try {
            val exif = ExifInterface(filePath)

            // Latitude
            val lat = location.latitude
            val latRef = if (lat >= 0) "N" else "S"
            exif.setAttribute(ExifInterface.TAG_GPS_LATITUDE, decimalToDMS(Math.abs(lat)))
            exif.setAttribute(ExifInterface.TAG_GPS_LATITUDE_REF, latRef)

            // Longitude
            val lon = location.longitude
            val lonRef = if (lon >= 0) "E" else "W"
            exif.setAttribute(ExifInterface.TAG_GPS_LONGITUDE, decimalToDMS(Math.abs(lon)))
            exif.setAttribute(ExifInterface.TAG_GPS_LONGITUDE_REF, lonRef)

            // Altitude
            if (location.hasAltitude()) {
                val alt = location.altitude
                val altRef = if (alt >= 0) "0" else "1"
                exif.setAttribute(ExifInterface.TAG_GPS_ALTITUDE,
                    "${Math.abs(alt).toLong()}/1")
                exif.setAttribute(ExifInterface.TAG_GPS_ALTITUDE_REF, altRef)
            }

            // Timestamp
            val dateFormat = java.text.SimpleDateFormat("yyyy:MM:dd", java.util.Locale.US)
            val timeFormat = java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.US)
            val date = java.util.Date(location.time)
            exif.setAttribute(ExifInterface.TAG_GPS_DATESTAMP, dateFormat.format(date))
            exif.setAttribute(ExifInterface.TAG_GPS_TIMESTAMP,
                timeFormat.format(date).split(":").joinToString("/1,") + "/1")

            exif.saveAttributes()
            Log.d(TAG, "Geotag written to $filePath")
        } catch (e: Exception) {
            Log.e(TAG, "Failed to write geotag", e)
        }
    }

    /**
     * Strip all GPS metadata from a file (Privacy Guard).
     */
    fun stripGeotagFromExif(filePath: String) {
        try {
            val exif = ExifInterface(filePath)
            exif.setAttribute(ExifInterface.TAG_GPS_LATITUDE, null)
            exif.setAttribute(ExifInterface.TAG_GPS_LATITUDE_REF, null)
            exif.setAttribute(ExifInterface.TAG_GPS_LONGITUDE, null)
            exif.setAttribute(ExifInterface.TAG_GPS_LONGITUDE_REF, null)
            exif.setAttribute(ExifInterface.TAG_GPS_ALTITUDE, null)
            exif.setAttribute(ExifInterface.TAG_GPS_ALTITUDE_REF, null)
            exif.setAttribute(ExifInterface.TAG_GPS_DATESTAMP, null)
            exif.setAttribute(ExifInterface.TAG_GPS_TIMESTAMP, null)
            exif.saveAttributes()
            Log.d(TAG, "GPS metadata stripped from $filePath")
        } catch (e: Exception) {
            Log.e(TAG, "Failed to strip geotag", e)
        }
    }

    /**
     * Convert decimal degrees to DMS (degrees/minutes/seconds) rational format.
     */
    private fun decimalToDMS(decimal: Double): String {
        val degrees = decimal.toInt()
        val minutesDecimal = (decimal - degrees) * 60
        val minutes = minutesDecimal.toInt()
        val seconds = ((minutesDecimal - minutes) * 60 * 10000).toInt()
        return "$degrees/1,$minutes/1,$seconds/10000"
    }
}
