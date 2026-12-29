package dev.anilbeesetti.nextplayer.core.data.update

import java.io.File

data class AppUpdate(
    val versionCode: Long,
    val versionName: String,
    val notes: String,
    val url: String,
    val size: Long,
    val sha256: String,
)

sealed interface AppUpdateState {
    data object Idle : AppUpdateState
    data object Checking : AppUpdateState
    data object UpToDate : AppUpdateState
    data object CheckFailed : AppUpdateState

    /** There is a new version, and the user decides what to do with it. */
    sealed interface Found : AppUpdateState {
        val update: AppUpdate
    }

    data class Available(override val update: AppUpdate) : Found
    data class Downloading(override val update: AppUpdate, val progress: Float) : Found
    data class Downloaded(override val update: AppUpdate, val file: File) : Found
    data class DownloadFailed(override val update: AppUpdate) : Found

    /** The file is another app, isn't newer, or is signed with another key. */
    data class Rejected(override val update: AppUpdate) : Found
}
