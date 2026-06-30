package com.kai.esphome.feature.lightsync

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Lightweight singleton holding the latest Sendspin track metadata,
 * fed from [MediaPlayerEntity.onSendspinMetadataChanged].
 *
 * Same pattern as [com.kai.esphome.feature.sendspin.AudioSpectrum] — a
 * process-wide observable that any consumer (on-screen visualizer, UDP light
 * sync, etc.) can read without being wired into the Sendspin protocol stack.
 */
object NowPlaying {

    private val _metadata = MutableStateFlow(Data())
    val metadata: StateFlow<Data> = _metadata

    /**
     * Merge a delta update from Sendspin's `server/state` message.
     * Only keys present in [changed] are touched; absent keys = "no change".
     */
    fun update(changed: Map<String, Any?>) {
        _metadata.value = _metadata.value.let { current ->
            current.copy(
                title = changed["title"] as? String ?: current.title,
                artist = changed["artist"] as? String ?: current.artist,
                album = changed["album"] as? String ?: current.album,
                artworkUrl = changed["artwork_url"] as? String ?: current.artworkUrl,
                progressMs = changed["progress_ms"] as? Int ?: current.progressMs,
                durationMs = changed["duration_ms"] as? Int ?: current.durationMs,
            )
        }
    }

    data class Data(
        val title: String? = null,
        val artist: String? = null,
        val album: String? = null,
        val artworkUrl: String? = null,
        val progressMs: Int = 0,
        val durationMs: Int = 0,
    )
}
