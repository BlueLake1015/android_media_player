package dev.anilbeesetti.nextplayer.core.media.sync

import android.Manifest
import android.app.AppOpsManager
import android.net.Uri
import android.os.Process
import coil3.ImageLoader
import dev.anilbeesetti.nextplayer.core.database.dao.MediumStateDao
import dev.anilbeesetti.nextplayer.core.database.dao.PlaylistDao
import dev.anilbeesetti.nextplayer.core.database.entities.MediumStateEntity
import dev.anilbeesetti.nextplayer.core.media.services.MediaService
import dev.anilbeesetti.nextplayer.core.media.services.MediaVideo
import java.lang.reflect.Proxy
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowEnvironment

@RunWith(RobolectricTestRunner::class)
@Config(
    sdk = [30],
    manifest = Config.NONE,
)
class LocalMediaSynchronizerTest {
    private val context = RuntimeEnvironment.getApplication()
    private val scope = CoroutineScope(context = SupervisorJob() + Dispatchers.Default)
    private val stored = listOf(
        LISTED_VIDEO,
        DELETED_VIDEO,
        RMVB,
    )

    @Before
    fun setUp() {
        ShadowEnvironment.addExternalDir("storage")
        shadowOf(context).grantPermissions(Manifest.permission.READ_EXTERNAL_STORAGE)
    }

    @After
    fun tearDown() {
        scope.cancel()
    }

    @Test
    fun `losing all files access keeps the state of files it hides`() = runBlocking {
        assertEquals(
            Removed(
                states = listOf(element = DELETED_VIDEO),
                playlistItems = listOf(element = DELETED_VIDEO),
            ),
            sync(accessMode = AppOpsManager.MODE_ERRORED),
        )
    }

    @Test
    fun `with all files access a missing file is a deleted file`() = runBlocking {
        val missing = listOf(
            DELETED_VIDEO,
            RMVB,
        )
        assertEquals(
            Removed(
                states = missing,
                playlistItems = missing,
            ),
            sync(accessMode = AppOpsManager.MODE_ALLOWED),
        )
    }

    private data class Removed(val states: List<String>, val playlistItems: List<String>)

    private suspend fun sync(accessMode: Int): Removed {
        shadowOf(context.getSystemService(AppOpsManager::class.java)).setMode(
            "android:manage_external_storage",
            Process.myUid(),
            context.packageName,
            accessMode,
        )
        val removedStates = CompletableDeferred<List<String>>()
        val removedItems = CompletableDeferred<List<String>>()
        val synchronizer = LocalMediaSynchronizer(
            mediumStateDao = fake { method, arguments ->
                when (method) {
                    "getAll" -> flowOf(stored.map { MediumStateEntity(uriString = it) })

                    "delete" -> {
                        @Suppress("UNCHECKED_CAST")
                        removedStates.complete(value = arguments.first() as List<String>)
                    }

                    else -> error(message = method)
                }
            },
            playlistDao = fake { method, arguments ->
                check(value = method == "removeMissingLocalItems")
                @Suppress("UNCHECKED_CAST")
                val mayExist = arguments.first() as (String) -> Boolean
                removedItems.complete(value = stored.filterNot(predicate = mayExist))
            },
            imageLoader = ImageLoader.Builder(
                context = context,
            ).diskCache(diskCache = null).build(),
            mediaService = fake<MediaService> { _, _ ->
                flowOf(value = listOf(element = video(uri = LISTED_VIDEO)))
            },
            applicationScope = scope,
            context = context,
        )
        synchronizer.startSync()
        return withTimeout(timeMillis = 5_000) {
            Removed(
                states = removedStates.await(),
                playlistItems = removedItems.await(),
            )
        }
    }

    private inline fun <reified T : Any> fake(
        crossinline answer: (method: String, arguments: List<Any?>) -> Any?,
    ): T = Proxy.newProxyInstance(
        T::class.java.classLoader,
        arrayOf(T::class.java),
    ) { _, method, arguments ->
        answer(
            method.name,
            arguments.orEmpty().toList(),
        )
    } as T

    private fun video(uri: String) = MediaVideo(
        id = 1,
        uri = Uri.parse(uri),
        path = "/storage/emulated/0/Movies/film.mp4",
        title = "film.mp4",
        parentPath = "/storage/emulated/0/Movies",
        displayName = "film.mp4",
        duration = 1,
        size = 1,
        width = 1,
        height = 1,
        dateModified = 1,
        dateAdded = 1,
    )

    private companion object {
        const val LISTED_VIDEO = "content://media/external/video/media/1"
        const val DELETED_VIDEO = "content://media/external/video/media/2"
        const val RMVB = "content://media/external/file/3"
    }
}
