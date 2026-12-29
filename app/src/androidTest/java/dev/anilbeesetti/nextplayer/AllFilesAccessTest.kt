package dev.anilbeesetti.nextplayer

import android.content.Context
import android.net.Uri
import android.os.Environment
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.provider.MediaStore
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import coil3.SingletonImageLoader
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import dev.anilbeesetti.nextplayer.core.common.extensions.getMediaContentUri
import dev.anilbeesetti.nextplayer.core.common.extensions.scanPaths
import dev.anilbeesetti.nextplayer.core.common.hasAllFilesAccess
import dev.anilbeesetti.nextplayer.core.data.repository.MediaRepository
import dev.anilbeesetti.nextplayer.core.data.repository.VaultRepository
import dev.anilbeesetti.nextplayer.core.media.services.LocalMediaOperationsService
import dev.anilbeesetti.nextplayer.core.media.services.MediaService
import dev.anilbeesetti.nextplayer.core.media.services.MediaVideo
import dev.anilbeesetti.nextplayer.core.media.services.TransferEvent
import dev.anilbeesetti.nextplayer.core.media.services.TransferMode
import java.io.File
import java.util.UUID
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.single
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.GlobalContext

/** Uses Android's own media database, whose rules for these files differ from those for videos. */
@RunWith(AndroidJUnit4::class)
@SdkSuppress(minSdkVersion = 30)
class AllFilesAccessTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val koin = GlobalContext.get()
    private val library = koin.get<MediaService>()
    private val operations = LocalMediaOperationsService(context = context)
    private val videoBytes = InstrumentationRegistry.getInstrumentation().context.assets
        .open("thumbnail-test.mp4").use { it.readBytes() }
    private val root = File(
        Environment.getExternalStorageDirectory(),
        "Movies/all-files-${UUID.randomUUID()}",
    )

    @Before
    fun allowAllFilesAccess() = runBlocking {
        shell("appops set --uid ${context.packageName} MANAGE_EXTERNAL_STORAGE allow")
        waitUntil { context.hasAllFilesAccess() }
    }

    @After
    fun deleteFiles() {
        root.deleteRecursively()
        runBlocking { context.scanPaths(paths = listOf(element = root.path)) }
    }

    @Test
    fun listsVideosThatAndroidDoesNotLabelAsVideo() = runBlocking {
        addFiles(
            "film.mp4",
            "film.rmvb",
            "film.rm",
            "disc.iso",
            "document.ps",
            "song.mp3",
            "private/${MediaStore.MEDIA_IGNORE_FILENAME}",
            "private/hidden.rmvb",
        )

        assertEquals(
            listOf(
                "disc.iso",
                "film.mp4",
                "film.rm",
                "film.rmvb",
            ),
            names(),
        )
        val video = find(name = "film.rmvb")
        assertTrue(video.duration > 0 && video.width > 0)
        assertEquals(
            video,
            library.findVideo(uri = video.uri),
        )
        assertEquals(
            video.uri,
            context.getMediaContentUri(uri = Uri.fromFile(File(video.path))),
        )
        val thumbnail = SingletonImageLoader.get(context = context).execute(
            request = ImageRequest.Builder(context = context).data(data = video.uri).build(),
        )
        assertTrue(
            "$thumbnail",
            thumbnail is SuccessResult,
        )
    }

    @Test
    fun renamesTrashesRestoresAndDeletes() = runBlocking {
        addFiles("film.rmvb")
        val uri = find(name = "film.rmvb").uri

        assertTrue(
            operations.renameMedia(
                uri = uri,
                to = "renamed.rmvb",
            ),
        )
        assertEquals(
            listOf(element = "renamed.rmvb"),
            names(),
        )

        assertTrue(operations.deleteMedia(uris = listOf(element = uri)))
        assertEquals(
            emptyList<String>(),
            names(),
        )
        assertTrue(library.observeTrashVideos().first().any { it.uri == uri })

        assertTrue(operations.restoreMedia(uris = listOf(element = uri)))
        assertEquals(
            listOf(element = "renamed.rmvb"),
            names(),
        )
        val file = File(
            root,
            "renamed.rmvb",
        )
        assertArrayEquals(
            videoBytes,
            file.readBytes(),
        )

        assertTrue(
            operations.deleteMedia(
                uris = listOf(element = uri),
                permanently = true,
            ),
        )
        assertFalse(file.exists())
    }

    @Test
    fun movesToAnotherFolder() = runBlocking {
        addFiles("from/film.rmvb")
        val target = File(
            root,
            "to",
        ).apply { mkdirs() }

        val result = operations.transferMedia(
            uris = listOf(element = find(name = "film.rmvb").uri),
            folderUri = DocumentsContract.buildTreeDocumentUri(
                "com.android.externalstorage.documents",
                "primary:${
                    target.relativeTo(base = Environment.getExternalStorageDirectory()).path
                }",
            ),
            mode = TransferMode.MOVE,
        ).filterIsInstance<TransferEvent.Completed>().single().result

        assertEquals(
            1,
            result.succeeded,
        )
        assertEquals(
            target.path,
            find(name = "film.rmvb").parentPath,
        )
        assertArrayEquals(
            videoBytes,
            File(
                target,
                "film.rmvb",
            ).readBytes(),
        )
    }

    @Test
    fun hidesInTheVaultAndPutsBack() = runBlocking {
        val files = listOf(
            "film.rmvb",
            "film.rm",
            "disc.iso",
        )
        addFiles(*files.toTypedArray())
        val media = koin.get<MediaRepository>()
        val vault = koin.get<VaultRepository>()

        vault.hideVideos(videos = media.fetchVideos(folderPath = root.path))
        assertEquals(
            emptyList<String>(),
            names(),
        )
        val hidden = vault.observeHiddenVideos().first().filter { it.nameWithExtension in files }
        assertEquals(
            files.sorted(),
            hidden.map { it.nameWithExtension }.sorted(),
        )

        val result = vault.unhideVideos(videos = hidden)
        assertEquals(
            0,
            result.relocatedCount,
        )
        assertEquals(
            files.sorted(),
            names(),
        )
        files.forEach {
            assertArrayEquals(
                videoBytes,
                File(
                    root,
                    it,
                ).readBytes(),
            )
        }
    }

    private suspend fun addFiles(vararg names: String) {
        val files = names.map {
            File(
                root,
                it,
            ).apply {
                parentFile!!.mkdirs()
                writeBytes(array = videoBytes)
            }
        }
        context.scanPaths(paths = files.map { it.path })
    }

    private suspend fun names(): List<String> =
        library.fetchVideos(folderPath = root.path).map { it.displayName }.sorted()

    private suspend fun find(name: String): MediaVideo =
        library.fetchVideos(folderPath = root.path).single { it.displayName == name }

    private suspend fun waitUntil(condition: () -> Boolean) = withTimeout(timeMillis = 5_000) {
        while (!condition()) delay(timeMillis = 50)
    }

    private fun shell(command: String): String = ParcelFileDescriptor.AutoCloseInputStream(
        InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand(command),
    ).bufferedReader().use { it.readText() }
}
