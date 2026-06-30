package com.kai.esphome.feature.media

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import com.google.protobuf.MessageLite
import com.kai.esphome.feature.FeatureModule
import com.kai.esphome.feature.lightsync.NowPlaying
import com.kai.esphome.feature.sendspin.SendspinProtocol
import com.kai.esphome.proto.Api
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Unified media player entity backed by ExoPlayer (URL playback) and
 * optionally SendSpin (synchronized streaming from Music Assistant).
 *
 * Exposes a single ESPHome media_player entity (key 200) that reflects
 * playback state from either source. Volume and mute are synchronized
 * between ESPHome commands and SendSpin commands.
 */
class MediaPlayerEntity(
    private val context: Context,
    private val broadcast: (MessageLite) -> Unit,
    private val sendspinEnabled: Boolean = false,
    private val deviceName: String = "android-esphome",
) : FeatureModule, SendspinProtocol.Listener {

    override val name = "MediaPlayer"
    private val tag = "MediaPlayer"
    private val entityKey = 200
    // Dedicated Text entity for pushing a video/camera stream URL. We can't use
    // media_player.play_media for video: HA's ESPHome integration runs every
    // play_media URL through its ffmpeg_proxy and transcodes it to one of the
    // entity's declared (audio) formats — so a camera stream arrives as FLAC
    // audio, stripped of video. A Text entity (text.set_value) passes the URL
    // through verbatim, so the device gets the real HLS URL to render.
    private val cameraUrlKey = 210
    private var cameraUrl = ""
    private val handler = Handler(Looper.getMainLooper())

    private var musicPlayer: ExoPlayer? = null
    private var announcePlayer: ExoPlayer? = null
    private var sendspinBridge: SendspinBridge? = null

    private var state = State.IDLE
    private var volume = 1.0f
    private var muted = false
    private var previousVolume = 1.0f
    private var activeSource = PlaybackSource.NONE

    private enum class State(val protoValue: Int) {
        IDLE(1), PLAYING(2), PAUSED(3)
    }

    private enum class PlaybackSource { NONE, EXOPLAYER, SENDSPIN }

    /** SendSpin port for mDNS registration, or null if disabled. */
    val sendspinPort: Int? get() = sendspinBridge?.port

    fun start() {
        handler.post {
            musicPlayer = ExoPlayer.Builder(context).build().apply { addListener(musicListener) }
            announcePlayer = ExoPlayer.Builder(context).build().apply { addListener(announceListener) }
            applyVolume()
            Log.i(tag, "Media player started")
        }

        if (sendspinEnabled) {
            val bridge = SendspinBridge(deviceName, handler, this)
            bridge.start()
            sendspinBridge = bridge
            Log.i(tag, "SendSpin bridge enabled")
        }
    }

    override fun getEntities(): List<MessageLite> = listOf(
        buildEntityResponse(),
        // Camera/video stream URL — set it to play fullscreen video, clear it
        // (empty / "off" / "stop") to dismiss. See cameraUrlKey note above.
        Api.ListEntitiesTextResponse.newBuilder()
            .setObjectId("camera_stream")
            .setKey(cameraUrlKey)
            .setName("Camera Stream")
            .setIcon("mdi:cctv")
            .setEntityCategory(Api.EntityCategory.ENTITY_CATEGORY_CONFIG)
            .setMinLength(0)
            .setMaxLength(255)
            .setMode(Api.TextMode.TEXT_MODE_TEXT)
            .build(),
    )

    override fun getStates(): List<MessageLite> = listOf(
        buildStateResponse(),
        Api.TextStateResponse.newBuilder().setKey(cameraUrlKey).setState(cameraUrl).build(),
    )

    override fun handleMessage(msg: MessageLite): List<MessageLite> {
        return when (msg) {
            is Api.MediaPlayerCommandRequest -> {
                if (msg.key == entityKey) {
                    handler.post { executeCommand(msg) }
                    emptyList()
                } else emptyList()
            }
            is Api.TextCommandRequest -> {
                if (msg.key == cameraUrlKey) {
                    val url = msg.state.trim()
                    cameraUrl = url
                    handler.post {
                        if (url.isBlank() || url.equals("off", true) || url.equals("stop", true)) {
                            stopVideo(restoreVolume = true)
                            cameraUrl = ""
                        } else {
                            playVideo(url)
                        }
                    }
                    listOf(Api.TextStateResponse.newBuilder().setKey(cameraUrlKey).setState(cameraUrl).build())
                } else emptyList()
            }
            else -> emptyList()
        }
    }

    private fun executeCommand(cmd: Api.MediaPlayerCommandRequest) {
        if (cmd.hasMediaUrl && cmd.mediaUrl.isNotEmpty()) {
            play(cmd.mediaUrl, cmd.hasAnnouncement && cmd.announcement)
            state = State.PLAYING
            if (!cmd.hasAnnouncement || !cmd.announcement) {
                activeSource = PlaybackSource.EXOPLAYER
            }
            broadcast(buildStateResponse())
            return
        }

        if (cmd.hasCommand) {
            when (cmd.command) {
                Api.MediaPlayerCommand.MEDIA_PLAYER_COMMAND_PLAY -> {
                    musicPlayer?.play()
                    state = State.PLAYING
                    activeSource = PlaybackSource.EXOPLAYER
                }
                Api.MediaPlayerCommand.MEDIA_PLAYER_COMMAND_PAUSE -> {
                    musicPlayer?.pause()
                    state = State.PAUSED
                }
                Api.MediaPlayerCommand.MEDIA_PLAYER_COMMAND_STOP -> {
                    if (_videoActive.value) {
                        stopVideo(restoreVolume = true)
                        return
                    }
                    musicPlayer?.stop()
                    state = State.IDLE
                    activeSource = PlaybackSource.NONE
                }
                Api.MediaPlayerCommand.MEDIA_PLAYER_COMMAND_MUTE -> {
                    if (!muted) { previousVolume = volume; volume = 0f; muted = true; syncVolume() }
                }
                Api.MediaPlayerCommand.MEDIA_PLAYER_COMMAND_UNMUTE -> {
                    if (muted) { volume = previousVolume; muted = false; syncVolume() }
                }
                else -> {}
            }
            broadcast(buildStateResponse())
            return
        }

        if (cmd.hasVolume) {
            volume = cmd.volume.coerceIn(0f, 1f)
            muted = false
            syncVolume()
            broadcast(buildStateResponse())
        }
    }

    private fun play(url: String, announcement: Boolean) {
        Log.i(tag, "Playing: $url (announcement=$announcement)")
        val mediaItem = MediaItem.fromUri(url)

        if (announcement) {
            val ap = announcePlayer ?: return
            stopAnnounceWatchdog()
            // Duck SendSpin instead of pausing AudioTrack. Pausing makes
            // MA treat us as a stalled client and enter a continuous
            // reconnect-prefill loop that produces audible chops even
            // after the announcement ends.
            if (activeSource == PlaybackSource.SENDSPIN) {
                sendspinBridge?.duck()
            }
            // Pause ExoPlayer music if playing (no MA involved, safe to pause)
            if (musicPlayer?.isPlaying == true) {
                musicPlayer?.pause()
            }
            // Always speak at full volume — the music is ducked under it, so
            // the announcement should be as loud as the device allows
            // regardless of the current music volume level.
            ap.volume = 1.0f
            ap.setMediaItem(mediaItem)
            ap.prepare()
            ap.play()
        } else {
            // Non-announcement URL play: pause SendSpin if active
            if (activeSource == PlaybackSource.SENDSPIN) {
                sendspinBridge?.pauseStream()
            }
            // Video stream (camera/HLS/etc.) → fullscreen overlay path.
            if (isVideoUrl(url)) {
                playVideo(url)
                return
            }
            if (_videoActive.value) {
                // A new audio URL replaced the video — tear the overlay down.
                stopVideo(restoreVolume = false)
            }
            val mp = musicPlayer ?: return
            mp.setMediaItem(mediaItem)
            mp.prepare()
            mp.play()
        }
    }

    // --- Video overlay control ---

    /**
     * Play [url] as fullscreen video on `musicPlayer`. Forces the HLS source for
     * `.m3u8` (ExoPlayer's content-type inference can miss it behind a query
     * string, and the default factory would fall back to the progressive
     * extractors and fail). Camera streams are muted (audio is noise).
     */
    private fun playVideo(url: String) {
        if (activeSource == PlaybackSource.SENDSPIN) {
            sendspinBridge?.pauseStream()
        }
        val mp = musicPlayer ?: return
        val builder = MediaItem.Builder().setUri(url)
        if (url.lowercase().contains(".m3u8")) {
            builder.setMimeType(androidx.media3.common.MimeTypes.APPLICATION_M3U8)
        }
        if (VIDEO_MUTED) mp.volume = 0f
        mp.setMediaItem(builder.build())
        mp.prepare()
        mp.play()
        activeSource = PlaybackSource.EXOPLAYER
        state = State.PLAYING
        _videoPlayer.value = mp
        _videoActive.value = true
        armVideoTimeout()
        broadcast(buildStateResponse())
        Log.i(tag, "Playing video: $url")
    }

    /** Schedule the safety auto-close, replacing any prior one. */
    private fun armVideoTimeout() {
        handler.removeCallbacks(videoTimeoutRunnable)
        handler.postDelayed(videoTimeoutRunnable, VIDEO_TIMEOUT_MS)
    }

    private val videoTimeoutRunnable = Runnable {
        Log.i(tag, "Video safety timeout — closing")
        stopVideo(restoreVolume = true)
    }

    /**
     * Tear down the video overlay: stop the player, hide the overlay, restore
     * audio volume, and resume SendSpin if it was paused for the video.
     */
    private fun stopVideo(restoreVolume: Boolean) {
        if (!_videoActive.value && _videoPlayer.value == null) return
        handler.removeCallbacks(videoTimeoutRunnable)
        _videoActive.value = false
        _videoPlayer.value = null
        musicPlayer?.stop()
        if (restoreVolume) applyVolume()
        if (cameraUrl.isNotEmpty()) {
            cameraUrl = ""
            broadcast(Api.TextStateResponse.newBuilder().setKey(cameraUrlKey).setState("").build())
        }
        if (sendspinBridge?.isStreaming == true) {
            sendspinBridge?.resumeStream()
            activeSource = PlaybackSource.SENDSPIN
            state = State.PLAYING
        } else {
            activeSource = PlaybackSource.NONE
            state = State.IDLE
        }
        broadcast(buildStateResponse())
    }

    /** Called from MainActivity when the user taps to dismiss the video. */
    fun dismissVideo() {
        handler.post { stopVideo(restoreVolume = true) }
    }

    /** Apply volume to both ExoPlayer instances AND SendSpin bridge. */
    private fun syncVolume() {
        applyVolume()
        sendspinBridge?.setVolume(volume)
        sendspinBridge?.setMuted(muted)
    }

    private fun applyVolume() {
        val vol = if (muted) 0f else volume
        musicPlayer?.volume = vol
        announcePlayer?.volume = vol
    }

    // --- SendSpin Listener (called on main thread via bridge) ---

    override fun onSendspinStreamStarted() {
        // A new music stream takes over — close the video overlay if it's up.
        if (_videoActive.value) {
            handler.removeCallbacks(videoTimeoutRunnable)
            _videoActive.value = false
            _videoPlayer.value = null
            applyVolume()
        }
        // If ExoPlayer was playing something, stop it
        if (activeSource == PlaybackSource.EXOPLAYER) {
            musicPlayer?.stop()
        }
        activeSource = PlaybackSource.SENDSPIN
        state = State.PLAYING
        broadcast(buildStateResponse())
        Log.i(tag, "SendSpin stream started → PLAYING")
    }

    override fun onSendspinStreamEnded() {
        if (activeSource == PlaybackSource.SENDSPIN) {
            activeSource = PlaybackSource.NONE
            state = State.IDLE
            broadcast(buildStateResponse())
            Log.i(tag, "SendSpin stream ended → IDLE")
        }
    }

    override fun onSendspinVolumeChanged(perceivedVolume: Int, muted: Boolean) {
        volume = SendspinBridge.perceivedToLinear(perceivedVolume)
        this.muted = muted
        applyVolume()
        broadcast(buildStateResponse())
    }

    override fun onSendspinMetadataChanged(metadata: Map<String, Any?>) {
        NowPlaying.update(metadata)
    }

    // --- ExoPlayer Listeners ---

    private val musicListener = object : Player.Listener {
        override fun onPlaybackStateChanged(playbackState: Int) {
            if (playbackState == Player.STATE_ENDED || playbackState == Player.STATE_IDLE) {
                // If SendSpin was paused for ExoPlayer URL play, resume it
                if (sendspinBridge?.isStreaming == true) {
                    sendspinBridge?.resumeStream()
                    activeSource = PlaybackSource.SENDSPIN
                    state = State.PLAYING
                } else {
                    activeSource = PlaybackSource.NONE
                    state = State.IDLE
                }
                broadcast(buildStateResponse())
            }
        }
        override fun onPlayerError(error: PlaybackException) {
            Log.e(tag, "Music error: ${error.message}")
            if (sendspinBridge?.isStreaming == true) {
                sendspinBridge?.resumeStream()
                activeSource = PlaybackSource.SENDSPIN
                state = State.PLAYING
            } else {
                activeSource = PlaybackSource.NONE
                state = State.IDLE
            }
            broadcast(buildStateResponse())
        }
    }

    private val announceListener = object : Player.Listener {
        override fun onPlaybackStateChanged(playbackState: Int) {
            Log.i(tag, "Announce state: ${playbackStateName(playbackState)}")
            when (playbackState) {
                Player.STATE_READY -> startAnnounceWatchdog()
                Player.STATE_ENDED -> finishAnnouncement("ended")
                else -> {}
            }
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            Log.d(tag, "Announce isPlaying=$isPlaying")
        }

        override fun onPlayerError(error: PlaybackException) {
            Log.e(tag, "Announce error: ${error.message}")
            finishAnnouncement("error")
        }
    }

    private var announceMonitor: Runnable? = null
    private var announceStartedAt = 0L
    private var lastAnnouncePos = -1L
    private var posStableSinceMs = 0L

    /**
     * Adaptive announcement end-detection.
     *
     * The TTS reaches us via HA's ESPHome ffmpeg_proxy as a streaming WAV
     * with no reliable Content-Length / EOS, so ExoPlayer often never fires
     * STATE_ENDED — it parks at STATE_READY with isPlaying=true. The old code
     * waited a flat 15 s before unducking, leaving the music quiet for many
     * seconds after the speech actually finished.
     *
     * Instead we poll the announce player and unduck as soon as the audio is
     * really done, detected by (in priority order):
     *   1. a sane reported duration — finish when position reaches it;
     *   2. position plateau — currentPosition stops advancing for
     *      ANNOUNCE_STALL_MS after a minimum playback (real end / buffer dry);
     *   3. ANNOUNCE_MAX_MS hard cap — backstop if neither signal appears
     *      (e.g. a proxy that streams silence and advances forever).
     * The per-poll DEBUG line records pos/buf/dur so the live behavior on a
     * given device can be confirmed from logcat.
     */
    private fun startAnnounceWatchdog() {
        stopAnnounceWatchdog()
        announceStartedAt = SystemClock.elapsedRealtime()
        lastAnnouncePos = -1L
        posStableSinceMs = 0L
        Log.i(tag, "Announce monitor: starting (adaptive, ${ANNOUNCE_MAX_MS}ms cap)")
        val runnable = object : Runnable {
            override fun run() {
                val ap = announcePlayer ?: return
                val pos = ap.currentPosition
                val dur = ap.duration
                val buf = ap.bufferedPosition
                val elapsed = SystemClock.elapsedRealtime() - announceStartedAt
                Log.d(tag, "Announce monitor: pos=$pos buf=$buf dur=$dur elapsed=$elapsed")

                // (3) hard cap
                if (elapsed >= ANNOUNCE_MAX_MS) {
                    finishAnnouncement("timeout"); return
                }
                // (1) sane duration reported by the extractor
                if (dur > 0 && dur < ANNOUNCE_MAX_MS && pos >= dur - ANNOUNCE_END_EPS_MS) {
                    finishAnnouncement("reached-duration"); return
                }
                // (2) position plateau (only after a minimum playback window)
                if (elapsed >= ANNOUNCE_MIN_MS) {
                    if (pos > 0 && pos == lastAnnouncePos) {
                        if (posStableSinceMs == 0L) {
                            posStableSinceMs = SystemClock.elapsedRealtime()
                        } else if (SystemClock.elapsedRealtime() - posStableSinceMs >= ANNOUNCE_STALL_MS) {
                            finishAnnouncement("position-plateau"); return
                        }
                    } else {
                        posStableSinceMs = 0L
                    }
                }
                lastAnnouncePos = pos
                handler.postDelayed(this, ANNOUNCE_POLL_MS)
            }
        }
        announceMonitor = runnable
        handler.postDelayed(runnable, ANNOUNCE_POLL_MS)
    }

    private fun stopAnnounceWatchdog() {
        announceMonitor?.let { handler.removeCallbacks(it) }
        announceMonitor = null
    }

    /** Common cleanup path for announcement end (normal finish, stall, or error). */
    private fun finishAnnouncement(reason: String) {
        stopAnnounceWatchdog()
        Log.i(tag, "finishAnnouncement: $reason (activeSource=$activeSource)")
        announcePlayer?.stop()
        if (activeSource == PlaybackSource.SENDSPIN) {
            sendspinBridge?.unduck()
            state = State.PLAYING
        } else {
            val mp = musicPlayer
            if (mp != null && mp.playbackState == Player.STATE_READY && !mp.isPlaying) {
                mp.play()
                state = State.PLAYING
            } else {
                state = State.IDLE
            }
        }
        broadcast(buildStateResponse())
    }

    private fun playbackStateName(s: Int) = when (s) {
        Player.STATE_IDLE -> "IDLE"
        Player.STATE_BUFFERING -> "BUFFERING"
        Player.STATE_READY -> "READY"
        Player.STATE_ENDED -> "ENDED"
        else -> "UNKNOWN($s)"
    }

    // --- Entity Responses ---

    private fun buildEntityResponse(): Api.ListEntitiesMediaPlayerResponse {
        val features = FEATURE_PLAY or FEATURE_PAUSE or FEATURE_STOP or
                FEATURE_VOLUME_SET or FEATURE_VOLUME_MUTE or
                FEATURE_PLAY_MEDIA or FEATURE_MEDIA_ANNOUNCE

        val defaultFormats = listOf(
            supportedFormat("flac", 44100, 2, Api.MediaPlayerFormatPurpose.MEDIA_PLAYER_FORMAT_PURPOSE_DEFAULT, 2),
            supportedFormat("flac", 48000, 2, Api.MediaPlayerFormatPurpose.MEDIA_PLAYER_FORMAT_PURPOSE_DEFAULT, 2),
            supportedFormat("flac", 96000, 2, Api.MediaPlayerFormatPurpose.MEDIA_PLAYER_FORMAT_PURPOSE_DEFAULT, 2),
            supportedFormat("mp3", 44100, 2, Api.MediaPlayerFormatPurpose.MEDIA_PLAYER_FORMAT_PURPOSE_DEFAULT, 2),
            supportedFormat("mp3", 48000, 2, Api.MediaPlayerFormatPurpose.MEDIA_PLAYER_FORMAT_PURPOSE_DEFAULT, 2),
            supportedFormat("wav", 44100, 2, Api.MediaPlayerFormatPurpose.MEDIA_PLAYER_FORMAT_PURPOSE_DEFAULT, 2),
            supportedFormat("wav", 48000, 2, Api.MediaPlayerFormatPurpose.MEDIA_PLAYER_FORMAT_PURPOSE_DEFAULT, 2),
            supportedFormat("aac", 44100, 2, Api.MediaPlayerFormatPurpose.MEDIA_PLAYER_FORMAT_PURPOSE_DEFAULT, 2),
            supportedFormat("ogg", 44100, 2, Api.MediaPlayerFormatPurpose.MEDIA_PLAYER_FORMAT_PURPOSE_DEFAULT, 2),
        )
        // WAV first so HA's tts.kokoro streaming WAV is delivered direct
        // to ExoPlayer. Going through ffmpeg_proxy to transcode to MP3
        // hits a RIFF-header incompatibility in Kokoro's streaming
        // output (HA logs: "invalid start code [0][0][0][0] in RIFF
        // header"), and the announcement fails.
        // FLAC first (was WAV): HA's ffmpeg_proxy streams WAV with a bogus
        // ~13.5 h RIFF length, so ExoPlayer never sees EOS — the announce
        // parked at STATE_READY and the duck only lifted on the 15 s cap.
        // FLAC is self-delimiting, so ExoPlayer gets a clean STATE_ENDED at
        // the real end of speech and unducks immediately. (Verify Kokoro
        // voice replies still transcode cleanly — the old WAV-first note
        // cited a Kokoro streaming-WAV→ffmpeg read failure.)
        val announceFormats = listOf(
            supportedFormat("flac", 44100, 1, Api.MediaPlayerFormatPurpose.MEDIA_PLAYER_FORMAT_PURPOSE_ANNOUNCEMENT, 2),
            supportedFormat("mp3", 44100, 1, Api.MediaPlayerFormatPurpose.MEDIA_PLAYER_FORMAT_PURPOSE_ANNOUNCEMENT, 2),
            supportedFormat("wav", 44100, 1, Api.MediaPlayerFormatPurpose.MEDIA_PLAYER_FORMAT_PURPOSE_ANNOUNCEMENT, 2),
        )

        return Api.ListEntitiesMediaPlayerResponse.newBuilder()
            .setObjectId("android_media_player")
            .setKey(entityKey)
            .setName("Media Player")
            .setIcon("mdi:speaker")
            .setSupportsPause(true)
            .setFeatureFlags(features)
            .addAllSupportedFormats(defaultFormats + announceFormats)
            .build()
    }

    private fun supportedFormat(
        format: String, sampleRate: Int, channels: Int,
        purpose: Api.MediaPlayerFormatPurpose, sampleBytes: Int,
    ): Api.MediaPlayerSupportedFormat =
        Api.MediaPlayerSupportedFormat.newBuilder()
            .setFormat(format)
            .setSampleRate(sampleRate)
            .setNumChannels(channels)
            .setPurpose(purpose)
            .setSampleBytes(sampleBytes)
            .build()

    private fun buildStateResponse(): Api.MediaPlayerStateResponse =
        Api.MediaPlayerStateResponse.newBuilder()
            .setKey(entityKey)
            .setState(Api.MediaPlayerState.forNumber(state.protoValue))
            .setVolume(volume)
            .setMuted(muted)
            .build()

    override fun stop() {
        sendspinBridge?.stop()
        sendspinBridge = null
        handler.removeCallbacks(videoTimeoutRunnable)
        _videoActive.value = false
        _videoPlayer.value = null
        handler.post {
            musicPlayer?.release()
            announcePlayer?.release()
            musicPlayer = null
            announcePlayer = null
            Log.i(tag, "Media player stopped")
        }
    }

    companion object {
        // --- Video overlay state (observed by MainActivity) ---
        // When a play_media URL is a video stream (camera/HLS/etc.), the device
        // renders it fullscreen via ui/VideoScreen bound to this ExoPlayer.
        private val _videoActive = MutableStateFlow(false)
        val videoActive: StateFlow<Boolean> = _videoActive
        private val _videoPlayer = MutableStateFlow<ExoPlayer?>(null)
        val videoPlayer: StateFlow<ExoPlayer?> = _videoPlayer

        /** A play_media URL is video if it looks like a video stream/file. */
        fun isVideoUrl(url: String): Boolean {
            val u = url.lowercase()
            return u.contains(".m3u8") || u.startsWith("rtsp://") ||
                u.endsWith(".mp4") || u.endsWith(".mkv") || u.endsWith(".webm") ||
                u.contains("/stream.m3u8")
        }

        /** Camera streams carry no useful audio — keep video muted by default. */
        private const val VIDEO_MUTED = true
        /** Safety auto-close so a feed can't sit on screen forever. */
        private const val VIDEO_TIMEOUT_MS = 5 * 60_000L

        const val FEATURE_PAUSE = 1          // 1 << 0
        const val FEATURE_VOLUME_SET = 4     // 1 << 2
        const val FEATURE_VOLUME_MUTE = 8    // 1 << 3
        const val FEATURE_PLAY_MEDIA = 512   // 1 << 9
        const val FEATURE_STOP = 4096        // 1 << 12
        const val FEATURE_PLAY = 16384       // 1 << 14
        const val FEATURE_MEDIA_ANNOUNCE = 1048576 // 1 << 20

        // Announcement end-detection (see startAnnounceWatchdog).
        private const val ANNOUNCE_MAX_MS = 15_000L   // hard cap backstop
        private const val ANNOUNCE_POLL_MS = 120L     // monitor tick
        private const val ANNOUNCE_MIN_MS = 700L      // ignore initial buffering before plateau checks
        private const val ANNOUNCE_STALL_MS = 450L    // position flat this long ⇒ ended
        private const val ANNOUNCE_END_EPS_MS = 60L   // "reached duration" slack (small ⇒ no last-syllable clip)
    }
}
