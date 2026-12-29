package dev.xvcore

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class XvFormatsTest {
    @Test
    fun recognisesMediaByExtension() {
        listOf(
            "film.mkv",
            "DISC.ISO",
            "VTS_01_1.VOB",
            "a.b.rmvb",
            "song.flac",
        ).forEach {
            assertTrue(
                it,
                XvFormats.isMediaFile(it),
            )
        }
        listOf(
            "notes.txt",
            "photo.jpg",
            "mkv",
            "",
        ).forEach {
            assertFalse(
                it,
                XvFormats.isMediaFile(it),
            )
        }
        assertTrue(XvFormats.isAudioFile("song.flac"))
        assertFalse(XvFormats.isAudioFile("film.mkv"))
    }
}
