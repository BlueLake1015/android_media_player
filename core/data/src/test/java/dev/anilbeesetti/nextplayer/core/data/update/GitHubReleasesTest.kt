package dev.anilbeesetti.nextplayer.core.data.update

import java.io.File
import java.io.IOException
import java.security.MessageDigest
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okio.Buffer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class GitHubReleasesTest {
    @get:Rule
    val server = MockWebServer()

    @get:Rule
    val folder = TemporaryFolder()

    private val apk = ByteArray(200_000) { it.toByte() }

    @Test
    fun `picks the file for the first supported processor`() = runBlocking {
        server.enqueue(MockResponse().setBody(RELEASE))

        val update = releases(
            "riscv64",
            "arm64-v8a",
        ).latest()

        assertEquals(
            AppUpdate(
                versionName = "0.23.0",
                notes = "- Faster\n- Smaller",
                url = "https://example.com/arm64",
                size = 78_000_000,
                sha256 = "abc123",
            ),
            update,
        )
    }

    @Test
    fun `falls back to the universal file`() = runBlocking {
        server.enqueue(MockResponse().setBody(RELEASE))

        val update = releases("x86").latest()

        assertEquals(
            "https://example.com/universal",
            update?.url,
        )
        assertNull(update?.sha256)
    }

    @Test
    fun `nothing released is no update`() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(404))

        assertNull(releases("arm64-v8a").latest())
    }

    @Test
    fun `a server error or an unexpected answer is a failure`() {
        server.enqueue(MockResponse().setResponseCode(403))
        server.enqueue(MockResponse().setBody("<html>"))

        repeat(2) {
            assertThrows(IOException::class.java) {
                runBlocking { releases("arm64-v8a").latest() }
            }
        }
    }

    @Test
    fun `downloads a file and reports the progress`() = runBlocking {
        server.enqueue(MockResponse().setBody(Buffer().write(apk)))
        val target = File(
            folder.root,
            "updates/0.23.0.apk",
        )
        val progress = mutableListOf<Float>()

        releases().download(
            update(sha256 = sha256(apk)),
            target,
            progress::add,
        )

        assertArrayEquals(
            apk,
            target.readBytes(),
        )
        assertEquals(
            1f,
            progress.last(),
        )
        assertEquals(
            progress.sorted(),
            progress,
        )
    }

    @Test
    fun `a damaged or incomplete download leaves no file`() {
        server.enqueue(MockResponse().setBody(Buffer().write(apk.copyOf(1_000))))
        server.enqueue(MockResponse().setResponseCode(404))
        val target = File(
            folder.root,
            "0.23.0.apk",
        )

        repeat(2) {
            assertThrows(IOException::class.java) {
                runBlocking {
                    releases().download(
                        update(sha256 = sha256(apk)),
                        target,
                    ) {}
                }
            }
            assertFalse(target.exists())
        }
    }

    @Test
    fun `compares version numbers`() {
        assertTrue(
            isNewerVersion(
                "0.23.0",
                installed = "0.22.0",
            ),
        )
        assertTrue(
            isNewerVersion(
                "0.22.10",
                installed = "0.22.9",
            ),
        )
        assertTrue(
            isNewerVersion(
                "1.0",
                installed = "0.99.9",
            ),
        )
        assertTrue(
            isNewerVersion(
                "0.22.0.1",
                installed = "0.22.0",
            ),
        )
        assertFalse(
            isNewerVersion(
                "0.22.0",
                installed = "0.22.0",
            ),
        )
        assertFalse(
            isNewerVersion(
                "0.22",
                installed = "0.22.0",
            ),
        )
        assertFalse(
            isNewerVersion(
                "0.21.9",
                installed = "0.22.0",
            ),
        )
    }

    private fun releases(vararg abis: String) = GitHubReleases(
        url = server.url("/latest").toString(),
        abis = abis.toList(),
    )

    private fun update(sha256: String) = AppUpdate(
        versionName = "0.23.0",
        notes = "",
        url = server.url("/file.apk").toString(),
        size = apk.size.toLong(),
        sha256 = sha256,
    )

    private fun sha256(bytes: ByteArray) =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    private companion object {
        val RELEASE = """
            {
              "tag_name": "v0.23.0",
              "draft": false,
              "body": "- Faster\n- Smaller\n",
              "assets": [
                {"name": "xvplayer-v0.23.0-universal.apk", "size": 285000000, "digest": null,
                 "browser_download_url": "https://example.com/universal"},
                {"name": "xvplayer-v0.23.0-x86_64.apk", "size": 90000000,
                 "browser_download_url": "https://example.com/x86_64"},
                {"name": "xvplayer-v0.23.0-arm64-v8a.apk", "size": 78000000, "digest": "sha256:abc123",
                 "browser_download_url": "https://example.com/arm64"}
              ]
            }
        """.trimIndent()
    }
}
