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

class UpdateEndpointTest {
    @get:Rule
    val server = MockWebServer()

    @get:Rule
    val folder = TemporaryFolder()

    private val apk = ByteArray(200_000) { it.toByte() }

    @Test
    fun `picks the file for the first supported processor`() = runBlocking {
        server.enqueue(MockResponse().setBody(VERSION))

        val update = endpoint(
            "riscv64",
            "arm64-v8a",
            "armeabi-v7a",
        ).latest()

        assertEquals(
            AppUpdate(
                versionCode = 80,
                versionName = "0.23.0",
                notes = "- Faster\n- Smaller",
                url = server.url("/player/arm64.apk").toString(),
                size = 78_000_000,
                sha256 = "abc123",
            ),
            update,
        )
    }

    @Test
    fun `falls back to the universal file, which can be on another server`() = runBlocking {
        server.enqueue(MockResponse().setBody(VERSION))

        assertEquals(
            "https://example.com/all.apk",
            endpoint("x86").latest()?.url,
        )
    }

    @Test
    fun `no file for this processor is no update`() = runBlocking {
        server.enqueue(
            MockResponse().setBody(
                VERSION.replace(
                    "universal",
                    "mips",
                ),
            ),
        )

        assertNull(endpoint("x86").latest())
    }

    @Test
    fun `a server error or an unexpected answer is a failure`() {
        server.enqueue(MockResponse().setResponseCode(403))
        server.enqueue(MockResponse().setBody("<html>"))
        server.enqueue(MockResponse().setBody("{}"))

        repeat(3) {
            assertThrows(IOException::class.java) {
                runBlocking { endpoint("arm64-v8a").latest() }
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

        endpoint().download(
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
                    endpoint().download(
                        update(sha256 = sha256(apk)),
                        target,
                    ) {}
                }
            }
            assertFalse(target.exists())
        }
    }

    private fun endpoint(vararg abis: String) = UpdateEndpoint(
        url = server.url("/player/update.json").toString(),
        abis = abis.toList(),
    )

    private fun update(sha256: String) = AppUpdate(
        versionCode = 80,
        versionName = "0.23.0",
        notes = "",
        url = server.url("/file.apk").toString(),
        size = apk.size.toLong(),
        sha256 = sha256,
    )

    private fun sha256(bytes: ByteArray) =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    private companion object {
        val VERSION = """
            {
              "versionCode": 80,
              "versionName": "0.23.0",
              "notes": "- Faster\n- Smaller\n",
              "files": {
                "universal": {"url": "https://example.com/all.apk", "size": 285000000, "sha256": "def456"},
                "armeabi-v7a": {"url": "arm.apk", "size": 62000000, "sha256": "789abc"},
                "arm64-v8a": {"url": "arm64.apk", "size": 78000000, "sha256": "abc123"}
              }
            }
        """.trimIndent()
    }
}
