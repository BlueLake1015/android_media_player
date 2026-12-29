package dev.anilbeesetti.nextplayer.feature.player.service

import android.os.Bundle
import dev.anilbeesetti.nextplayer.feature.player.model.DecoderMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(
    manifest = Config.NONE,
    sdk = [28],
)
class DecoderServiceStateTest {
    @Test
    fun legacySoftwareModeUsesSystemDecoding() {
        val key = CustomCommands.VIDEO_DECODER_MODE_KEY
        val extras = Bundle().apply {
            putString(
                key,
                "SOFTWARE",
            )
        }
        assertEquals(
            DecoderMode.HARDWARE,
            extras.decoderMode(key),
        )
    }

    @Test
    fun extrasCarryTheActiveVideoMode() {
        val key = CustomCommands.VIDEO_DECODER_MODE_KEY
        val extras = Bundle().apply {
            putString(
                key,
                DecoderMode.FFMPEG.name,
            )
        }
        assertEquals(
            DecoderMode.FFMPEG,
            extras.decoderServiceState().videoMode,
        )

        extras.putString(
            key,
            "invalid",
        )
        assertNull(extras.decoderServiceState().videoMode)
    }
}
