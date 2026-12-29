package dev.anilbeesetti.nextplayer.core.common

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Environment
import android.provider.Settings
import androidx.core.content.ContextCompat
import androidx.core.net.toUri

val storagePermission = when {
    Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU -> Manifest.permission.READ_MEDIA_VIDEO
    else -> Manifest.permission.READ_EXTERNAL_STORAGE
}

/** Whether the app may list the library. "All files access" is enough on its own. */
fun Context.hasStoragePermission(): Boolean = isStoragePermissionGranted() || hasAllFilesAccess()

/**
 * Whether Android also lists files it doesn't label as video, such as RMVB and ISO.
 * Since Android 11 that needs "All files access", which people turn on in the system settings.
 */
fun Context.hasAllFilesAccess(): Boolean = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
    Environment.isExternalStorageManager()
} else {
    isStoragePermissionGranted()
}

/** Opens the closest settings screen the device has; some TVs lack the first two. */
fun Context.openAllFilesAccessSettings() {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return
    val app = "package:$packageName".toUri()
    val screens = listOf(
        Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION).setData(app),
        Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION),
        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).setData(app),
    )
    for (screen in screens) {
        try {
            startActivity(screen)
            return
        } catch (_: ActivityNotFoundException) {
            // Try the next screen.
        }
    }
}

private fun Context.isStoragePermissionGranted(): Boolean = ContextCompat.checkSelfPermission(
    this,
    storagePermission,
) == PackageManager.PERMISSION_GRANTED
