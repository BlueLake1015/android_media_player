package dev.xvcore

import android.net.Uri
import androidx.media3.datasource.ByteArrayDataSource
import androidx.media3.datasource.DataSource
import java.net.HttpURLConnection
import java.net.URL
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class XvMediaBridgeTest {
    private val content = ByteArray(300_000) { (it * 31).toByte() }
    private val bridge = XvMediaBridge(DataSource.Factory { ByteArrayDataSource(content) })
    private val source = Uri.parse("content://media/movie one.srt")

    @After
    fun tearDown() = bridge.close()

    private fun request(uri: Uri, range: String? = null) =
        (URL(uri.toString()).openConnection() as HttpURLConnection).apply {
            range?.let {
                setRequestProperty(
                    "Range",
                    it,
                )
            }
        }

    @Test
    fun servesTheWholeFileUnderItsOwnName() {
        val uri = bridge.publish(
            source,
            emptyMap(),
        )
        val connection = request(uri)

        assertEquals(
            "movie one.srt",
            uri.lastPathSegment,
        )
        assertEquals(
            "127.0.0.1",
            uri.host,
        )
        assertEquals(
            200,
            connection.responseCode,
        )
        assertArrayEquals(
            content,
            connection.inputStream.readBytes(),
        )
    }

    @Test
    fun seeksWithRangeRequests() {
        val connection = request(
            bridge.publish(
                source,
                emptyMap(),
            ),
            "bytes=299990-",
        )

        assertEquals(
            206,
            connection.responseCode,
        )
        assertEquals(
            "bytes 299990-299999/300000",
            connection.getHeaderField("Content-Range"),
        )
        assertArrayEquals(
            content.copyOfRange(
                299_990,
                300_000,
            ),
            connection.inputStream.readBytes(),
        )
    }

    @Test
    fun rejectsUnknownAndExpiredAddresses() {
        val uri = bridge.publish(
            source,
            emptyMap(),
        )
        val guessed = uri.buildUpon().path("/0000/movie.srt").build()
        assertEquals(
            404,
            request(guessed).responseCode,
        )

        bridge.unpublishAll()
        assertEquals(
            404,
            request(uri).responseCode,
        )
        assertTrue(
            bridge.publish(
                source,
                emptyMap(),
            ) != uri,
        )
    }
}
