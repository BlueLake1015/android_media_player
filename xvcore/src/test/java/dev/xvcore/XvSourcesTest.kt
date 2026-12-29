package dev.xvcore

import android.net.Uri
import androidx.media3.datasource.ByteArrayDataSource
import androidx.media3.datasource.DataSource
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class XvSourcesTest {
    private val bridge = XvMediaBridge(DataSource.Factory { ByteArrayDataSource(ByteArray(1)) })
    private val sources = XvSources(
        RuntimeEnvironment.getApplication(),
        bridge,
        setOf(
            "smb",
            "webdav",
        ),
    )

    @After
    fun tearDown() = bridge.close()

    private fun address(uri: String, headers: Map<String, String> = emptyMap()) = (
        sources.resolve(
            Uri.parse(uri),
            headers,
        ) as XvSource.Address
        ).uri.toString()

    @Test
    fun givesStreamsToLibVlcUnchanged() {
        listOf(
            "https://example.com/live.m3u8?token=a%2Fb&x=1",
            "rtsp://user:secret@camera.local:554/stream1",
            "rtmps://example.com/app/key",
            "srt://example.com:9000?mode=caller",
            "udp://@239.0.0.1:1234",
            "nfs://server/export/film.mkv",
            "mmsh://example.com/radio",
            "somethingnew://example.com/stream",
        ).forEach {
            assertEquals(
                it,
                address(it),
            )
        }
    }

    @Test
    fun usesTheAppForItsOwnConnections() {
        listOf(
            "smb://server/share/film.mkv?cid=3",
            "WEBDAV://server/film.mkv",
        ).forEach {
            assertTrue(
                address(it),
                address(it).startsWith("http://127.0.0.1:"),
            )
        }
    }

    @Test
    fun bridgesOnlyHeadersThatLibVlcCannotSend() {
        val uri = "https://example.com/film.mp4"

        assertEquals(
            uri,
            address(
                uri,
                mapOf(
                    "User-Agent" to "Test",
                    "Referer" to "a",
                ),
            ),
        )
        assertTrue(
            address(
                uri,
                mapOf("Cookie" to "a"),
            ).startsWith("http://127.0.0.1:"),
        )
    }

    @Test
    fun understandsPathsAndOtherNames() {
        assertEquals(
            "file:///sdcard/a%20b.mkv",
            address("/sdcard/a b.mkv"),
        )
        assertEquals(
            "http://example.com/a.m3u8",
            address("httplive://example.com/a.m3u8"),
        )
    }
}
