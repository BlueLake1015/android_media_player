package dev.xvcore

import android.net.Uri
import android.util.Log
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import java.io.BufferedReader
import java.io.IOException
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

/**
 * Lets libVLC read anything a Media3 [DataSource] can open: `content://` files, the app's network
 * shares, and http with custom headers.
 *
 * It serves them over HTTP on the loopback interface. Other apps can reach that port, so every
 * address contains a random token and stops working when the item is released.
 */
@UnstableApi
internal class XvMediaBridge(private val factory: DataSource.Factory) {
    private class Source(val uri: Uri, val headers: Map<String, String>)

    private val random = SecureRandom()
    private val sources = ConcurrentHashMap<String, Source>()
    private val workers = Executors.newCachedThreadPool { task ->
        Thread(
            task,
            "XvMediaBridge",
        ).apply { isDaemon = true }
    }
    private var server: ServerSocket? = null

    /** Returns an address for [uri] that works until [unpublishAll]. */
    @Synchronized
    fun publish(uri: Uri, headers: Map<String, String>): Uri {
        val socket = server ?: ServerSocket(
            0,
            BACKLOG,
            LOOPBACK,
        ).also {
            server = it
            workers.execute { accept(it) }
        }
        val token = ByteArray(TOKEN_BYTES).also(random::nextBytes)
            .joinToString("") { "%02x".format(it) }
        sources[token] = Source(
            uri,
            headers,
        )
        // libVLC uses the file name to recognise some formats, subtitles in particular.
        return Uri.Builder()
            .scheme("http")
            .encodedAuthority("127.0.0.1:${socket.localPort}")
            .appendPath(token)
            .appendPath(uri.lastPathSegment?.substringAfterLast('/')?.ifEmpty { null } ?: "media")
            .build()
    }

    fun unpublishAll() = sources.clear()

    @Synchronized
    fun close() {
        sources.clear()
        runCatching { server?.close() }
        server = null
        workers.shutdownNow()
    }

    private fun accept(socket: ServerSocket) {
        while (!socket.isClosed) {
            val client = try {
                socket.accept()
            } catch (_: IOException) {
                return
            }
            workers.execute {
                client.use {
                    try {
                        serve(it)
                    } catch (error: IOException) {
                        // Usually libVLC closing the connection to seek.
                        Log.d(
                            TAG,
                            "Connection ended: ${error.message}",
                        )
                    }
                }
            }
        }
    }

    private fun serve(client: Socket) {
        client.soTimeout = REQUEST_TIMEOUT_MS
        val input = client.getInputStream().bufferedReader(Charsets.ISO_8859_1)
        val output = client.getOutputStream()
        val request = input.readLine()?.split(' ') ?: return
        val headers = readHeaders(input)
        val method = request.getOrNull(0)
        val token = request.getOrNull(1)?.trimStart('/')?.substringBefore('/').orEmpty()
        val source = sources[token]
        if (source == null || (method != "GET" && method != "HEAD")) {
            output.head(
                "404 Not Found",
                0,
            )
            return
        }

        val start = headers["range"]?.let(::parseRangeStart)
        val data = factory.createDataSource()
        try {
            val spec = DataSpec.Builder()
                .setUri(source.uri)
                .setPosition(start ?: 0L)
                .setHttpRequestHeaders(source.headers)
                .build()
            val length = try {
                data.open(spec)
            } catch (error: IOException) {
                Log.w(
                    TAG,
                    "Can't open ${source.uri.scheme} media",
                    error,
                )
                output.head(
                    "404 Not Found",
                    0,
                )
                return
            }
            if (start == null) {
                output.head(
                    "200 OK",
                    length,
                )
            } else {
                val total = if (length == UNKNOWN) null else start + length
                output.head(
                    "206 Partial Content",
                    length,
                    "Content-Range: bytes $start-${total?.minus(1) ?: ""}/${total ?: "*"}",
                )
            }
            if (method == "GET") {
                copy(
                    data,
                    output,
                )
            }
        } finally {
            data.close()
        }
    }

    private fun copy(data: DataSource, output: OutputStream) {
        val buffer = ByteArray(BUFFER_SIZE)
        while (true) {
            val count = data.read(
                buffer,
                0,
                buffer.size,
            )
            if (count == C.RESULT_END_OF_INPUT) return
            output.write(
                buffer,
                0,
                count,
            )
        }
    }

    private fun readHeaders(input: BufferedReader): Map<String, String> = buildMap {
        while (true) {
            val line = input.readLine()
            if (line.isNullOrEmpty()) return@buildMap
            put(
                line.substringBefore(':').trim().lowercase(),
                line.substringAfter(':').trim(),
            )
        }
    }

    private fun OutputStream.head(status: String, length: Long, vararg extra: String) {
        val lines = listOfNotNull(
            "HTTP/1.1 $status",
            "Accept-Ranges: bytes",
            "Connection: close",
            "Content-Length: $length".takeIf { length != UNKNOWN },
            *extra,
        )
        write(
            lines.joinToString(
                "\r\n",
                postfix = "\r\n\r\n",
            ).toByteArray(Charsets.ISO_8859_1),
        )
        flush()
    }

    companion object {
        private const val TAG = "XvMediaBridge"
        private const val BACKLOG = 16
        private const val TOKEN_BYTES = 16
        private const val BUFFER_SIZE = 128 * 1024
        private const val REQUEST_TIMEOUT_MS = 15_000
        private const val UNKNOWN = C.LENGTH_UNSET.toLong()
        private val LOOPBACK = InetAddress.getByAddress(
            byteArrayOf(
                127,
                0,
                0,
                1,
            ),
        )

        /** libVLC only asks for open-ended ranges, `bytes=N-`. */
        internal fun parseRangeStart(value: String): Long? =
            value.removePrefix("bytes=").substringBefore('-').toLongOrNull()
    }
}
