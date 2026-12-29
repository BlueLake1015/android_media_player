package dev.xvcore

import android.net.Uri
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class XvVlcOptionsTest {
    private val request = XvLoadRequest(
        uri = Uri.parse("file:///a.mkv"),
        startPositionMs = 61_005L,
        playWhenReady = false,
        rate = 1f,
        subtitles = emptyList(),
        audioLanguages = listOf(
            "en",
            "fr",
        ),
        subtitleLanguages = emptyList(),
        options = XvItemOptions(
            headers = mapOf("User-Agent" to "Test"),
            vlcOptions = listOf(":custom"),
        ),
    )

    @Test
    fun itemOptionsKeepMillisecondsAndPutCustomOptionsLast() {
        assertEquals(
            listOf(
                ":start-time=61.005",
                ":start-paused",
                ":audio-language=en,fr",
                ":sub-language=none",
                ":http-user-agent=Test",
                ":custom",
            ),
            XvVlcOptions.forMedia(request),
        )
    }

    @Test
    fun customInstanceOptionsOverrideDefaults() {
        val options = XvVlcOptions.forInstance(
            XvConfig(
                networkCachingMs = 300,
                vlcOptions = listOf("--network-caching=9"),
            ),
            audioSessionId = 0,
        )
        assertTrue("--network-caching=300" in options)
        assertEquals(
            "--network-caching=9",
            options.last(),
        )
        assertFalse(options.any { it.startsWith("--audiotrack-session-id") })
    }

    @Test
    fun largerTextUsesASmallerRelativeSize() {
        assertEquals(
            20,
            XvVlcOptions.relativeFontSize(5f),
        )
        assertEquals(
            10,
            XvVlcOptions.relativeFontSize(10f),
        )
        assertEquals(
            4,
            XvVlcOptions.relativeFontSize(900f),
        )
    }
}
