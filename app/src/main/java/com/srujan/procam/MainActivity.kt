package com.srujan.procam

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.srujan.procam.ui.CameraFragment

/**
 * Single-activity entry point for ProCam.
 * Handles runtime permissions (CAMERA required, LOCATION optional) and hosts CameraFragment.
 * Uses edge-to-edge immersive mode for maximum viewfinder real estate.
 */
class MainActivity : AppCompatActivity() {

    companion object {
        private val REQUIRED_PERMISSIONS = arrayOf(Manifest.permission.CAMERA)
        private val OPTIONAL_PERMISSIONS = arrayOf(
            Manifest.permission.ACCESS_FINE_LOCATION,
            Manifest.permission.ACCESS_COARSE_LOCATION
        )
    }

    // Permission launcher for camera (required)
    private val cameraPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { permissions ->
        val cameraGranted = permissions[Manifest.permission.CAMERA] == true
        if (cameraGranted) {
            // Camera granted — now request optional location
            requestOptionalPermissions()
            loadCameraFragment()
        } else {
            // Camera denied — check if we should show rationale
            if (shouldShowRequestPermissionRationale(Manifest.permission.CAMERA)) {
                showPermissionRationale()
            } else {
                // Permanently denied — direct to settings
                showSettingsDialog()
            }
        }
    }

    // Permission launcher for location (optional — for GPS geotagging)
    private val locationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { /* Location is optional, we don't block on denial */ }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // Edge-to-edge immersive display
        WindowCompat.setDecorFitsSystemWindows(window, false)
        val controller = WindowInsetsControllerCompat(window, window.decorView)
        controller.hide(WindowInsetsCompat.Type.systemBars())
        controller.systemBarsBehavior =
            WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE

        setContentView(R.layout.activity_main)

        if (savedInstanceState == null) {
            checkAndRequestPermissions()
        }
    }

    /**
     * Check camera permission and request if not granted.
     */
    private fun checkAndRequestPermissions() {
        if (hasCameraPermission()) {
            requestOptionalPermissions()
            loadCameraFragment()
        } else {
            cameraPermissionLauncher.launch(REQUIRED_PERMISSIONS)
        }
    }

    /**
     * Request location permissions (non-blocking, for GPS geotagging in later phases).
     */
    private fun requestOptionalPermissions() {
        val needed = OPTIONAL_PERMISSIONS.filter {
            ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
        }.toTypedArray()

        if (needed.isNotEmpty()) {
            locationPermissionLauncher.launch(needed)
        }
    }

    private fun hasCameraPermission(): Boolean =
        ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) ==
                PackageManager.PERMISSION_GRANTED

    /**
     * Load the main CameraFragment into the container.
     */
    private fun loadCameraFragment() {
        supportFragmentManager.beginTransaction()
            .replace(R.id.fragment_container, CameraFragment())
            .commit()
    }

    /**
     * Show rationale dialog explaining why camera permission is needed.
     */
    private fun showPermissionRationale() {
        AlertDialog.Builder(this, com.google.android.material.R.style.ThemeOverlay_Material3_Dialog)
            .setTitle(R.string.permission_camera_title)
            .setMessage(R.string.permission_camera_message)
            .setPositiveButton("Grant") { _, _ ->
                cameraPermissionLauncher.launch(REQUIRED_PERMISSIONS)
            }
            .setNegativeButton("Exit") { _, _ -> finish() }
            .setCancelable(false)
            .show()
    }

    /**
     * Direct user to app settings when permission is permanently denied.
     */
    private fun showSettingsDialog() {
        AlertDialog.Builder(this, com.google.android.material.R.style.ThemeOverlay_Material3_Dialog)
            .setTitle(R.string.permission_camera_title)
            .setMessage(R.string.permission_camera_message)
            .setPositiveButton(R.string.open_settings) { _, _ ->
                startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                    data = Uri.fromParts("package", packageName, null)
                })
            }
            .setNegativeButton("Exit") { _, _ -> finish() }
            .setCancelable(false)
            .show()
    }
}
