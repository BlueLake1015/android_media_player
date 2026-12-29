package dev.xvcore

import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.Label
import androidx.media3.common.MediaItem
import androidx.media3.common.Metadata
import androidx.media3.common.MimeTypes
import androidx.media3.common.TrackGroup
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.metadata.Chapter

/** Describes libVLC tracks with Media3 types. */
@UnstableApi
internal object XvTracks {
    /** Format ids are `source:track`. Source 0 is the file itself, 1 the first external file. */
    fun trackId(formatId: String): Int? = formatId.substringAfter(
        ':',
        "",
    ).toIntOrNull()

    fun toMedia3(tracks: List<XvTrack>, item: MediaItem, chapters: List<XvChapter>): Tracks {
        val metadata = chapters.takeIf { it.isNotEmpty() }?.let { list ->
            Metadata(
                list.map { chapter ->
                    Chapter.Builder()
                        .setStartTimeMs(chapter.startMs)
                        .setEndTimeMs(
                            if (chapter.durationMs > 0) {
                                chapter.startMs + chapter.durationMs
                            } else {
                                C.TIME_UNSET
                            },
                        )
                        .setTitle(
                            chapter.title?.let {
                                Label(
                                    null,
                                    it,
                                )
                            },
                        )
                        .build()
                },
            )
        }
        return Tracks(
            tracks.sortedBy { it.type }.mapIndexed { position, track ->
                // Chapters belong to the file, and Media3 reads them from the first track.
                val format = track.toFormat(
                    item,
                    metadata.takeIf { position == 0 },
                )
                Tracks.Group(
                    TrackGroup(
                        "${track.type}:${track.id}",
                        format,
                    ),
                    false,
                    intArrayOf(C.FORMAT_HANDLED),
                    booleanArrayOf(track.selected),
                )
            },
        )
    }

    private fun XvTrack.toFormat(item: MediaItem, metadata: Metadata?): Format {
        val subtitle = externalIndex?.takeIf { type == XvTrack.Type.TEXT }
            ?.let { item.localConfiguration?.subtitleConfigurations?.getOrNull(it) }
        val builder = Format.Builder()
            .setId("${externalIndex?.plus(1) ?: 0}:$id")
            .setLabel(subtitle?.label ?: label)
            .setLanguage(subtitle?.language ?: language)
            .setSampleMimeType(subtitle?.mimeType ?: mimeType())
            .setMetadata(metadata)
        if (bitRate > 0) builder.setAverageBitrate(bitRate)
        if (width > 0 && height > 0) builder.setWidth(width).setHeight(height)
        if (frameRate > 0) builder.setFrameRate(frameRate)
        if (channels > 0) builder.setChannelCount(channels)
        if (sampleRate > 0) builder.setSampleRate(sampleRate)
        return builder.setRotationDegrees(rotation).build()
    }

    private fun XvTrack.mimeType(): String {
        val fourcc = codec?.trim()?.lowercase()
        return CODECS[fourcc] ?: when (type) {
            XvTrack.Type.VIDEO -> "video/x-${fourcc ?: "unknown"}"
            XvTrack.Type.AUDIO -> "audio/x-${fourcc ?: "unknown"}"
            XvTrack.Type.TEXT -> "text/x-${fourcc ?: "unknown"}"
        }
    }

    // libVLC FourCCs.
    private val CODECS = mapOf(
        "h264" to MimeTypes.VIDEO_H264,
        "avc1" to MimeTypes.VIDEO_H264,
        "hevc" to MimeTypes.VIDEO_H265,
        "hvc1" to MimeTypes.VIDEO_H265,
        "hev1" to MimeTypes.VIDEO_H265,
        "av01" to MimeTypes.VIDEO_AV1,
        "vp80" to MimeTypes.VIDEO_VP8,
        "vp90" to MimeTypes.VIDEO_VP9,
        "mp4v" to MimeTypes.VIDEO_MP4V,
        "mpgv" to MimeTypes.VIDEO_MPEG2,
        "h263" to MimeTypes.VIDEO_H263,
        "mp4a" to MimeTypes.AUDIO_AAC,
        "mpga" to MimeTypes.AUDIO_MPEG,
        "mp3" to MimeTypes.AUDIO_MPEG,
        "a52" to MimeTypes.AUDIO_AC3,
        "eac3" to MimeTypes.AUDIO_E_AC3,
        "dts" to MimeTypes.AUDIO_DTS,
        "trhd" to MimeTypes.AUDIO_TRUEHD,
        "opus" to MimeTypes.AUDIO_OPUS,
        "vorb" to MimeTypes.AUDIO_VORBIS,
        "flac" to MimeTypes.AUDIO_FLAC,
        "alac" to MimeTypes.AUDIO_ALAC,
        "subt" to MimeTypes.APPLICATION_SUBRIP,
        "ssa" to MimeTypes.TEXT_SSA,
        "wvtt" to MimeTypes.TEXT_VTT,
        "tx3g" to MimeTypes.APPLICATION_TX3G,
        "spu" to MimeTypes.APPLICATION_VOBSUB,
        "bdpg" to MimeTypes.APPLICATION_PGS,
        "dvbs" to MimeTypes.APPLICATION_DVBSUBS,
    )
}
