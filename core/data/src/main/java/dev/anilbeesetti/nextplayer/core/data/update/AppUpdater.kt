package dev.anilbeesetti.nextplayer.core.data.update

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import androidx.core.content.FileProvider
import androidx.core.content.pm.PackageInfoCompat
import dev.anilbeesetti.nextplayer.core.common.Logger
import dev.anilbeesetti.nextplayer.core.common.di.DiQualifiers
import dev.anilbeesetti.nextplayer.core.data.repository.PreferencesRepository
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.koin.core.annotation.Named
import org.koin.core.annotation.Single

/** Finds, downloads and installs new versions of the app. Call it on the main thread. */
@Single
class AppUpdater(
    private val context: Context,
    private val preferencesRepository: PreferencesRepository,
    private val releases: GitHubReleases,
    @Named(DiQualifiers.APPLICATION_SCOPE) private val scope: CoroutineScope,
) {
    private val stateInternal = MutableStateFlow<AppUpdateState>(value = AppUpdateState.Idle)
    val state: StateFlow<AppUpdateState> = stateInternal.asStateFlow()

    /**
     * Only release APKs may install apps, see app/src/selfUpdate. Google Play doesn't allow it, and
     * a debug build is another app than the released one.
     */
    val isSupported: Boolean by lazy {
        packageInfo(PackageManager.GET_PERMISSIONS).requestedPermissions.orEmpty()
            .contains(Manifest.permission.REQUEST_INSTALL_PACKAGES)
    }

    private val directory = File(
        context.cacheDir,
        "updates",
    )
    private var job: Job? = null

    private val isBusy: Boolean
        get() = state.value is AppUpdateState.Checking || state.value is AppUpdateState.Found

    fun check() {
        if (!isSupported || isBusy) return
        job = scope.launch { findUpdate(failure = AppUpdateState.CheckFailed) }
    }

    /** Checks if the last successful check is a day ago, unless the user has turned that off. */
    fun checkDaily() {
        if (!isSupported || isBusy) return
        job = scope.launch {
            withContext(Dispatchers.IO) { directory.deleteRecursively() }
            if (isCheckDue()) findUpdate(failure = AppUpdateState.Idle)
        }
    }

    fun download() {
        val update = (state.value as? AppUpdateState.Found)?.update ?: return
        if (state.value is AppUpdateState.Downloading) return
        stateInternal.value = AppUpdateState.Downloading(
            update,
            progress = 0f,
        )
        job = scope.launch {
            val file = File(
                directory,
                "${update.versionName}.apk",
            )
            stateInternal.value = try {
                if (!file.exists()) {
                    releases.download(
                        update,
                        target = file,
                    ) { progress ->
                        // The user may have cancelled just now.
                        stateInternal.update {
                            if (it is AppUpdateState.Downloading) {
                                it.copy(
                                    progress = progress,
                                )
                            } else {
                                it
                            }
                        }
                    }
                }
                if (withContext(Dispatchers.IO) { replacesThisApp(file) }) {
                    AppUpdateState.Downloaded(
                        update,
                        file,
                    )
                } else {
                    file.delete()
                    AppUpdateState.Rejected(update)
                }
            } catch (exception: IOException) {
                Logger.logError(
                    TAG,
                    "Couldn't download the update: ${exception.message}",
                )
                AppUpdateState.DownloadFailed(update)
            }
        }
    }

    /** Opens Android's installer, which asks the user to confirm. */
    fun install() {
        val file = (state.value as? AppUpdateState.Downloaded)?.file ?: return
        val uri = FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            file,
        )
        context.startActivity(
            Intent(Intent.ACTION_VIEW)
                .setDataAndType(
                    uri,
                    "application/vnd.android.package-archive",
                )
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK),
        )
    }

    fun dismiss() {
        job?.cancel()
        stateInternal.value = AppUpdateState.Idle
    }

    private suspend fun isCheckDue(): Boolean {
        var isDue = false
        // The repository's flow starts with default values, so read the saved ones this way.
        preferencesRepository.updateApplicationPreferences { preferences ->
            val age = System.currentTimeMillis() - preferences.lastUpdateCheck
            isDue = preferences.checkForUpdates && age !in 0 until TimeUnit.DAYS.toMillis(1)
            preferences
        }
        return isDue
    }

    private suspend fun findUpdate(failure: AppUpdateState) {
        stateInternal.value = AppUpdateState.Checking
        stateInternal.value = try {
            val update = releases.latest()
            preferencesRepository.updateApplicationPreferences {
                it.copy(lastUpdateCheck = System.currentTimeMillis())
            }
            val installed = packageInfo(flags = 0).versionName.orEmpty()
            if (update != null && isNewerVersion(
                    update.versionName,
                    installed,
                )
            ) {
                AppUpdateState.Available(update)
            } else {
                AppUpdateState.UpToDate
            }
        } catch (exception: IOException) {
            Logger.logError(
                TAG,
                "Couldn't check for updates: ${exception.message}",
            )
            failure
        }
    }

    /**
     * Android refuses to replace an app with one that is signed with another key, but would install
     * a file with another package name as a new app.
     */
    @SuppressLint("PackageManagerGetSignatures")
    @Suppress("DEPRECATION")
    private fun replacesThisApp(file: File): Boolean {
        // GET_SIGNING_CERTIFICATES doesn't work for files on Android 9 to 12.
        val flags = PackageManager.GET_SIGNATURES
        val installed = packageInfo(flags)
        val update = context.packageManager.getPackageArchiveInfo(
            file.path,
            flags,
        ) ?: return false
        return update.packageName == installed.packageName &&
            PackageInfoCompat.getLongVersionCode(update) >
            PackageInfoCompat.getLongVersionCode(installed) &&
            !update.signatures.isNullOrEmpty() &&
            update.signatures.contentEquals(installed.signatures)
    }

    private fun packageInfo(flags: Int): PackageInfo = context.packageManager.getPackageInfo(
        context.packageName,
        flags,
    )

    private companion object {
        const val TAG = "AppUpdater"
    }
}

/** Compares the numbers in version names such as 0.22.0. */
internal fun isNewerVersion(version: String, installed: String): Boolean {
    val new = version.versionNumbers()
    val old = installed.versionNumbers()
    for (index in 0 until maxOf(
        new.size,
        old.size,
    )) {
        val difference = new.getOrElse(index) { 0 } - old.getOrElse(index) { 0 }
        if (difference != 0) return difference > 0
    }
    return false
}

private fun String.versionNumbers(): List<Int> =
    substringBefore('-').split('.').map { it.toIntOrNull() ?: 0 }
