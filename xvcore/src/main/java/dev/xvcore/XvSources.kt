package dev.xvcore

import android.content.Context
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import androidx.media3.common.util.UnstableApi
import java.io.File
import java.io.FileDescriptor
import java.io.IOException

/** What libVLC opens for an address. */
internal sealed interface XvSource {
    /** libVLC reads this address itself. */
    data class Address(val uri: Uri) : XvSource

    /** An open file that has no readable path. The engine closes it when the item is unloaded. */
    class OpenFile(val descriptor: ParcelFileDescriptor) : XvSource
}

/**
 * Decides how libVLC reaches an address.
 *
 * libVLC opens everything it can by itself, so any kind of stream it supports works, including ones
 * added in later versions. [XvMediaBridge] is only for sources that exist inside Android.
 */
@UnstableApi
internal class XvSources(
    private val context: Context,
    private val bridge: XvMediaBridge,
    private val appSchemes: Set<String>,
) {
    /** @throws IOException when a local file can't be opened. */
    fun resolve(uri: Uri, headers: Map<String, String> = emptyMap()): XvSource =
        when (val scheme = uri.scheme?.lowercase()) {
            null, "file" -> XvSource.Address(Uri.fromFile(File(uri.path ?: uri.toString())))

            "content" -> openContent(uri)

            in appSchemes, in ANDROID_SCHEMES -> bridged(
                uri,
                headers,
            )

            // libVLC can send only some request headers itself, see XvVlcOptions.
            "http", "https" -> if (
                headers.keys.all { it.lowercase() in XvVlcOptions.VLC_HEADERS }
            ) {
                XvSource.Address(uri)
            } else {
                bridged(
                    uri,
                    headers,
                )
            }

            else -> XvSource.Address(ALIASES[scheme]?.let(uri.buildUpon()::scheme)?.build() ?: uri)
        }

    /** Extra audio and subtitles have to be addresses; libVLC takes no open files for them. */
    fun resolveSlave(uri: Uri): Uri = when (val source = resolve(uri)) {
        is XvSource.Address -> source.uri

        is XvSource.OpenFile -> {
            source.descriptor.close()
            bridge.publish(
                uri,
                emptyMap(),
            )
        }
    }

    private fun bridged(uri: Uri, headers: Map<String, String>) = XvSource.Address(
        bridge.publish(
            uri,
            headers,
        ),
    )

    private fun openContent(uri: Uri): XvSource {
        val descriptor = try {
            context.contentResolver.openFileDescriptor(
                uri,
                "r",
            )
        } catch (error: SecurityException) {
            throw IOException(
                "No permission to read $uri",
                error,
            )
        } ?: throw IOException("Can't open $uri")
        // With the real path libVLC also knows the file type, and can open disc images.
        realPath(descriptor.fileDescriptor)?.let {
            descriptor.close()
            return XvSource.Address(Uri.fromFile(it))
        }
        if (descriptor.fileDescriptor.isSeekable()) return XvSource.OpenFile(descriptor)
        // Cloud storage apps may hand out a pipe, which can't be rewound.
        descriptor.close()
        return bridged(
            uri,
            emptyMap(),
        )
    }

    private fun realPath(descriptor: FileDescriptor): File? = try {
        val path = ParcelFileDescriptor.dup(descriptor).use { copy ->
            Os.readlink("/proc/self/fd/${copy.fd}")
        }
        File(path).takeIf { it.isAbsolute && it.isFile && it.canRead() }
    } catch (_: ErrnoException) {
        null
    } catch (_: IOException) {
        null
    }

    private fun FileDescriptor.isSeekable(): Boolean = try {
        Os.lseek(
            this,
            0,
            OsConstants.SEEK_CUR,
        )
        true
    } catch (_: ErrnoException) {
        false
    }

    private companion object {
        val ANDROID_SCHEMES = setOf(
            "android.resource",
            "rawresource",
            "asset",
            "data",
        )

        /** Names other players use for streams libVLC knows by another name. */
        val ALIASES = mapOf("httplive" to "http")
    }
}
