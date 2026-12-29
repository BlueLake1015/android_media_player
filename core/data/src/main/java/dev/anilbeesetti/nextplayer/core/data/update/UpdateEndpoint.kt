package dev.anilbeesetti.nextplayer.core.data.update

import java.io.File
import java.io.IOException
import java.security.MessageDigest
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response

/**
 * Reads the description of the newest version at [url], see "Updates" in the README, and picks the APK
 * for the first of [abis] that has one.
 */
class UpdateEndpoint(private val url: String, private val abis: List<String>) {

    // Never follow a link from HTTPS to HTTP.
    private val client = OkHttpClient.Builder().followSslRedirects(false).build()
    private val json = Json { ignoreUnknownKeys = true }

    /** Returns null if the newest version doesn't run on this device. */
    suspend fun latest(): AppUpdate? = withContext(Dispatchers.IO) {
        get(url).use { response ->
            val version = try {
                json.decodeFromString<Version>(response.body!!.string())
            } catch (exception: SerializationException) {
                throw IOException(
                    "Unexpected answer from $url",
                    exception,
                )
            }
            val file = (abis + UNIVERSAL).firstNotNullOfOrNull { version.files[it] }
                ?: return@withContext null
            AppUpdate(
                versionCode = version.versionCode,
                versionName = version.versionName,
                notes = version.notes.trim(),
                url = response.request.url.resolve(file.url)?.toString()
                    ?: throw IOException("Invalid address: ${file.url}"),
                size = file.size,
                sha256 = file.sha256,
            )
        }
    }

    /** [target] only exists afterwards if the download is complete and has the right checksum. */
    suspend fun download(update: AppUpdate, target: File, onProgress: (Float) -> Unit) =
        withContext(Dispatchers.IO) {
            target.parentFile?.mkdirs()
            val partial = File("${target.path}.part")
            val digest = MessageDigest.getInstance("SHA-256")
            get(update.url).use { response ->
                val input = response.body!!.byteStream()
                partial.outputStream().use { output ->
                    val buffer = ByteArray(BUFFER_SIZE)
                    var done = 0L
                    while (true) {
                        coroutineContext.ensureActive()
                        val count = input.read(buffer)
                        if (count < 0) break
                        output.write(
                            buffer,
                            0,
                            count,
                        )
                        digest.update(
                            buffer,
                            0,
                            count,
                        )
                        done += count
                        onProgress(
                            (done.toFloat() / update.size).coerceIn(
                                0f,
                                1f,
                            ),
                        )
                    }
                }
            }
            val sha256 = digest.digest().joinToString("") { "%02x".format(it) }
            if (!sha256.equals(
                    update.sha256,
                    ignoreCase = true,
                )
            ) {
                partial.delete()
                throw IOException("Wrong checksum: $sha256 instead of ${update.sha256}")
            }
            if (!partial.renameTo(target)) throw IOException("Couldn't create $target")
        }

    private fun get(url: String): Response {
        val response = client.newCall(Request.Builder().url(url).build()).execute()
        if (!response.isSuccessful) {
            response.close()
            throw IOException("HTTP ${response.code} from $url")
        }
        return response
    }

    /** [files] has the name of a processor type, or "universal", for each APK. */
    @Serializable
    private data class Version(
        val versionCode: Long,
        val versionName: String,
        val notes: String = "",
        val files: Map<String, Apk>,
    )

    /** [url] can be relative to the address of the description. */
    @Serializable
    private data class Apk(val url: String, val size: Long, val sha256: String)

    private companion object {
        const val BUFFER_SIZE = 64 * 1024
        const val UNIVERSAL = "universal"
    }
}
