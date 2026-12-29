package dev.anilbeesetti.nextplayer.core.media.services

import android.app.AppOpsManager
import android.content.ContentUris
import android.content.Context
import android.database.ContentObserver
import android.database.Cursor
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import android.util.LruCache
import androidx.annotation.RequiresApi
import dev.anilbeesetti.nextplayer.core.common.di.DiQualifiers
import dev.anilbeesetti.nextplayer.core.common.extensions.FILES_COLLECTION_URI
import dev.anilbeesetti.nextplayer.core.common.extensions.UNLABELLED_VIDEO_EXTENSIONS
import dev.anilbeesetti.nextplayer.core.common.extensions.VIDEO_COLLECTION_URI
import dev.anilbeesetti.nextplayer.core.common.extensions.getMediaContentUri
import dev.anilbeesetti.nextplayer.core.common.extensions.isMediaStoreFile
import dev.anilbeesetti.nextplayer.core.common.extensions.prettyName
import dev.anilbeesetti.nextplayer.core.common.hasAllFilesAccess
import dev.xvcore.XvMediaInfo
import java.io.File
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.shareIn
import kotlinx.coroutines.withContext
import org.koin.core.annotation.Named
import org.koin.core.annotation.Single

/**
 * [MediaService] implementation that queries the Android MediaStore for video files.
 *
 * This implementation provides a simple, flat view of media:
 * - Videos are fetched recursively from the specified folder path
 * - Folders are derived from video parent directories
 * - With "All files access", videos that Android doesn't label as video are included
 */
