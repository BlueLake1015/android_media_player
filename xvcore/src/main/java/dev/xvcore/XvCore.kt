package dev.xvcore

import android.content.Context
import androidx.annotation.WorkerThread
import androidx.core.content.edit
import java.io.File
import org.videolan.libvlc.LibVLC

object XvCore {
    private const val PREFERENCES = "xvcore"
    private const val FONT_CACHE_KEY = "font_cache"
    private const val SCRIPTS = "lua"
    private val creation = Any()

    /**
     * Puts the files libVLC needs into the app's storage. The first time takes several seconds, so
     * call it when the app starts. After that it does nothing.
     *
     * The player calls it too before it opens a video, and so waits for a call that is still
     * running. Otherwise libVLC would build a second font list at the same time.
     */
    @WorkerThread
    @Synchronized
    fun prepare(context: Context) {
        if (!hasLibVlc()) return
        val app = context.applicationContext
        installScripts(app)
        prepareFonts(app)
    }

    /** libVLC follows links to web pages with scripts, which it can't read inside the APK. */
    private fun installScripts(app: Context) {
        val target = File(
            app.getDir(
                "vlc",
                Context.MODE_PRIVATE,
            ),
            ".share/$SCRIPTS",
        )
        val stamp = File(
            target,
            ".version",
        )
        val version = LibVLC.version()
        if (stamp.isFile && stamp.readText() == version) return
        target.deleteRecursively()
        copyAssets(
            app,
            SCRIPTS,
            target,
        )
        stamp.writeText(version)
    }

    private fun copyAssets(app: Context, path: String, target: File) {
        val children = app.assets.list(path).orEmpty()
        if (children.isEmpty()) {
            target.parentFile?.mkdirs()
            app.assets.open(path).use { input -> target.outputStream().use(input::copyTo) }
        } else {
            children.forEach {
                copyAssets(
                    app,
                    "$path/$it",
                    File(
                        target,
                        it,
                    ),
                )
            }
        }
    }

    /**
     * Prepares libVLC's font list, which subtitles need. Without this the first video after
     * installation starts several seconds late.
     */
    private fun prepareFonts(app: Context) {
        val preferences = app.getSharedPreferences(
            PREFERENCES,
            Context.MODE_PRIVATE,
        )
        val version = LibVLC.FONT_CONFIG_VERSION
        if (preferences.getInt(
                FONT_CACHE_KEY,
                0,
            ) == version
        ) {
            return
        }
        val libVlc = createLibVlc(app)
        val built = try {
            libVlc.buildFontCache()
        } finally {
            libVlc.release()
        }
        if (built) {
            preferences.edit {
                putInt(
                    FONT_CACHE_KEY,
                    version,
                )
            }
        }
    }

    /** libVLC sets environment variables while it starts, which is only safe one at a time. */
    internal fun createLibVlc(context: Context, options: List<String> = emptyList()): LibVLC =
        synchronized(creation) {
            LibVLC(
                context,
                // It adds options of its own to the list.
                options.toMutableList(),
            )
        }

    /** LibVLC ends the whole process when its library is missing, so look before using it. */
    private fun hasLibVlc(): Boolean = try {
        System.loadLibrary("c++_shared")
        System.loadLibrary("vlc")
        LibVLC.loadLibraries()
        true
    } catch (_: UnsatisfiedLinkError) {
        false
    }
}
