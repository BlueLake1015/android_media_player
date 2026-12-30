package dev.xvcore

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.graphics.Color
import android.graphics.SurfaceTexture
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.view.Surface
import androidx.core.content.edit
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.extractor.metadata.Chapter
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.concurrent.thread
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Runs the real libVLC and FFmpeg libraries on a device. */
@RunWith(AndroidJUnit4::class)
class XvCoreDeviceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private var options = XvItemOptions()
    private var player: XvPlayer? = null
    private val texture = SurfaceTexture(false).apply {
        setDefaultBufferSize(
            320,
            180,
        )
    }
    private val surface = Surface(texture)

    @After
    fun tearDown() {
        onMain { player?.release() }
        surface.release()
        texture.release()
    }

    private fun <T> onMain(block: () -> T): T {
        var result: Result<T>? = null
        instrumentation.runOnMainSync { result = runCatching(block) }
        return result!!.getOrThrow()
    }

    private fun waitUntil(what: String, timeoutMs: Long = 20_000L, condition: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        while (!onMain(condition)) {
            onMain { player?.playerError }?.let {
                throw AssertionError(
                    "Error before $what",
                    it,
                )
            }
            if (SystemClock.elapsedRealtime() > deadline) {
                val state = onMain { "${player?.playbackState} at ${player?.currentPosition}" }
                throw AssertionError("Timed out waiting for $what, state $state")
            }
            SystemClock.sleep(50)
        }
    }

    private fun asset(name: String): File = File(
        context.cacheDir,
        name,
    ).also { file ->
        instrumentation.context.assets.open(name).use { input ->
            file.outputStream().use(input::copyTo)
        }
    }

    private fun item(name: String) = MediaItem.Builder()
        .setMediaId(name)
        .setUri(Uri.fromFile(asset(name)))
        .build()

    private fun open(
        vararg items: MediaItem,
        positionMs: Long = 0L,
        play: Boolean = true,
        sources: DataSource.Factory = DefaultDataSource.Factory(context),
    ): XvPlayer = onMain {
        XvPlayer.Builder(context)
            .setDataSourceFactory(
                sources,
                setOf("smb"),
            )
            .setItemOptionsProvider { options }
            .setHandleAudioFocus(false)
            .build()
            .also {
                player = it
                it.setVideoSurface(surface)
                it.setMediaItems(
                    items.toList(),
                    0,
                    positionMs,
                )
                it.playWhenReady = play
                it.prepare()
            }
    }

    private fun XvPlayer.groups(type: Int) = currentTracks.groups.filter { it.type == type }

    @Test
    fun ffmpegReadsStreams() {
        val info = XvMediaInfo.read(
            context,
            Uri.fromFile(asset("tracks.mkv")),
        )!!

        assertTrue(
            info.format,
            info.format.contains("Matroska"),
        )
        assertEquals(
            12_000.0,
            info.durationMs.toDouble(),
            200.0,
        )
        assertEquals(
            320,
            info.videoStream?.frameWidth,
        )
        assertEquals(
            180,
            info.videoStream?.frameHeight,
        )
        assertEquals(
            25.0,
            info.videoStream!!.frameRate,
            0.01,
        )
        assertEquals(
            listOf(
                "eng",
                "fra",
            ),
            info.audioStreams.map { it.language },
        )
        assertEquals(
            "Stereo",
            info.audioStreams[0].title,
        )
        assertEquals(
            listOf(
                "eng",
                "fra",
            ),
            info.subtitleStreams.map { it.language },
        )
    }

    @Test
    fun ffmpegRejectsFilesThatAreNotMedia() {
        val junk = File(
            context.cacheDir,
            "junk.mkv",
        ).apply { writeBytes(ByteArray(5_000) { 7 }) }
        assertNull(
            XvMediaInfo.read(
                context,
                Uri.fromFile(junk),
            ),
        )
        assertNull(
            XvMediaInfo.read(
                context,
                Uri.parse("file:///missing.mkv"),
            ),
        )
    }

    @Test
    fun thumbnailsFollowRotationAndTime() {
        XvFrameGrabber().use { grabber ->
            grabber.setDataSource(asset("rotated.mp4").path)
            val frame = grabber.frameAt(0L)!!
            assertEquals(
                180 to 320,
                frame.width to frame.height,
            )
        }
        XvFrameGrabber().use { grabber ->
            grabber.setDataSource(asset("tracks.mkv").path)
            val first = grabber.frameAt(0L)!!
            val later = grabber.frameAt(8_000_000L)!!
            assertEquals(
                320 to 180,
                first.width to first.height,
            )
            assertTrue(
                "Frames should differ",
                !first.sameAs(later),
            )
            val pixels = IntArray(320 * 180)
            first.getPixels(
                pixels,
                0,
                320,
                0,
                0,
                320,
                180,
            )
            assertTrue(
                "Frame has no picture",
                pixels.toSet().size > 50,
            )
            assertTrue(pixels.all { Color.alpha(it) == 255 })
        }
    }

    @Test
    fun widePixelsAreStretchedInThumbnails() {
        XvFrameGrabber().use { grabber ->
            grabber.setDataSource(asset("mpeg2.ts").path)
            val frame = grabber.frameAt(1_000_000L)!!
            assertEquals(
                16.0 / 9,
                frame.width.toDouble() / frame.height,
                0.02,
            )
        }
    }

    @Test
    fun playsVideoAndReportsTracksAndChapters() {
        val player = open(item("tracks.mkv"))
        waitUntil("playback") { player.isPlaying && player.currentPosition > 500 }
        waitUntil("tracks") { player.groups(C.TRACK_TYPE_TEXT).size == 2 }

        onMain {
            assertEquals(
                12_000.0,
                player.duration.toDouble(),
                200.0,
            )
            assertEquals(
                MimeTypes.VIDEO_H264,
                player.groups(C.TRACK_TYPE_VIDEO)[0].getTrackFormat(0).sampleMimeType,
            )
            val audio = player.groups(C.TRACK_TYPE_AUDIO)
            assertEquals(
                2,
                audio.size,
            )
            assertTrue(audio[0].isSelected)
            assertEquals(
                "en",
                audio[0].getTrackFormat(0).language,
            )
            assertEquals(
                MimeTypes.AUDIO_AC3,
                audio[1].getTrackFormat(0).sampleMimeType,
            )
            assertTrue(
                "Subtitles should start off",
                player.groups(C.TRACK_TYPE_TEXT).none { it.isSelected },
            )
            val chapters = player.currentTracks.groups[0].getTrackFormat(0).metadata
                ?.getEntriesOfType(Chapter::class.java).orEmpty()
            assertEquals(
                listOf(
                    0L,
                    5_000L,
                ),
                chapters.map { it.startTimeMs },
            )
            assertEquals(
                "Main part",
                chapters[1].title?.value,
            )
        }
        waitUntil("video size") { player.videoSize.width == 320 && player.videoSize.height == 180 }
        waitUntil("frames") { (player.stats?.displayedFrames ?: 0) > 5 }
    }

    /** AUTO and HARDWARE_COPY use the device's AV1 decoder if it has one in hardware. */
    @Test
    fun playsAv1InEveryDecoderMode() {
        val player = open()
        XvDecoderMode.entries.forEach { mode ->
            options = XvItemOptions(decoderMode = mode)
            onMain { player.setMediaItem(item("av1.mp4")) }
            waitUntil("playback with $mode") { player.isPlaying && player.currentPosition > 1_000L }
            waitUntil("frames with $mode") { (player.stats?.displayedFrames ?: 0) > 5 }
        }
        onMain {
            assertEquals(
                MimeTypes.VIDEO_AV1,
                player.groups(C.TRACK_TYPE_VIDEO)[0].getTrackFormat(0).sampleMimeType,
            )
        }
    }

    @Test
    fun switchesAudioAndSubtitles() {
        val player = open(item("tracks.mkv"))
        waitUntil("tracks") { player.groups(C.TRACK_TYPE_TEXT).size == 2 }

        for (type in listOf(
            C.TRACK_TYPE_AUDIO,
            C.TRACK_TYPE_TEXT,
        )) {
            onMain {
                player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
                    .setOverrideForType(
                        TrackSelectionOverride(
                            player.groups(type)[1].mediaTrackGroup,
                            0,
                        ),
                    )
                    .build()
            }
            waitUntil("second track of type $type") { player.groups(type)[1].isSelected }
        }
        onMain {
            player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
                .setTrackTypeDisabled(
                    C.TRACK_TYPE_TEXT,
                    true,
                )
                .build()
        }
        waitUntil("subtitles off") { player.groups(C.TRACK_TYPE_TEXT).none { it.isSelected } }
    }

    @Test
    fun startsPausedAtAPositionThenSeeks() {
        val player = open(
            item("tracks.mkv"),
            positionMs = 6_000L,
            play = false,
        )
        waitUntil("ready") { player.playbackState == Player.STATE_READY }
        SystemClock.sleep(1_000)
        onMain {
            assertEquals(
                6_000.0,
                player.currentPosition.toDouble(),
                300.0,
            )
            player.seekTo(9_000L)
            player.play()
        }
        waitUntil("position after seek") { player.currentPosition > 9_300L }
    }

    @Test
    fun playsAPlaylistToTheEnd() {
        val player = open(
            item("mpeg2.ts"),
            item("rotated.mp4"),
        )
        waitUntil("broadcast size") { player.videoSize.width == 320 }
        waitUntil("broadcast codec") {
            player.groups(C.TRACK_TYPE_VIDEO).firstOrNull()?.getTrackFormat(0)?.sampleMimeType ==
                MimeTypes.VIDEO_MPEG2
        }
        waitUntil("second item") { player.currentMediaItemIndex == 1 }
        waitUntil("rotated size") { player.videoSize.height > player.videoSize.width }
        waitUntil("end") { player.playbackState == Player.STATE_ENDED }
    }

    @Test
    fun loadsExternalSubtitlesAndAudio() {
        options = XvItemOptions(externalAudio = listOf(Uri.fromFile(asset("ext.m4a"))))
        val subtitle = MediaItem.SubtitleConfiguration.Builder(Uri.fromFile(asset("ext.srt")))
            .setMimeType(MimeTypes.APPLICATION_SUBRIP)
            .setLabel("My subtitles")
            .setSelectionFlags(C.SELECTION_FLAG_DEFAULT)
            .build()
        val video = item("tracks.mkv").buildUpon()
            .setSubtitleConfigurations(listOf(subtitle))
            .build()
        val player = open(video)
        waitUntil("external subtitle") { player.groups(C.TRACK_TYPE_TEXT).size == 3 }
        waitUntil("selected subtitle") { player.groups(C.TRACK_TYPE_TEXT)[2].isSelected }
        waitUntil("external audio") { player.groups(C.TRACK_TYPE_AUDIO).size == 3 }

        onMain {
            val text = player.groups(C.TRACK_TYPE_TEXT)[2].getTrackFormat(0)
            assertEquals(
                "My subtitles",
                text.label,
            )
            assertTrue(
                text.id,
                text.id!!.startsWith("1:"),
            )
            assertTrue(
                player.groups(C.TRACK_TYPE_AUDIO)[2].getTrackFormat(0).id!!.startsWith("1:"),
            )
        }
    }

    @Test
    fun playsThroughAMedia3DataSource() {
        val file = asset("tracks.mkv")
        // The same route the app uses for content:// files and network shares.
        val sources = DataSource.Factory {
            val source = DefaultDataSource.Factory(context).createDataSource()
            object : DataSource by source {
                override fun open(dataSpec: androidx.media3.datasource.DataSpec) =
                    source.open(dataSpec.withUri(Uri.fromFile(file)))
            }
        }
        val remote = MediaItem.fromUri("smb://server/share/tracks.mkv")
        val player = open(
            remote,
            sources = sources,
        )
        waitUntil("playback") { player.currentPosition > 500 }
        onMain { player.seekTo(9_000L) }
        waitUntil("seek") { player.currentPosition in 9_100L..11_900L }
    }

    @Test
    fun playsEveryKindOfPlaylistFile() {
        val video = asset("rotated.mp4")
        val sound = asset("ext.m4a")
        val lists = mapOf(
            "list.m3u" to "#EXTM3U\n#EXTINF:3,First\n${video.name}\n#EXTINF:12,Second\n$sound\n",
            "list.pls" to "[playlist]\nFile1=$video\nTitle1=First\nFile2=$sound\n" +
                "Title2=Second\nNumberOfEntries=2\nVersion=2\n",
            "list.xspf" to """<?xml version="1.0" encoding="UTF-8"?>
                <playlist version="1" xmlns="http://xspf.org/ns/0/"><trackList>
                <track><location>file://$video</location><title>First</title></track>
                <track><location>file://$sound</location><title>Second</title></track>
                </trackList></playlist>""",
            "list.asx" to """<asx version="3.0"><entry><title>First</title>
                <ref href="file://$video"/></entry><entry><title>Second</title>
                <ref href="file://$sound"/></entry></asx>""",
        )
        for ((name, text) in lists) {
            val file = File(
                context.cacheDir,
                name,
            ).apply { writeText(text) }
            val player = open(MediaItem.fromUri(Uri.fromFile(file)))
            waitUntil("$name to expand") { player.mediaItemCount == 2 }
            waitUntil("$name to play") { player.isPlaying && player.currentPosition > 0 }
            onMain {
                // libVLC numbers the titles of ASX entries.
                assertTrue(
                    name,
                    player.mediaMetadata.title.toString().endsWith("First"),
                )
                player.seekToNextMediaItem()
            }
            waitUntil("the second entry of $name") {
                player.isPlaying && player.duration in 11_000L..13_000L
            }
            onMain { player.release() }
        }
    }

    @Test
    fun playsAVideoInsideAZipArchive() {
        val archive = File(
            context.cacheDir,
            "films.zip",
        )
        ZipOutputStream(archive.outputStream()).use { zip ->
            zip.putNextEntry(ZipEntry("folder/tracks.mkv"))
            asset("tracks.mkv").inputStream().use { it.copyTo(zip) }
        }
        HandleProvider.handle = ParcelFileDescriptor.open(
            archive,
            ParcelFileDescriptor.MODE_READ_ONLY,
        )
        for (address in listOf(
            Uri.fromFile(archive),
            Uri.parse("content://dev.xvcore.test.handles/films"),
        )) {
            val player = open(MediaItem.fromUri(address))
            waitUntil("playback of $address") {
                player.isPlaying && player.currentPosition > 500 &&
                    player.duration in 11_000L..13_000L
            }
            onMain { player.release() }
            // Only the handle still reaches the archive.
            archive.delete()
        }
    }

    @Test
    fun opensFilesThatHaveNoReadablePath() {
        // A file that was deleted while open stands in for one that only a file handle reaches.
        val source = asset("tracks.mkv")
        val handle = ParcelFileDescriptor.open(
            source,
            ParcelFileDescriptor.MODE_READ_ONLY,
        )
        source.delete()
        HandleProvider.handle = handle
        val player = open(MediaItem.fromUri("content://dev.xvcore.test.handles/tracks"))
        waitUntil("playback") { player.isPlaying && player.currentPosition > 500 }
        onMain { player.seekTo(9_000L) }
        waitUntil("seek") { player.currentPosition in 9_100L..11_900L }
    }

    /** Hands out an open file, the way another app does through "Open with". */
    class HandleProvider : ContentProvider() {
        override fun onCreate() = true
        override fun openFile(uri: Uri, mode: String) = handle?.dup()
        override fun getType(uri: Uri): String? = null
        override fun insert(uri: Uri, values: ContentValues?): Uri? = null
        override fun delete(uri: Uri, where: String?, args: Array<String>?) = 0
        override fun update(uri: Uri, v: ContentValues?, w: String?, a: Array<String>?) = 0
        override fun query(
            uri: Uri,
            columns: Array<String>?,
            where: String?,
            args: Array<String>?,
            order: String?,
        ): Cursor? = null

        companion object {
            var handle: ParcelFileDescriptor? = null
        }
    }

    @Test
    fun reportsMissingFiles() {
        val player = open(MediaItem.fromUri("file:///sdcard/does-not-exist.mkv"))
        val deadline = SystemClock.elapsedRealtime() + 10_000
        while (onMain { player.playerError } == null && SystemClock.elapsedRealtime() < deadline) {
            SystemClock.sleep(50)
        }
        val error = onMain { player.playerError }
        assertNotNull(error)
        assertEquals(
            PlaybackException.ERROR_CODE_IO_UNSPECIFIED,
            error?.errorCode,
        )
    }

    @Test
    fun firstVideoAfterInstallationWaitsForOneFontList() {
        File(
            context.getDir(
                "vlc",
                Context.MODE_PRIVATE,
            ),
            ".cache",
        ).deleteRecursively()
        val stored = context.getSharedPreferences(
            "xvcore",
            Context.MODE_PRIVATE,
        )
        stored.edit(commit = true) { clear() }
        val prepared = thread { XvCore.prepare(context) }

        val player = open(item("tracks.mkv"))
        waitUntil(
            "the first picture",
            timeoutMs = 90_000L,
        ) { player.isPlaying && player.currentPosition > 300L }

        assertTrue(
            "The video started before the font list was ready",
            stored.contains("font_cache"),
        )
        prepared.join()
    }

    @Test
    fun aPlayerThatNeverStopsDoesNotFreezeTheApp() {
        val factory = DefaultDataSource.Factory(context)
        val engine = onMain {
            XvVlcEngine(
                context,
                XvConfig(),
                XvMediaBridge(factory),
                0,
                emptySet(),
            )
        }
        val player = onMain {
            XvPlayer.Builder(context).setEngine(engine).setHandleAudioFocus(false).build()
        }
        this.player = player
        onMain {
            player.setVideoSurface(surface)
            player.setMediaItem(item("tracks.mkv"))
            player.play()
            player.prepare()
        }
        waitUntil("playback") { player.isPlaying && player.currentPosition > 2_000L }

        val never = CountDownLatch(1)
        engine.holdSurface(never)
        val newTexture = SurfaceTexture(false)
        val newSurface = Surface(newTexture)
        val started = SystemClock.elapsedRealtime()
        onMain { player.setVideoSurface(newSurface) }
        val blockedMs = SystemClock.elapsedRealtime() - started

        assertTrue(
            "The main thread waited $blockedMs ms",
            blockedMs < 5_000L,
        )
        waitUntil("playback to carry on in a new player") {
            player.isPlaying && player.currentPosition > 3_000L
        }
        onMain { player.release() }
        never.countDown()
        newSurface.release()
        newTexture.release()
    }

    @Test
    fun survivesQuickSkippingSettingsChangesAndRelease() {
        val player = open(
            item("tracks.mkv"),
            item("mpeg2.ts"),
            item("rotated.mp4"),
        )
        repeat(8) { round ->
            onMain {
                player.seekTo(
                    round % 3,
                    1_000L,
                )
            }
            SystemClock.sleep(40)
        }
        onMain {
            player.setConfig(XvConfig(subtitleStyle = XvSubtitleStyle(sizePercent = 8f)))
            player.setVideoSurface(null)
            player.setVideoSurface(surface)
            player.seekTo(
                0,
                2_000L,
            )
        }
        waitUntil("playback after churn") {
            player.currentMediaItemIndex == 0 && player.currentPosition > 2_300L
        }
    }
}
