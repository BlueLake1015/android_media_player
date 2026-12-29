package dev.xvcore

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioManager
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.audio.AudioFocusRequestCompat
import androidx.media3.common.audio.AudioManagerCompat
import androidx.media3.common.util.UnstableApi

/** Shares the speaker with other apps, and pauses when headphones are unplugged. */
@UnstableApi
internal class XvAudioFocus(
    private val context: Context,
    private var enabled: Boolean,
    var pauseWhenNoisy: Boolean,
) {
    interface Listener {
        fun onLost()
        fun onLostBriefly(lost: Boolean)
        fun onDuck(duck: Boolean)
        fun onBecomingNoisy()
    }

    var listener: Listener? = null

    private val audioManager = context.getSystemService(AudioManager::class.java)
    private var attributes = AudioAttributes.Builder()
        .setUsage(C.USAGE_MEDIA)
        .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
        .build()
    private var request: AudioFocusRequestCompat? = null
    private var waitingForGain = false
    private var receiverRegistered = false

    private val noisyReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (pauseWhenNoisy) listener?.onBecomingNoisy()
        }
    }

    fun configure(attributes: AudioAttributes, enabled: Boolean) {
        this.attributes = attributes
        this.enabled = enabled
        abandon()
    }

    /** Requests or gives up focus. Returns false when another app refuses to share. */
    fun update(playing: Boolean): Boolean {
        listenForNoise(playing)
        if (!playing) {
            abandon()
            return true
        }
        if (!enabled || request != null) return true
        val newRequest = AudioFocusRequestCompat.Builder(AudioManagerCompat.AUDIOFOCUS_GAIN)
            .setAudioAttributes(attributes)
            .setOnAudioFocusChangeListener(::onFocusChange)
            .build()
        val result = AudioManagerCompat.requestAudioFocus(
            audioManager,
            newRequest,
        )
        if (result == AudioManager.AUDIOFOCUS_REQUEST_FAILED) return false
        request = newRequest
        return true
    }

    fun release() {
        listener = null
        update(playing = false)
    }

    private fun onFocusChange(change: Int) {
        if (request == null) return
        when (change) {
            AudioManager.AUDIOFOCUS_GAIN -> {
                listener?.onDuck(false)
                if (waitingForGain) {
                    waitingForGain = false
                    listener?.onLostBriefly(false)
                }
            }

            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> {
                waitingForGain = true
                listener?.onLostBriefly(true)
            }

            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> listener?.onDuck(true)

            AudioManager.AUDIOFOCUS_LOSS -> {
                abandon()
                listener?.onLost()
            }
        }
    }

    private fun abandon() {
        val current = request ?: return
        request = null
        AudioManagerCompat.abandonAudioFocusRequest(
            audioManager,
            current,
        )
        listener?.onDuck(false)
        if (waitingForGain) {
            waitingForGain = false
            listener?.onLostBriefly(false)
        }
    }

    private fun listenForNoise(playing: Boolean) {
        if (playing == receiverRegistered) return
        receiverRegistered = playing
        if (playing) {
            // Only the system can send this broadcast, so it needs no export flag.
            context.registerReceiver(
                noisyReceiver,
                IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY),
            )
        } else {
            context.unregisterReceiver(noisyReceiver)
        }
    }

    companion object {
        fun newAudioSessionId(context: Context): Int =
            context.getSystemService(AudioManager::class.java).generateAudioSessionId()
                .takeIf { it > 0 } ?: C.AUDIO_SESSION_ID_UNSET
    }
}
