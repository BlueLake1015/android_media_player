package dev.xvcore

import org.videolan.libvlc.Media
import org.videolan.libvlc.MediaPlayer
import org.videolan.libvlc.interfaces.IMedia

/** The picture as shown: rotation is applied, and [pixelRatio] is the shape of its pixels. */
internal data class XvVideoSize(
    val width: Int,
    val height: Int,
    val pixelRatio: Float,
    val rotated: Boolean,
)

/** Reads the current tracks from libVLC. */
internal object XvVlcTracks {
    const val DISABLED = -1

    /**
     * [Media] reads its tracks once and keeps that copy, but broadcasts and DVD video only reveal
     * theirs during playback. This asks libVLC again every time.
     */
    private val readTracks = runCatching {
        Media::class.java.getDeclaredMethod("nativeGetTracks").apply { isAccessible = true }
    }.getOrNull()

    private fun currentTracks(media: IMedia): List<IMedia.Track> {
        val fresh = runCatching { readTracks?.invoke(media) as? Array<*> }.getOrNull()
        return fresh?.filterIsInstance<IMedia.Track>()
            ?: (0 until media.trackCount).mapNotNull(media::getTrack)
    }

    fun read(player: MediaPlayer, media: IMedia, request: XvLoadRequest): List<XvTrack> {
        val details = currentTracks(media)
        val video = list(
            player.videoTracks,
            player.videoTrack,
            details,
            XvTrack.Type.VIDEO,
            0,
        )
        // Leaving the app turns the video off in libVLC, but it is still the chosen track.
        val shownVideo = if (video.isNotEmpty() && video.none { it.selected }) {
            listOf(video.first().copy(selected = true)) + video.drop(1)
        } else {
            video
        }
        return shownVideo +
            list(
                player.audioTracks,
                player.audioTrack,
                details,
                XvTrack.Type.AUDIO,
                request.options.externalAudio.size,
            ) +
            list(
                player.spuTracks,
                player.spuTrack,
                details,
                XvTrack.Type.TEXT,
                request.subtitles.size,
            )
    }

    fun videoSize(media: IMedia, selectedId: Int): XvVideoSize? {
        val tracks = currentTracks(media)
            .filterIsInstance<IMedia.VideoTrack>()
        val track = tracks.firstOrNull { it.id == selectedId } ?: tracks.firstOrNull()
        return track?.let {
            shownSize(
                it.width,
                it.height,
                it.sarNum,
                it.sarDen,
                it.orientation,
            )
        }
    }

    internal fun shownSize(
        width: Int,
        height: Int,
        sarNum: Int,
        sarDen: Int,
        orientation: Int,
    ): XvVideoSize? {
        if (width <= 0 || height <= 0) return null
        val ratio = if (sarNum > 0 && sarDen > 0) sarNum.toFloat() / sarDen else 1f
        // The orientations from LeftTop on are quarter turns.
        return if (orientation >= IMedia.VideoTrack.Orientation.LeftTop) {
            XvVideoSize(
                height,
                width,
                1f / ratio,
                rotated = true,
            )
        } else {
            XvVideoSize(
                width,
                height,
                ratio,
                rotated = false,
            )
        }
    }

    /** libVLC lists external files after the tracks of the main file, in the order added. */
    private fun list(
        descriptions: Array<MediaPlayer.TrackDescription>?,
        selectedId: Int,
        details: List<IMedia.Track>,
        type: XvTrack.Type,
        externalCount: Int,
    ): List<XvTrack> {
        val found = descriptions.orEmpty().filter { it.id != DISABLED }
        val matched = match(
            found.map { it.id },
            details.filter { it.type == type.vlcType },
        )
        val firstExternal = (found.size - externalCount).coerceAtLeast(0)
        return found.mapIndexed { position, description ->
            val detail = matched[position]
            val external = (position - firstExternal)
                .takeIf { externalCount > 0 && position >= firstExternal }
            describe(
                description,
                detail,
                type,
                external,
            )
                .copy(selected = description.id == selectedId)
        }
    }

    /**
     * Finds the details for each listed track. Broadcasts number their tracks differently in the
     * two places, and then only the order tells which is which.
     */
    internal fun match(ids: List<Int>, details: List<IMedia.Track>): List<IMedia.Track?> {
        val byId = details.associateBy { it.id }
        return if (ids.any(byId::containsKey)) {
            ids.map(byId::get)
        } else {
            ids.indices.map(details::getOrNull)
        }
    }

    private val XvTrack.Type.vlcType: Int
        get() = when (this) {
            XvTrack.Type.VIDEO -> IMedia.Track.Type.Video
            XvTrack.Type.AUDIO -> IMedia.Track.Type.Audio
            XvTrack.Type.TEXT -> IMedia.Track.Type.Text
        }

    private fun describe(
        description: MediaPlayer.TrackDescription,
        detail: IMedia.Track?,
        type: XvTrack.Type,
        externalIndex: Int?,
    ): XvTrack {
        val base = XvTrack(
            id = description.id,
            type = type,
            selected = false,
            codec = detail?.let { fourcc(it.fourcc) },
            label = detail?.description,
            language = detail?.language,
            externalIndex = externalIndex,
            bitRate = detail?.bitrate ?: 0,
        )
        return when (detail) {
            is IMedia.VideoTrack -> base.copy(
                width = detail.width,
                height = detail.height,
                frameRate = if (detail.frameRateDen > 0) {
                    detail.frameRateNum.toFloat() / detail.frameRateDen
                } else {
                    0f
                },
            )

            is IMedia.AudioTrack -> base.copy(
                channels = detail.channels,
                sampleRate = detail.rate,
            )

            else -> base
        }
    }

    fun fourcc(value: Int): String =
        CharArray(4) { (value shr (8 * it) and 0xff).toChar() }.concatToString().trim()
}
