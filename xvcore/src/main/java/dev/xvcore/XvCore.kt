package dev.xvcore

import android.content.Context
import androidx.annotation.WorkerThread
import androidx.core.content.edit
import org.videolan.libvlc.LibVLC

object XvCore {
    private const val PREFERENCES = "xvcore"
    private const val FONT_CACHE_KEY = "font_cache"

    /**
     * Prepares libVLC's font list, which subtitles need. Without this the first video after
     * installation starts several seconds late. Does nothing once the list exists.
     */
    @WorkerThread
    fun prepareFonts(context: Context) {
        val app = context.applicationContext
        val preferences = app.getSharedPreferences(
            PREFERENCES,
            Context.MODE_PRIVATE,
        )
        val version = LibVLC.FONT_CONFIG_VERSION
        if (preferences.getInt(
                FONT_CACHE_KEY,
                0,
            ) == version || !hasLibVlc()
        ) {
            return
        }
        val libVlc = LibVLC(app)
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

    /** LibVLC ends the whole process when its library is missing, so look before using it. */
    private fun hasLibVlc(): Boolean = try {
        System.loadLibrary("c++_shared")
        System.loadLibrary("vlc")
        true
    } catch (_: UnsatisfiedLinkError) {
        false
    }
}
