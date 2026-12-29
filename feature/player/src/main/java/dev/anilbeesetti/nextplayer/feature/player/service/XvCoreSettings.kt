package dev.anilbeesetti.nextplayer.feature.player.service

import android.content.Context
import android.graphics.Color
import android.view.accessibility.CaptioningManager
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import dev.anilbeesetti.nextplayer.core.model.Font
import dev.anilbeesetti.nextplayer.core.model.PlayerPreferences
import dev.anilbeesetti.nextplayer.feature.player.extensions.externalAudio
import dev.anilbeesetti.nextplayer.feature.player.extensions.videoDecoderMode
import dev.anilbeesetti.nextplayer.feature.player.model.DecoderMode
import dev.anilbeesetti.nextplayer.feature.player.utils.apiHeaders
import dev.xvcore.XvConfig
import dev.xvcore.XvItemOptions
import dev.xvcore.XvSubtitleStyle

/** Per-item settings for XvCore, read when an item is loaded. */
internal fun xvItemOptions(item: MediaItem) = XvItemOptions(
    decoderMode = (item.mediaMetadata.videoDecoderMode ?: DecoderMode.AUTO).xvMode,
    headers = item.apiHeaders,
    externalAudio = item.mediaMetadata.externalAudio,
)

/** The app settings that XvCore handles. Add your own libVLC options here. */
@UnstableApi
internal fun PlayerPreferences.toXvConfig(context: Context): XvConfig {
    val captions = context.getSystemService(CaptioningManager::class.java)
    val style = XvSubtitleStyle(
        sizePercent = subtitleSizePercent(
            textSizeSp = subtitleTextSize,
            shortestScreenDp = context.resources.configuration.smallestScreenWidthDp,
        ),
        bold = subtitleTextBold,
        fontFamily = subtitleFont.family,
        showBackground = subtitleBackground,
        applyEmbeddedStyles = applyEmbeddedStyles,
    )
    if (!useSystemCaptionStyle || captions == null) return XvConfig(subtitleStyle = style)
    val system = captions.userStyle
    return XvConfig(
        subtitleStyle = style.copy(
            sizePercent = style.sizePercent * captions.fontScale,
            color = if (system.hasForegroundColor()) system.foregroundColor else Color.WHITE,
            showBackground = system.hasBackgroundColor() &&
                Color.alpha(system.backgroundColor) > 0,
        ),
    )
}

/** The app stores a text size; libVLC wants a share of the picture height. */
internal fun subtitleSizePercent(textSizeSp: Int, shortestScreenDp: Int): Float =
    100f * textSizeSp / shortestScreenDp.coerceAtLeast(1)

private val Font.family: String?
    get() = when (this) {
        Font.DEFAULT -> null
        Font.MONOSPACE -> "monospace"
        Font.SANS_SERIF -> "sans-serif"
        Font.SERIF -> "serif"
    }
