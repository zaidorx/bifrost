package com.kai.esphome.feature.voice

import android.content.Context
import android.media.AudioAttributes
import android.media.SoundPool
import android.util.Log
import com.kai.esphome.R

/**
 * Short rising two-tone chime played when the wake word is detected. A single
 * crisp ding (~270ms audible) replaces the old spoken phrases, which were too
 * long (~1.5s) and bled into / delayed the user's request. Preloaded into a
 * SoundPool so there's zero decode latency on activation.
 *
 * Uses USAGE_MEDIA so Android 14+ AudioHardening doesn't silently mute the
 * clip from the ESPHome background service.
 */
object WakeChime {
    private const val TAG = "WakeChime"

    /** Measured chime length (ms, ffprobe on wake_chime.mp3). */
    private const val CHIME_MS = 312L
    /** Safety margin added before unmuting the mic so the tail doesn't re-trigger. */
    private const val TAIL_MS = 100L

    private var pool: SoundPool? = null
    private var soundId: Int = 0
    private var loaded = false

    fun init(context: Context) {
        if (pool != null) return
        val sp = SoundPool.Builder()
            .setMaxStreams(1)
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build()
            )
            .build()
        sp.setOnLoadCompleteListener { _, sampleId, status ->
            if (status == 0 && sampleId == soundId) loaded = true
        }
        soundId = sp.load(context, R.raw.wake_chime, 1)
        pool = sp
    }

    /**
     * Play the wake chime and return the duration (ms) the caller should keep
     * the mic muted for. Returns 0 if the pool isn't ready yet (so the caller
     * can skip the mute window safely).
     */
    fun play(): Long {
        val sp = pool ?: return 0L
        if (!loaded) return 0L
        try {
            sp.play(soundId, 1f, 1f, 1, 0, 1f)
        } catch (e: Exception) {
            Log.w(TAG, "play failed: ${e.message}")
            return 0L
        }
        return CHIME_MS + TAIL_MS
    }

    fun release() {
        try { pool?.release() } catch (_: Exception) {}
        pool = null
        soundId = 0
        loaded = false
    }
}
