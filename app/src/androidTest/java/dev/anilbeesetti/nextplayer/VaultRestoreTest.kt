package dev.anilbeesetti.nextplayer

import android.content.Context
import android.os.Environment
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import dev.anilbeesetti.nextplayer.core.common.hasAllFilesAccess
import dev.anilbeesetti.nextplayer.core.data.repository.VaultRepository
import dev.anilbeesetti.nextplayer.core.database.dao.HiddenVideoDao
import dev.anilbeesetti.nextplayer.core.database.entities.HiddenVideoEntity
import java.io.File
import java.util.UUID
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeFalse
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.GlobalContext

@RunWith(AndroidJUnit4::class)
@SdkSuppress(minSdkVersion = 30)
class VaultRestoreTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val koin = GlobalContext.get()

    /** Android then allows files it doesn't label as video only in the Download folder. */
    @Test
    fun filesHiddenWithAllFilesAccessComeBackWithoutIt() = runBlocking {
        assumeFalse(context.hasAllFilesAccess())
        val name = "vault-${UUID.randomUUID()}.rmvb"
        val hiddenFile = File(
            context.getExternalFilesDir(null),
            name,
        ).apply { writeText(text = "video") }
        koin.get<HiddenVideoDao>().insert(
            HiddenVideoEntity(
                vaultPath = hiddenFile.path,
                originalPath = "${Environment.getExternalStorageDirectory()}/Movies/$name",
                displayName = name,
                duration = 1,
                size = hiddenFile.length(),
                width = 1,
                height = 1,
                hiddenAt = 1,
            ),
        )
        val vault = koin.get<VaultRepository>()
        val video = vault.observeHiddenVideos().first().single { it.nameWithExtension == name }

        val result = vault.unhideVideos(videos = listOf(element = video))

        val restored = File(
            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
            name,
        )
        try {
            assertEquals(
                1,
                result.relocatedCount,
            )
            assertEquals(
                "video",
                restored.readText(),
            )
            assertFalse(hiddenFile.exists())
            assertTrue(vault.observeHiddenVideos().first().none { it.nameWithExtension == name })
        } finally {
            restored.delete()
        }
    }
}
