package dev.anilbeesetti.nextplayer.core.data.update

import java.io.File
import java.io.IOException
import java.security.MessageDigest
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response

/** Finds the newest release at [url], and the APK in it for the first of [abis] that has one. */
class GitHubReleases(private val url: String, private val abis: List<String>) {

    // Never follow a link from HTTPS to HTTP.
    private val client = OkHttpClient.Builder().followSslRedirects(false).build()
    private val json = Json { ignoreUnknownKeys = true }

    /** Returns null if nothing has been released, or nothing that runs on this device. */
    suspend fun latest(): AppUpdate? = withContext(Dispatchers.IO) {
        val release = get(url).use { response ->
            if (response.code == HTTP_NOT_FOUND) return@withContext null
            response.requireSuccess()
            try {
                json.decodeFromString<Release>(response.body!!.string())
            } catch (exception: SerializationException) {
                throw IOException(
                    "Unexpected answer from $url",
                    exception,
                )
            }
        }
        val asset = (abis + UNIVERSAL).firstNotNullOfOrNull { abi ->
            release.assets.find { it.name.endsWith("-$abi.apk") }
        } ?: return@withContext null
        AppUpdate(
            versionName = release.tag.removePrefix("v"),
            notes = release.notes.orEmpty().trim(),
            url = asset.url,
            size = asset.size,
            sha256 = asset.digest?.substringAfter(
                "sha256:",
                "",
            )?.ifEmpty { null },
        )
    }

    /** [target] only exists afterwards if the download is complete and has the right checksum. */
    suspend fun download(update: AppUpdate, target: File, onProgress: (Float) -> Unit) =
        withContext(Dispatchers.IO) {
            target.parentFile?.mkdirs()
            val partial = File("${target.path}.part")
            val digest = MessageDigest.getInstance("SHA-256")
            get(update.url).use { response ->
                response.requireSuccess()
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
            if (update.sha256 != null && update.sha256 != sha256) {
                partial.delete()
                throw IOException("Wrong checksum: $sha256 instead of ${update.sha256}")
            }
            if (!partial.renameTo(target)) throw IOException("Couldn't create $target")
        }

    private fun get(url: String): Response =
        client.newCall(Request.Builder().url(url).build()).execute()

    private fun Response.requireSuccess() {
        if (!isSuccessful) throw IOException("HTTP $code from ${request.url.host}")
    }

    @Serializable
    private data class Release(
        @SerialName("tag_name") val tag: String,
        @SerialName("body") val notes: String? = null,
        val assets: List<Asset> = emptyList(),
    )

    @Serializable
    private data class Asset(
        val name: String,
        val size: Long,
        val digest: String? = null,
        @SerialName("browser_download_url") val url: String,
    )

    private companion object {
        const val HTTP_NOT_FOUND = 404
        const val BUFFER_SIZE = 64 * 1024
        const val UNIVERSAL = "universal"
    }
}