@Single
class MediaStoreMediaService(
    private val context: Context,
    @Named(DiQualifiers.APPLICATION_SCOPE) private val applicationScope: CoroutineScope,
) : MediaService {

    private data class MetadataKey(val uri: Uri, val size: Long, val modified: Long)
    private data class VideoMetadata(val duration: Long, val width: Int, val height: Int)
    private val missingMetadata = LruCache<MetadataKey, VideoMetadata>(256)

    companion object {
        private const val OBSERVER_DEBOUNCE_MS = 250L

        /** The public name of an operation whose constant is hidden in the SDK. */
        private const val OP_ALL_FILES_ACCESS = "android:manage_external_storage"

        private val VIDEO_PROJECTION = arrayOf(
            MediaStore.Video.Media._ID,
            MediaStore.Video.Media.DATA,
            MediaStore.Video.Media.DISPLAY_NAME,
            MediaStore.Video.Media.DURATION,
            MediaStore.Video.Media.HEIGHT,
            MediaStore.Video.Media.WIDTH,
            MediaStore.Video.Media.SIZE,
            MediaStore.Video.Media.DATE_MODIFIED,
            MediaStore.Video.Media.DATE_ADDED,
        )
    }

    /**
     * A single, shared signal of MediaStore changes.
     *
     * One [ContentObserver] is registered for all observers (regardless of folder path),
     * and bursts of change notifications (common during media scans) are coalesced via
     * [debounce] so downstream collectors re-query at most once per quiet window.
     */
    @OptIn(FlowPreview::class)
    private val mediaChanges: Flow<Unit> = callbackFlow {
        val observer = object : ContentObserver(null) {
            override fun onChange(selfChange: Boolean) {
                trySend(element = Unit)
            }
        }
        for (collection in listOf(
            VIDEO_COLLECTION_URI,
            FILES_COLLECTION_URI,
        )) {
            context.contentResolver.registerContentObserver(
                collection,
                true,
                observer,
            )
        }
        // Turning on "All files access" in the system settings adds videos to the library.
        val appOps = context.getSystemService(AppOpsManager::class.java)
        val accessListener = AppOpsManager.OnOpChangedListener { _, _ -> trySend(element = Unit) }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            appOps.startWatchingMode(
                OP_ALL_FILES_ACCESS,
                context.packageName,
                accessListener,
            )
        }
        trySend(element = Unit)
        awaitClose {
            context.contentResolver.unregisterContentObserver(observer)
            appOps.stopWatchingMode(accessListener)
        }
    }
        .debounce(OBSERVER_DEBOUNCE_MS.milliseconds)
        .shareIn(
            scope = applicationScope,
            started = SharingStarted.WhileSubscribed(stopTimeoutMillis = 5_000),
            replay = 1,
        )

    override fun observeFolders(folderPath: String?): Flow<List<MediaFolder>> = observeMedia {
        fetchFolders(folderPath = folderPath)
    }

    override fun observeVideos(folderPath: String?): Flow<List<MediaVideo>> = observeMedia {
        fetchVideos(folderPath = folderPath)
    }

    override fun observeTrashVideos(): Flow<List<MediaVideo>> = observeMedia {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) queryTrashVideos() else emptyList()
    }

    private fun <T> observeMedia(query: suspend () -> List<T>): Flow<List<T>> = mediaChanges
        .map {
            try {
                query()
            } catch (e: IllegalArgumentException) {
                // A volume can disappear before MediaProvider opens it. Handle each
                // notification separately so observers can recover when storage returns.
                if (e.message?.startsWith(prefix = "Volume ") == true &&
                    e.message?.endsWith(suffix = " not found") == true
                ) {
                    emptyList()
                } else {
                    throw e
                }
            }
        }
        .flowOn(Dispatchers.IO)
        .distinctUntilChanged()

    override suspend fun fetchFolders(folderPath: String?): List<MediaFolder> =
        withContext(Dispatchers.IO) {
            val videos = fetchVideos(folderPath = folderPath)

            val videosByFolder = videos.groupBy { File(it.path).parentFile }

            return@withContext videosByFolder.mapNotNull { (folder, folderVideos) ->
                folder?.let {
                    MediaFolder(
                        path = it.path,
                        name = it.prettyName,
                        dateModified =
                            folderVideos.maxOfOrNull { video -> video.dateModified } ?: 0L,
                        totalSize = folderVideos.sumOf { video -> video.size },
                        totalDuration = folderVideos.sumOf { video -> video.duration },
                        videosCount = folderVideos.size,
                        foldersCount = 0,
                    )
                }
            }
        }

    override suspend fun fetchVideos(folderPath: String?): List<MediaVideo> =
        withContext(Dispatchers.IO) { queryVideos(folderPath = folderPath) }

    override suspend fun findVideo(uri: Uri): MediaVideo? = withContext(Dispatchers.IO) {
        return@withContext try {
            context.contentResolver.query(
                uri,
                VIDEO_PROJECTION,
                null,
                null,
                null,
            )?.use { cursor ->
                if (!cursor.moveToFirst()) return@withContext null
                // A file address can also belong to a video, which the library lists as a video.
                val isUnlabelled = uri.isMediaStoreFile &&
                    context.getMediaContentUri(uri = uri)?.isMediaStoreFile == true
                cursor.toMediaVideo(
                    collection = if (isUnlabelled) FILES_COLLECTION_URI else VIDEO_COLLECTION_URI,
                )
            }
        } catch (e: Exception) {
            // uri isn't a MediaStore video uri (e.g. a vault FileProvider uri) and the
            // provider rejected the MediaStore-specific projection outright. Not finding a
            // MediaStore row for it is the correct outcome, not a crash.
            null
        }
    }

    override suspend fun findFolder(path: String): MediaFolder? = withContext(Dispatchers.IO) {
        val folderFile = File(path)
        if (!folderFile.exists()) return@withContext null

        val allVideos = fetchVideos(folderPath = path)
        if (allVideos.isEmpty()) return@withContext null

        val directVideos = allVideos.filter { File(it.path).parent == path }
        val directSubfolders = allVideos
            .mapNotNull { video ->
                File(video.path).parentFile?.walkUp()?.firstOrNull { it.parent == path }
            }
            .distinctBy { it.path }

        return@withContext MediaFolder(
            path = folderFile.path,
            name = folderFile.prettyName,
            dateModified = allVideos.maxOfOrNull { it.dateModified } ?: folderFile.lastModified(),
            totalSize = allVideos.sumOf { it.size },
            totalDuration = allVideos.sumOf { it.duration },
            videosCount = directVideos.size,
            foldersCount = directSubfolders.size,
        )
    }

    /**
     * Walks up the directory tree from this file's parent to the root.
     */
    private fun File.walkUp() = generateSequence(seed = parentFile) { it.parentFile }

    @RequiresApi(Build.VERSION_CODES.R)
    private fun queryTrashVideos(): List<MediaVideo> =
        queryTrash(collection = VIDEO_COLLECTION_URI) + queryUnlabelledVideos { selection, args ->
            queryTrash(
                collection = FILES_COLLECTION_URI,
                selection = selection,
                selectionArgs = args,
            )
        }

    @RequiresApi(Build.VERSION_CODES.R)
    private fun queryTrash(
        collection: Uri,
        selection: String? = null,
        selectionArgs: Array<String>? = null,
    ): List<MediaVideo> {
        val queryArgs = Bundle().apply {
            putString(
                android.content.ContentResolver.QUERY_ARG_SQL_SELECTION,
                selection,
            )
            putStringArray(
                android.content.ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS,
                selectionArgs,
            )
            putInt(
                MediaStore.QUERY_ARG_MATCH_TRASHED,
                MediaStore.MATCH_ONLY,
            )
            putStringArray(
                android.content.ContentResolver.QUERY_ARG_SORT_COLUMNS,
                arrayOf(MediaStore.Video.Media.DATE_MODIFIED),
            )
            putInt(
                android.content.ContentResolver.QUERY_ARG_SORT_DIRECTION,
                android.content.ContentResolver.QUERY_SORT_DIRECTION_DESCENDING,
            )
        }
        return queryVideoCursor(collection = collection) {
            context.contentResolver.query(
                collection,
                VIDEO_PROJECTION,
                queryArgs,
                null,
            )
        }
    }

    private fun queryVideos(folderPath: String?): List<MediaVideo> = queryCollection(
        collection = VIDEO_COLLECTION_URI,
        folderPath = folderPath,
    ) + queryUnlabelledVideos { selection, args ->
        queryCollection(
            collection = FILES_COLLECTION_URI,
            folderPath = folderPath,
            filter = selection,
            filterArgs = args,
        )
    }

    /** Runs [query] with a filter for the videos that the video collection leaves out. */
    private fun queryUnlabelledVideos(
        query: (selection: String, args: Array<String>) -> List<MediaVideo>,
    ): List<MediaVideo> {
        if (!context.hasAllFilesAccess()) return emptyList()
        val extensions = UNLABELLED_VIDEO_EXTENSIONS.joinToString(separator = " OR ") {
            "${MediaStore.Files.FileColumns.DATA} LIKE ?"
        }
        val videos = query(
            "${MediaStore.Files.FileColumns.MEDIA_TYPE} != " +
                "${MediaStore.Files.FileColumns.MEDIA_TYPE_VIDEO} AND ($extensions)",
            UNLABELLED_VIDEO_EXTENSIONS.map { "%.$it" }.toTypedArray(),
        )
        // The video collection leaves out hidden folders, so this has to as well.
        val hiddenFolders = videos.map { it.parentPath }.distinct()
            .filterTo(destination = mutableSetOf()) { File(it).isHiddenFromLibrary() }
        return videos.filterNot {
            it.parentPath in hiddenFolders || it.displayName.startsWith(prefix = ".")
        }
    }

    private fun File.isHiddenFromLibrary(): Boolean =
        generateSequence(seed = this) { it.parentFile }.any {
            it.name.startsWith(prefix = ".") || File(
                it,
                MediaStore.MEDIA_IGNORE_FILENAME,
            ).exists()
        }

    private fun queryCollection(
        collection: Uri,
        folderPath: String?,
        filter: String? = null,
        filterArgs: Array<String> = emptyArray(),
    ): List<MediaVideo> {
        // A null folderPath scans every storage volume (e.g. SD cards / USB OTG). For a specific
        // folder, match it and its descendants, escaping LIKE metacharacters ('%', '_') in the path.
        val folderFilter = folderPath?.let {
            "${MediaStore.Video.Media.DATA} LIKE ? ESCAPE '\\'"
        }
        val folderArgs = listOfNotNull(folderPath?.let { "${it.escapeLike()}/%" })
        val sortOrder = "${MediaStore.Video.Media.DISPLAY_NAME} ASC"
        return queryVideoCursor(collection = collection) {
            context.contentResolver.query(
                collection,
                VIDEO_PROJECTION,
                listOfNotNull(
                    filter,
                    folderFilter,
                ).joinToString(separator = " AND ")
                    .ifEmpty { null },
                (filterArgs.toList() + folderArgs).toTypedArray().takeIf { it.isNotEmpty() },
                sortOrder,
            )
        }
    }

    private fun queryVideoCursor(collection: Uri, query: () -> Cursor?): List<MediaVideo> {
        val mediaVideos = mutableListOf<MediaVideo>()
        val cursor = checkNotNull(value = query()) {
            "MediaStore returned no cursor for the video query"
        }
        cursor.use {
            while (cursor.moveToNext()) {
                val video = cursor.toMediaVideo(collection = collection) ?: continue
                mediaVideos.add(element = video)
            }
        }
        return mediaVideos
    }

    /**
     * Escapes SQL LIKE metacharacters so a path is matched literally (used with `ESCAPE '\'`).
     */
    private fun String.escapeLike(): String = replace(
        oldValue = "\\",
        newValue = "\\\\",
    ).replace(
        oldValue = "%",
        newValue = "\\%",
    ).replace(
        oldValue = "_",
        newValue = "\\_",
    )

    /**
     * Converts the current row to a [MediaVideo], or null if this cursor doesn't actually
     * expose MediaStore's video columns.
     *
     * [findVideo] runs this against whatever content uri it's given, which isn't always a
     * MediaStore uri - vault playback, for example, passes a [androidx.core.content.FileProvider]
     * uri whose cursor only ever has DISPLAY_NAME/SIZE columns. Querying MediaStore-specific
     * columns (DATA, DURATION, etc) against that cursor has no matching column, and
     * [Cursor.getColumnIndexOrThrow] throws IllegalArgumentException in that case. That
     * exception was previously unhandled here, which crashed the coroutine awaiting this result
     * and made vault playback close immediately. Resolving column indices safely up front avoids
     * that crash and simply reports "not found" for any uri that isn't a MediaStore video uri.
     */
    private fun Cursor.toMediaVideo(collection: Uri): MediaVideo? {
        val dataIndex =
            getColumnIndex(MediaStore.Video.Media.DATA).takeIf { it >= 0 } ?: return null
        val idIndex = getColumnIndex(MediaStore.Video.Media._ID).takeIf { it >= 0 } ?: return null
        val displayNameIndex =
            getColumnIndex(MediaStore.Video.Media.DISPLAY_NAME).takeIf { it >= 0 } ?: return null
        val durationIndex =
            getColumnIndex(MediaStore.Video.Media.DURATION).takeIf { it >= 0 } ?: return null
        val widthIndex =
            getColumnIndex(MediaStore.Video.Media.WIDTH).takeIf { it >= 0 } ?: return null
        val heightIndex =
            getColumnIndex(MediaStore.Video.Media.HEIGHT).takeIf { it >= 0 } ?: return null
        val sizeIndex =
            getColumnIndex(MediaStore.Video.Media.SIZE).takeIf { it >= 0 } ?: return null
        val dateModifiedIndex =
            getColumnIndex(MediaStore.Video.Media.DATE_MODIFIED).takeIf { it >= 0 } ?: return null
        val dateAddedIndex =
            getColumnIndex(MediaStore.Video.Media.DATE_ADDED).takeIf { it >= 0 } ?: return null

        val path = getString(dataIndex) ?: return null
        val file = File(path)
        if (!file.exists()) return null
        val id = getLong(idIndex)
        return MediaVideo(
            id = id,
            path = path,
            title = file.name,
            parentPath = file.parent ?: "/",
            uri = ContentUris.withAppendedId(
                collection,
                id,
            ),
            displayName = getString(displayNameIndex) ?: file.name,
            duration = getLong(durationIndex),
            width = getInt(widthIndex),
            height = getInt(heightIndex),
            size = getLong(sizeIndex),
            dateModified = getLong(dateModifiedIndex),
            dateAdded = getLong(dateAddedIndex),
        ).withMissingMetadata()
    }

    private fun MediaVideo.withMissingMetadata(): MediaVideo {
        val extension = File(path).extension.lowercase()
        // FFmpeg can't read disc images.
        if (extension == "iso") return this
        // shortcut: probe on IO; use background indexing if incomplete files slow initial scans.
        // Android's AVI duration estimate can be wrong for interleaved/VBR audio.
        val preferProbeDuration = extension == "avi"
        if (!preferProbeDuration && duration > 0 && width > 0 && height > 0) return this
        val key = MetadataKey(
            uri,
            size,
            dateModified,
        )
        val metadata = synchronized(missingMetadata) {
            missingMetadata.get(key) ?: try {
                context.contentResolver.openFileDescriptor(
                    uri,
                    "r",
                )?.use { descriptor ->
                    val info = XvMediaInfo.read(descriptor) ?: return@use null
                    VideoMetadata(
                        duration = info.durationMs,
                        width = info.videoStream?.frameWidth ?: 0,
                        height = info.videoStream?.frameHeight ?: 0,
                    ).also {
                        if (it.duration > 0 && it.width > 0 && it.height > 0) {
                            missingMetadata.put(
                                key,
                                it,
                            )
                        }
                    }
                }
            } catch (_: Exception) {
                null
            }
        } ?: return this
        return copy(
            duration = if (preferProbeDuration && metadata.duration > 0) {
                metadata.duration
            } else {
                duration.takeIf { it > 0 } ?: metadata.duration
            },
            width = width.takeIf { it > 0 } ?: metadata.width,
            height = height.takeIf { it > 0 } ?: metadata.height,
        )
    }
}
