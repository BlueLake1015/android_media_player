package dev.anilbeesetti.nextplayer.core.common.extensions

import android.net.Uri
import android.provider.MediaStore

/**
 * Whether the Uri authority is ExternalStorageProvider.
 */
val Uri.isExternalStorageDocument: Boolean
    get() = "com.android.externalstorage.documents" == authority

/**
 * Whether the Uri authority is DownloadsProvider.
 */
val Uri.isDownloadsDocument: Boolean
    get() = "com.android.providers.downloads.documents" == authority

/**
 * Whether the Uri authority is MediaProvider.
 */
val Uri.isMediaDocument: Boolean
    get() = "com.android.providers.media.documents" == authority

/**
 * Whether this is a MediaStore item outside the audio, image and video collections. The library
 * uses these for videos that Android doesn't label as video.
 */
val Uri.isMediaStoreFile: Boolean
    get() = authority == MediaStore.AUTHORITY && pathSegments.size == 3 &&
        pathSegments[1] == "file" && pathSegments[2].toLongOrNull() != null

/**
 * Whether the Uri authority is Google Photos.
 */
val Uri.isGooglePhotosUri: Boolean
    get() = "com.google.android.apps.photos.content" == authority

/**
 * Whether the Uri authority is PhotoPicker.
 */
val Uri.isLocalPhotoPickerUri: Boolean
    get() = toString().contains(other = "com.android.providers.media.photopicker")

/**
 * Whether the Uri authority is PhotoPicker.
 */
val Uri.isCloudPhotoPickerUri: Boolean
    get() = toString().contains(other = "com.google.android.apps.photos.cloudpicker")
