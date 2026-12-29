package dev.xvcore

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.videolan.libvlc.interfaces.IMedia

class XvVlcTracksTest {
    @Test
    fun quarterTurnsSwapTheSides() {
        assertEquals(
            XvVideoSize(
                1920,
                1080,
                1f,
                rotated = false,
            ),
            XvVlcTracks.shownSize(
                1920,
                1080,
                1,
                1,
                orientation = 0,
            ),
        )
        assertEquals(
            XvVideoSize(
                1080,
                1920,
                1f,
                rotated = true,
            ),
            XvVlcTracks.shownSize(
                1920,
                1080,
                0,
                0,
                orientation = 6,
            ),
        )
    }

    @Test
    fun pixelShapeFollowsTheRotation() {
        assertEquals(
            2f,
            XvVlcTracks.shownSize(
                720,
                576,
                2,
                1,
                0,
            )!!.pixelRatio,
            0f,
        )
        assertEquals(
            0.5f,
            XvVlcTracks.shownSize(
                720,
                576,
                2,
                1,
                5,
            )!!.pixelRatio,
            0f,
        )
        assertNull(
            XvVlcTracks.shownSize(
                0,
                0,
                1,
                1,
                0,
            ),
        )
    }

    @Test
    fun readsFourLetterCodes() {
        assertEquals(
            "h264",
            XvVlcTracks.fourcc(0x34363268),
        )
        assertEquals(
            "a52",
            XvVlcTracks.fourcc(0x20323561),
        )
    }

    @Test
    fun matchesDetailsByNumber() {
        val details = listOf(
            audio(1),
            audio(2),
        )

        assertEquals(
            listOf(
                2,
                1,
                null,
            ),
            XvVlcTracks.match(
                listOf(
                    2,
                    1,
                    9,
                ),
                details,
            ).map { it?.id },
        )
    }

    @Test
    fun matchesBroadcastDetailsByOrder() {
        val details = listOf(
            audio(1),
            audio(2),
        )

        assertEquals(
            listOf(
                1,
                2,
                null,
            ),
            XvVlcTracks.match(
                listOf(
                    257,
                    258,
                    259,
                ),
                details,
            ).map { it?.id },
        )
    }

    private fun audio(id: Int) = IMedia.AudioTrack(
        "mpga",
        "mpga",
        0,
        id,
        0,
        0,
        0,
        "eng",
        null,
        2,
        48_000,
    )
}
