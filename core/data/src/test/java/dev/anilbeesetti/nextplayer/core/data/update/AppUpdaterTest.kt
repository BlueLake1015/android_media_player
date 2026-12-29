package dev.anilbeesetti.nextplayer.core.data.update

import android.Manifest
import android.content.pm.PackageInfo
import android.content.pm.Signature
import dev.anilbeesetti.nextplayer.core.data.repository.fake.FakePreferencesRepository
import java.io.File
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@Suppress("DEPRECATION")
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class AppUpdaterTest {
    @get:Rule
    val server = MockWebServer()

    private val context = RuntimeEnvironment.getApplication()
    private val packages = shadowOf(context.packageManager)
    private val installed = packages.getInternalMutablePackageInfo(context.packageName)
    private val preferences = FakePreferencesRepository()
    private val scope = CoroutineScope(Dispatchers.Default)
    private val updater by lazy {
        AppUpdater(
            context = context,
            preferencesRepository = preferences,
            endpoint = UpdateEndpoint(
                url = server.url("/latest").toString(),
                abis = listOf("arm64-v8a"),
            ),
            scope = scope,
        )
    }

    @Before
    fun setUp() {
        installed.requestedPermissions = arrayOf(Manifest.permission.REQUEST_INSTALL_PACKAGES)
        installed.versionName = "0.22.0"
        installed.versionCode = 79
        installed.signatures = arrayOf(Signature("aa"))
    }

    @After
    fun tearDown() = scope.cancel()

    @Test
    fun `finds and downloads a new version`() = runBlocking {
        enqueueRelease()
        server.enqueue(MockResponse().setBody("apk"))
        setDownloadedApk()

        updater.check()
        await<AppUpdateState.Available>()
        updater.download()
        val file = await<AppUpdateState.Downloaded>().file
        assertEquals(
            "apk",
            file.readText(),
        )
    }

    @Test
    fun `refuses files that wouldn't update this app`() = runBlocking {
        val wrongFiles = listOf<PackageInfo.() -> Unit>(
            { packageName = "com.example.other" },
            { versionCode = 79 },
            { signatures = arrayOf(Signature("bb")) },
            { signatures = null },
        )
        for (change in wrongFiles) {
            enqueueRelease()
            server.enqueue(MockResponse().setBody("apk"))
            setDownloadedApk(change)

            updater.check()
            await<AppUpdateState.Available>()
            updater.download()
            await<AppUpdateState.Rejected>()

            assertFalse(downloadedFile.exists())
            updater.install()
            assertNull(shadowOf(context).nextStartedActivity)
            updater.dismiss()
        }
    }

    @Test
    fun `a failed download can be repeated`() = runBlocking {
        enqueueRelease()
        server.enqueue(MockResponse().setResponseCode(500))
        server.enqueue(MockResponse().setBody("apk"))
        setDownloadedApk()

        updater.check()
        await<AppUpdateState.Available>()
        updater.download()
        await<AppUpdateState.DownloadFailed>()
        updater.download()
        await<AppUpdateState.Downloaded>()
        Unit
    }

    @Test
    fun `cancelling a download goes back to the start`() = runBlocking {
        enqueueRelease()
        server.enqueue(
            MockResponse().setBody("a".repeat(100_000))
                .throttleBody(
                    10_000,
                    100,
                    TimeUnit.MILLISECONDS,
                ),
        )

        updater.check()
        await<AppUpdateState.Available>()
        updater.download()
        withTimeout(TIMEOUT) {
            updater.state.first { it is AppUpdateState.Downloading && it.progress > 0 }
        }
        updater.dismiss()
        Thread.sleep(500)

        assertEquals(
            AppUpdateState.Idle,
            updater.state.value,
        )
        assertFalse(downloadedFile.exists())
    }

    @Test
    fun `the installed version is up to date`() = runBlocking {
        enqueueRelease(versionCode = 79)

        updater.check()

        await<AppUpdateState.UpToDate>()
        Unit
    }

    @Test
    fun `checks by itself once a day`() = runBlocking {
        downloadedFile.apply { parentFile!!.mkdirs() }.writeText("an old update")
        enqueueRelease()
        updater.checkDaily()
        await<AppUpdateState.Available>()
        assertFalse(downloadedFile.exists())
        updater.dismiss()

        updater.checkDaily()
        Thread.sleep(300)
        assertEquals(
            1,
            server.requestCount,
        )

        preferences.updateApplicationPreferences {
            it.copy(lastUpdateCheck = it.lastUpdateCheck - TimeUnit.DAYS.toMillis(1))
        }
        enqueueRelease()
        updater.checkDaily()
        await<AppUpdateState.Available>()
        assertEquals(
            2,
            server.requestCount,
        )
    }

    @Test
    fun `a failed check by itself stays quiet and is repeated`() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(500))
        updater.checkDaily()
        server.takeRequest(
            TIMEOUT,
            TimeUnit.MILLISECONDS,
        )
        withTimeout(TIMEOUT) { updater.state.first { it is AppUpdateState.Idle } }

        assertEquals(
            0L,
            preferences.applicationPreferences.value.lastUpdateCheck,
        )
    }

    @Test
    fun `a failed check by the user is shown`() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(500))

        updater.check()

        await<AppUpdateState.CheckFailed>()
        Unit
    }

    @Test
    fun `doesn't check by itself when that is turned off`() = runBlocking {
        preferences.updateApplicationPreferences { it.copy(checkForUpdates = false) }

        updater.checkDaily()
        Thread.sleep(300)

        assertEquals(
            0,
            server.requestCount,
        )
    }

    @Test
    fun `does nothing in builds that may not install apps`() {
        installed.requestedPermissions = arrayOf(Manifest.permission.INTERNET)

        updater.check()
        updater.checkDaily()
        Thread.sleep(300)

        assertFalse(updater.isSupported)
        assertEquals(
            0,
            server.requestCount,
        )
    }

    private val downloadedFile get() = File(
        context.cacheDir,
        "updates/0.23.0.apk",
    )

    private fun enqueueRelease(versionCode: Int = 80) {
        server.enqueue(
            MockResponse().setBody(
                """{"versionCode": $versionCode, "versionName": "0.23.0", "files": {"arm64-v8a":
                {"url": "/file.apk", "size": 3, "sha256": "$APK_SHA256"}}}""",
            ),
        )
    }

    private fun setDownloadedApk(change: PackageInfo.() -> Unit = {}) {
        packages.setPackageArchiveInfo(
            downloadedFile.path,
            PackageInfo().apply {
                packageName = context.packageName
                versionCode = 80
                signatures = arrayOf(Signature("aa"))
                change()
            },
        )
    }

    private suspend inline fun <reified T : AppUpdateState> await(): T =
        withTimeout(TIMEOUT) { updater.state.first { it is T } as T }

    private companion object {
        const val TIMEOUT = 10_000L

        // Of the text "apk"
        const val APK_SHA256 = "dd37c2d7274f7ea982cb83390c36918fee9ce8889073c44b68cdc00bdb8c3e04"
    }
}
