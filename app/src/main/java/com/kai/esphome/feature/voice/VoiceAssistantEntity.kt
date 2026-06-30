package com.kai.esphome.feature.voice

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.core.content.ContextCompat
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import com.google.protobuf.ByteString
import com.google.protobuf.MessageLite
import com.kai.esphome.feature.FeatureModule
import com.kai.esphome.proto.Api
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * ESPHome voice assistant satellite — matches the Linux Voice Assistant design.
 *
 * Wake word detection is done LOCALLY via Wyoming openWakeWord service on the network.
 * Audio is NOT streamed to HA until after wake word is detected.
 * Pipeline starts with wake_word_phrase set (device-side detection, like Linux VA).
 *
 * Flow:
 * 1. HA subscribes → device starts mic + Wyoming wake word client
 * 2. Mic audio streams to Wyoming openWakeWord for local detection
 * 3. Wake word detected → device sends VoiceAssistantRequest(start=true, wake_word_phrase=...)
 * 4. Device streams mic audio to HA for STT/intent/TTS
 * 5. On TTS_END, device plays TTS URL via MediaPlayer
 * 6. On RUN_END, go back to step 2 (listening for next wake word)
 */
class VoiceAssistantEntity(
    private val context: Context,
    private val broadcast: (MessageLite) -> Unit,
    private val scope: CoroutineScope,
    // openWakeWord runs centrally on the voice-infra host (.40), NOT on-device —
    // 32-bit ARM can't run the onnx models locally, and no tablet ships a
    // Wyoming server host (same host the ambient pipelines target). Empty by
    // default; set it for a device that has a reachable wake-word server.
    private val wyomingHost: String = "",
    private val wyomingPort: Int = 10400,
    // Off by default — see DeviceConfig.wakeWordEnabled. When false we never
    // start the Wyoming client or run model discovery; the mic still feeds the
    // ambient pipeline, and the engage chime/overlay still fires via the
    // FeedbackChannel SSE (which is independent of Wyoming).
    private val wakeWordEnabled: Boolean = false,
) : FeatureModule {

    override val name = "VoiceAssistant"
    private val tag = "VoiceAssistant"

    // Wake word config — populated from Wyoming `describe` (with the
    // pre-discovery fallback below so we never advertise an empty set).
    private val availableWakeWords = mutableListOf(
        Api.VoiceAssistantWakeWord.newBuilder()
            .setId("okay_nabu")
            .setWakeWord("Okay Nabu")
            .addTrainedLanguages("en")
            .build()
    )
    /** Wyoming model id → human phrase, for VoiceAssistantRequest.wake_word_phrase. */
    private val wakeWordPhrases = mutableMapOf("okay_nabu" to "Okay Nabu")
    private val externalWakeWords = mutableMapOf<String, Api.VoiceAssistantExternalWakeWord>()
    private val activeWakeWords = mutableSetOf("okay_nabu")

    // Wyoming wake word client (network-based, like Linux VA's local microWakeWord)
    private var wyomingClient: WyomingWakeWordClient? = null

    // Wake-word-free ambient pipeline (port of linux_voice_assistant/ambient.py).
    // Runs in parallel with Wyoming; replies route back via Muninn → TTS →
    // this device's media_player entity. Self-bleed (uid=="kai") dropped locally.
    //
    // On 64-bit ARM we prefer the on-device Silero VAD path (AmbientPipeline).
    // On 32-bit ARM the onnxruntime SIGBUSes (see
    // [[reference_onnxruntime_armeabiv7a_sigbus]]) so we fall back to
    // server-side VAD on .46:10402 (StreamingAmbientPipeline). Only one is
    // alive at a time; the mic loop tees to whichever consumer is non-null.
    private var ambient: AmbientPipeline? = null
    private var streamingAmbient: StreamingAmbientPipeline? = null

    // Engage-acknowledgement back-channel. In ambient mode the upload path
    // is one-way, so the device never learns the gate decided to respond.
    // This SSE feed from voice-hub fires the instant the gate engages on
    // this device, letting us re-drive the wake-path chime + overlay (the
    // reply audio still arrives separately via Muninn → TTS → media_player).
    private var feedbackChannel: FeedbackChannel? = null

    // Subscription state
    private var haSubscribed = false

    // Pipeline state
    private var pipelineActive = false
    private var isStreamingAudio = false  // true only during active pipeline (after wake word)
    @Volatile private var chimeActive = false  // mutes mic→Wyoming/HA while the "Listening" clip plays
    @Volatile private var recentWakeChimeUntil = 0L  // suppresses the duplicate ambient-engage chime after a local wake chime
    private var ttsUrl: String? = null
    private var ttsPlayed = false
    private var continueConversation = false

    // Jobs & audio
    private var micJob: Job? = null
    private var audioRecord: AudioRecord? = null
    private var ttsPlayer: ExoPlayer? = null
    private val mainHandler = Handler(Looper.getMainLooper())
    private var ttsWatchdog: Runnable? = null
    private var ttsOnComplete: (() -> Unit)? = null
    private var ttsCompleted = false
    private var ttsDownloadJob: Job? = null
    private var ttsCacheFile: java.io.File? = null

    // Mic config — 16kHz 16-bit mono PCM
    private val sampleRate = 16000
    private val channelIn = AudioFormat.CHANNEL_IN_MONO
    private val encoding = AudioFormat.ENCODING_PCM_16BIT
    private val chunkSize = 1024

    val isSubscribed: Boolean get() = haSubscribed
    val isActive: Boolean get() = pipelineActive

    init {
        WakeChime.init(context)
        // React to the mic-mute switch (HA-controlled, persisted across
        // reboots). Mute → release AudioRecord (kills the green privacy
        // indicator + stops feeding Wyoming/ambient/HA). Unmute → restart
        // capture if HA is still subscribed. Wyoming + ambient stay alive
        // across the toggle; they just see no audio while muted.
        scope.launch {
            MicMuteSwitch.isMuted.collect { muted ->
                if (muted) {
                    Log.i(tag, "Mic muted — releasing capture")
                    pipelineActive = false
                    isStreamingAudio = false
                    chimeActive = false
                    stopMic()
                } else if (haSubscribed) {
                    Log.i(tag, "Mic unmuted — restarting capture")
                    startMic()
                }
            }
        }
        // Discover wake words from Wyoming once on startup. The result
        // populates both the HA-advertised list and the active set the
        // Wyoming client uses for its Detect event. Skipped entirely when the
        // wake path is disabled — we keep the static fallback wake word so the
        // HA config response still advertises a sane (unused) entry.
        if (wakeWordEnabled) scope.launch(Dispatchers.IO) {
            val models = WyomingWakeWordClient.discoverModels(wyomingHost, wyomingPort)
            if (models.isEmpty()) {
                Log.w(tag, "Wake word discovery returned nothing — keeping fallback")
                return@launch
            }
            Log.i(tag, "Discovered ${models.size} wake words: ${models.map { it.id }}")
            availableWakeWords.clear()
            wakeWordPhrases.clear()
            // Skip the "stop" model — it's a control word, not a wake word
            for (m in models.filter { !it.id.equals("stop", ignoreCase = true) }) {
                val builder = Api.VoiceAssistantWakeWord.newBuilder()
                    .setId(m.id)
                    .setWakeWord(m.phrase)
                if (m.languages.isEmpty()) builder.addTrainedLanguages("en")
                else m.languages.forEach { builder.addTrainedLanguages(it) }
                availableWakeWords.add(builder.build())
                wakeWordPhrases[m.id] = m.phrase
            }
            // Default active = the first discovered model if our fallback
            // isn't actually offered by the server.
            if (activeWakeWords.none { it in wakeWordPhrases.keys }) {
                activeWakeWords.clear()
                wakeWordPhrases.keys.firstOrNull()?.let { activeWakeWords.add(it) }
            }
            // If we're already listening, push the new active set so
            // Wyoming's Detect filter matches what HA sees.
            wyomingClient?.setActiveNames(activeWakeWords.toList())
        }
    }

    override fun handleMessage(msg: MessageLite): List<MessageLite> {
        return when (msg) {
            is Api.SubscribeVoiceAssistantRequest -> {
                haSubscribed = msg.subscribe
                Log.i(tag, "HA subscribe=$haSubscribed flags=${msg.flags}")
                if (haSubscribed) {
                    startListening()
                } else {
                    stopAll()
                }
                emptyList()
            }
            is Api.VoiceAssistantResponse -> {
                handlePipelineResponse(msg)
                emptyList()
            }
            is Api.VoiceAssistantEventResponse -> {
                handleEvent(msg)
                emptyList()
            }
            is Api.VoiceAssistantAudio -> {
                emptyList() // No SPEAKER flag — we don't receive raw audio
            }
            is Api.VoiceAssistantAnnounceRequest -> {
                handleAnnouncement(msg)
                emptyList()
            }
            is Api.VoiceAssistantTimerEventResponse -> {
                Log.i(tag, "Timer event: ${msg.eventType} id=${msg.timerId}")
                emptyList()
            }
            is Api.VoiceAssistantConfigurationRequest -> {
                listOf(buildConfigurationResponse(msg))
            }
            is Api.VoiceAssistantSetConfiguration -> {
                activeWakeWords.clear()
                activeWakeWords.addAll(msg.activeWakeWordsList)
                Log.i(tag, "Active wake words set: $activeWakeWords")
                // Push the new active set down to Wyoming so its Detect
                // event filter matches HA's selection.
                wyomingClient?.setActiveNames(activeWakeWords.toList())
                emptyList()
            }
            else -> emptyList()
        }
    }

    // --- Mic + Wake Word Listening (always-on when HA subscribed) ---

    /**
     * Start mic and Wyoming wake word client.
     * Mic audio goes to Wyoming for wake word detection.
     * Audio is NOT sent to HA until wake word is detected.
     */
    private fun startListening() {
        if (!hasMicPermission()) {
            Log.e(tag, "No RECORD_AUDIO permission")
            return
        }
        if (micJob != null) return // already listening

        // Connect to Wyoming openWakeWord service with the currently
        // selected wake word names (synced from HA's UI selection). Skipped
        // when the wake path is disabled (the default) — leaving wyomingClient
        // null makes the mic-loop sendAudio a no-op and avoids the dead-server
        // reconnect hot-loop. Ambient + the engage chime/overlay run regardless.
        if (wakeWordEnabled) {
            wyomingClient = WyomingWakeWordClient(
                wyomingHost,
                wyomingPort,
                activeWakeWords.toList(),
            ) { wakeWord ->
                onWakeWordDetected(wakeWord)
            }
            wyomingClient?.start(scope)
        }

        // Ambient pipeline (parallel to wake). deviceId derives from
        // android.os.Build.MODEL so the SAME APK on every device
        // self-attributes correctly (must match a [[devices]] id in
        // muninn.toml). 64-bit ARM tries on-device Silero first; on
        // any init exception OR on 32-bit ARM (where onnxruntime
        // SIGBUSes — see [[reference_onnxruntime_armeabiv7a_sigbus]])
        // we fall back to server-side VAD on vad-stream :10402.
        // deviceId derives from android.os.Build.MODEL so the SAME APK on
        // every device self-attributes correctly (must match a [[devices]]
        // id in muninn.toml). Used by both ambient upload AND the feedback
        // back-channel so voice-hub's per-device push lands here.
        val deviceId = android.os.Build.MODEL.lowercase().replace(" ", "-")
        if (ambient == null && streamingAmbient == null) {
            val is64Bit = android.os.Build.SUPPORTED_64_BIT_ABIS.isNotEmpty()
            if (is64Bit) {
                try {
                    ambient = AmbientPipeline(
                        context, scope,
                        AmbientPipeline.Config(deviceId = deviceId),
                    )
                    Log.i(tag, "Ambient: local Silero VAD path ($deviceId)")
                } catch (e: Throwable) {
                    Log.e(tag, "AmbientPipeline init failed; falling back to server VAD: ${e.message}", e)
                    ambient = null
                }
            }
            if (ambient == null) {
                try {
                    streamingAmbient = StreamingAmbientPipeline(
                        scope,
                        StreamingAmbientPipeline.Config(deviceId = deviceId),
                    )
                    Log.i(tag, "Ambient: server-side VAD path ($deviceId, abis=${android.os.Build.SUPPORTED_ABIS.joinToString()})")
                } catch (e: Throwable) {
                    Log.e(tag, "StreamingAmbientPipeline init failed: ${e.message}", e)
                    streamingAmbient = null
                }
            }
        }

        // Engage-acknowledgement feed (voice-hub SSE). Independent of which
        // ambient path is active — it just needs this device's id. Fires the
        // chime + "listening" overlay the moment the gate engages.
        if (feedbackChannel == null) {
            feedbackChannel = FeedbackChannel(scope, deviceId) { reason, persona ->
                onAmbientEngage(reason, persona)
            }.also { it.start() }
            Log.i(tag, "Feedback channel started ($deviceId)")
        }

        // Start mic — audio goes to Wyoming AND to HA (when pipeline active)
        startMic()
        Log.i(tag, "Listening (wake=${if (wakeWordEnabled) "Wyoming@$wyomingHost:$wyomingPort" else "disabled"}, ambient=${ambient != null || streamingAmbient != null})")
    }

    private fun startMic() {
        if (micJob != null) return
        if (MicMuteSwitch.isMuted.value) {
            Log.i(tag, "Mic muted — skipping startMic")
            return
        }

        val bufferSize = AudioRecord.getMinBufferSize(sampleRate, channelIn, encoding)
            .coerceAtLeast(chunkSize * 4)

        try {
            @Suppress("MissingPermission")
            audioRecord = AudioRecord(
                MediaRecorder.AudioSource.VOICE_RECOGNITION,
                sampleRate, channelIn, encoding, bufferSize
            )
        } catch (e: SecurityException) {
            Log.e(tag, "No mic permission: ${e.message}")
            return
        }

        if (audioRecord?.state != AudioRecord.STATE_INITIALIZED) {
            Log.e(tag, "AudioRecord failed to initialize")
            audioRecord?.release()
            audioRecord = null
            return
        }

        audioRecord?.startRecording()
        Log.i(tag, "Mic started")

        micJob = scope.launch(Dispatchers.IO) {
            val buffer = ByteArray(chunkSize)
            try {
                while (isActive && audioRecord?.recordingState == AudioRecord.RECORDSTATE_RECORDING) {
                    val read = audioRecord?.read(buffer, 0, buffer.size) ?: break
                    if (read > 0) {
                        // Always send to Wyoming for wake word detection,
                        // except while the "Listening" clip is playing —
                        // otherwise Wyoming may retrigger on our own audio.
                        if (!chimeActive) {
                            wyomingClient?.sendAudio(buffer, read)
                            // Same gate: skip our own chime audio so the
                            // ambient VAD doesn't capture the "Listening"
                            // clip as a speech segment. Exactly one of
                            // ambient/streamingAmbient is non-null.
                            ambient?.submit(buffer, read)
                            streamingAmbient?.submit(buffer, read)
                        }

                        // Publish mic level when the overlay wants it
                        // (cheap; only computed during pipeline capture)
                        if (isStreamingAudio) {
                            _micLevel.value = rmsLevel(buffer, read)
                            broadcast(Api.VoiceAssistantAudio.newBuilder()
                                .setData(ByteString.copyFrom(buffer, 0, read))
                                .setEnd(false)
                                .build())
                        } else if (_micLevel.value != 0f) {
                            _micLevel.value = 0f
                        }
                    }
                }
            } catch (e: Exception) {
                Log.e(tag, "Mic error: ${e.message}")
            }
        }
    }

    private fun rmsLevel(buffer: ByteArray, length: Int): Float {
        // 16-bit LE PCM → RMS → normalized 0..1 with light log compression
        var sumSq = 0.0
        var i = 0
        val n = length and 1.inv()
        while (i < n) {
            val lo = buffer[i].toInt() and 0xff
            val hi = buffer[i + 1].toInt()
            val s = (hi shl 8) or lo
            sumSq += (s * s).toDouble()
            i += 2
        }
        val samples = n / 2
        if (samples == 0) return 0f
        val rms = kotlin.math.sqrt(sumSq / samples) / 32768.0
        // Compress so normal speech lands around 0.5-0.8
        return (kotlin.math.ln(1.0 + 9.0 * rms) / kotlin.math.ln(10.0)).toFloat()
            .coerceIn(0f, 1f)
    }

    private fun stopMic() {
        micJob?.cancel()
        micJob = null
        try {
            audioRecord?.stop()
            audioRecord?.release()
        } catch (_: Exception) {}
        audioRecord = null
    }

    // --- Wake Word Detection (from Wyoming) ---

    private fun onWakeWordDetected(wakeWord: String) {
        if (pipelineActive) {
            Log.d(tag, "Ignoring wake word — capture already in progress")
            return
        }
        if (!haSubscribed) {
            Log.d(tag, "Ignoring wake word — not subscribed (mic idle)")
            return
        }

        val phrase = wakeWordPhrases[wakeWord] ?: wakeWord
        Log.i(tag, "Wake word detected: $wakeWord — routing to Muninn (ambient)")

        // Route through Muninn, NOT HA Assist. Arm the ambient pipeline so the
        // command spoken after the wake word is forwarded to Muninn with
        // `wake_word` set (voice-hub bypasses its "is this for Kai?" gate).
        // Muninn is the brain and controls HA via its own tools; the spoken
        // reply returns via Muninn → TTS → this device's media_player. We never
        // start the HA Assist pipeline (no VoiceAssistantRequest broadcast).
        ambient?.triggerWake(phrase)
        streamingAmbient?.triggerWake(phrase)

        // Local feedback: chime + "listening" overlay. Note when we chimed so
        // the voice-hub engage SSE (which arrives ~1s later for the SAME
        // utterance) doesn't double-chime via onAmbientEngage.
        pipelineActive = true
        val muteMs = WakeChime.play()
        chimeActive = muteMs > 0
        recentWakeChimeUntil = System.currentTimeMillis() + WAKE_CHIME_DEDUP_MS
        setUiState(UiState.LISTENING)

        scope.launch {
            if (muteMs > 0) {
                // Mute mic during the chime so neither Wyoming retriggers nor
                // the ambient VAD captures the clip as the command.
                delay(muteMs)
                chimeActive = false
            }
            // Short re-trigger debounce, then release. The ambient pipeline's
            // own wake window (10s) still tags whenever the command lands.
            delay(WAKE_DEBOUNCE_MS)
            pipelineActive = false
            delay(ACK_VISIBLE_MS)
            if (_uiState.value == UiState.LISTENING && !pipelineActive) {
                setUiState(UiState.IDLE)
            }
        }
    }

    // --- Ambient Engage Acknowledgement (wake-word-free path) ---

    /**
     * Fired by [FeedbackChannel] when the voice-hub gate engages on this
     * device (e.g. "Hey Butler, …"). Surfaces the same "listening" chime +
     * overlay the wake path uses, so the user gets immediate feedback that
     * Kai heard them.
     *
     * Deliberately does NOT start the HA wake pipeline: ambient replies come
     * back via Muninn → TTS → media_player, not VoiceAssistant pipeline
     * events, so we only show the acknowledgement and settle back to idle.
     */
    private fun onAmbientEngage(reason: String, persona: String?) {
        // A wake pipeline already running owns the UI + mic — don't clobber
        // it (a muted mic during a run also couldn't have produced this).
        if (pipelineActive) return

        // If a local wake word just chimed for this same utterance, the
        // voice-hub engage SSE is a duplicate — show the overlay but don't
        // chime again.
        val wakeJustChimed = System.currentTimeMillis() < recentWakeChimeUntil
        val muteMs = if (wakeJustChimed) 0 else WakeChime.play()
        if (muteMs > 0) {
            // Mute mic while the chime plays so the ambient VAD doesn't
            // capture it as speech and loop a phantom engage (mirrors wake).
            chimeActive = true
            scope.launch {
                delay(muteMs)
                chimeActive = false
            }
        }
        setUiState(UiState.LISTENING)
        Log.i(tag, "Ambient engage ack (reason=$reason persona=$persona chime=${!wakeJustChimed})")

        // No pipeline events arrive on the ambient path to advance the
        // overlay, so auto-settle back to idle after a short ack window.
        scope.launch {
            delay(ACK_VISIBLE_MS)
            if (_uiState.value == UiState.LISTENING && !pipelineActive) {
                setUiState(UiState.IDLE)
            }
        }
    }

    // --- Pipeline Response ---

    private fun handlePipelineResponse(msg: Api.VoiceAssistantResponse) {
        if (msg.error) {
            Log.e(tag, "Pipeline error from HA")
            pipelineActive = false
            isStreamingAudio = false
            return
        }
        Log.i(tag, "Pipeline confirmed, port=${msg.port}")
    }

    // --- Voice Events (from HA) ---

    private fun handleEvent(msg: Api.VoiceAssistantEventResponse) {
        val dataMap = msg.dataList.associate { it.name to it.value }
        Log.i(tag, "Event: ${msg.eventType} $dataMap")

        when (msg.eventType) {
            Api.VoiceAssistantEvent.VOICE_ASSISTANT_RUN_START -> {
                ttsUrl = dataMap["url"]
                ttsPlayed = false
                continueConversation = false
                pipelineActive = true
            }
            Api.VoiceAssistantEvent.VOICE_ASSISTANT_STT_VAD_END,
            Api.VoiceAssistantEvent.VOICE_ASSISTANT_STT_END -> {
                isStreamingAudio = false
                setUiState(UiState.PROCESSING)
            }
            Api.VoiceAssistantEvent.VOICE_ASSISTANT_INTENT_END -> {
                // Force follow-up listening after every reply — user wants
                // always-on conversational mode (no wake word needed between
                // turns). HA's VAD decides when to stop the follow-up run
                // if nothing is said.
                continueConversation = true
            }
            Api.VoiceAssistantEvent.VOICE_ASSISTANT_TTS_END -> {
                ttsUrl = dataMap["url"]
                setUiState(UiState.RESPONDING)
                playTts()
            }
            Api.VoiceAssistantEvent.VOICE_ASSISTANT_RUN_END -> {
                isStreamingAudio = false
                pipelineActive = false
                Log.i(tag, "Pipeline complete")
                if (!ttsPlayed) {
                    // No TTS in this run — we can drop to idle immediately.
                    ttsFinished()
                    if (!continueConversation) setUiState(UiState.IDLE)
                }
                // If ttsPlayed is true, the RESPONDING state stays until
                // the local ExoPlayer actually finishes the downloaded
                // file (see ttsFinished()).
                ttsPlayed = false
            }
            Api.VoiceAssistantEvent.VOICE_ASSISTANT_ERROR -> {
                Log.e(tag, "Pipeline error: ${dataMap["code"]} ${dataMap["message"]}")
                pipelineActive = false
                isStreamingAudio = false
                finishTtsPlayback("pipeline_error")
                setUiState(UiState.ERROR)
            }
            else -> {}
        }
    }

    // --- TTS Playback ---

    private fun playTts() {
        val url = ttsUrl
        if (url.isNullOrEmpty() || ttsPlayed) return
        ttsPlayed = true
        Log.i(tag, "Playing TTS: $url")
        playUrl(url) { ttsFinished() }
    }

    private fun ttsFinished() {
        pipelineActive = false
        broadcast(Api.VoiceAssistantAnnounceFinished.newBuilder()
            .setSuccess(true)
            .build())

        if (continueConversation) {
            Log.i(tag, "Continuing conversation")
            pipelineActive = true
            isStreamingAudio = true
            setUiState(UiState.LISTENING)
            broadcast(Api.VoiceAssistantRequest.newBuilder()
                .setStart(true)
                .build())
        } else {
            setUiState(UiState.IDLE)
        }
        // Wake word listening continues automatically (mic still running)
    }

    // --- Announcements ---

    private fun handleAnnouncement(msg: Api.VoiceAssistantAnnounceRequest) {
        Log.i(tag, "Announcement: mediaId=${msg.mediaId} text=${msg.text}")
        continueConversation = msg.startConversation

        val urls = mutableListOf<String>()
        if (msg.preannounceMediaId.isNotEmpty()) urls.add(msg.preannounceMediaId)
        if (msg.mediaId.isNotEmpty()) urls.add(msg.mediaId)

        if (urls.isEmpty()) {
            ttsFinished()
            return
        }

        playUrlChain(urls) { ttsFinished() }
    }

    // --- Audio URL Playback ---

    private fun playUrl(url: String, onComplete: () -> Unit) {
        ttsOnComplete = onComplete
        ttsCompleted = false

        // For HTTP(S) URLs: download first, then play the local file.
        // Kokoro's streaming WAV has a 13.5 h placeholder RIFF length and
        // no Content-Length, so ExoPlayer never reaches STATE_ENDED when
        // pointed at the URL directly. Feeding it a finished file makes
        // end-of-stream detection work naturally.
        if (url.startsWith("http://") || url.startsWith("https://")) {
            cancelTtsDownload()
            ttsDownloadJob = scope.launch(Dispatchers.IO) {
                val file = try {
                    downloadToCache(url)
                } catch (e: Exception) {
                    Log.e(tag, "TTS download failed: ${e.message}")
                    mainHandler.post { finishTtsPlayback("download_failed") }
                    return@launch
                }
                if (!isActive) { file.delete(); return@launch }
                mainHandler.post { startExoPlayback(android.net.Uri.fromFile(file), file) }
            }
        } else {
            mainHandler.post { startExoPlayback(android.net.Uri.parse(url), null) }
        }
    }

    private fun startExoPlayback(uri: android.net.Uri, cacheFile: java.io.File?) {
        releaseTtsPlayer()
        ttsCacheFile = cacheFile
        try {
            val player = ExoPlayer.Builder(context).build().apply {
                // USAGE_MEDIA (not USAGE_ASSISTANT): Android 14+ audio
                // hardening silently mutes USAGE_ASSISTANT playback from
                // background-ish processes, and ExoPlayer's auto
                // audio-focus only supports MEDIA/GAME anyway.
                setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(C.USAGE_MEDIA)
                        .setContentType(C.AUDIO_CONTENT_TYPE_SPEECH)
                        .build(),
                    /* handleAudioFocus = */ true,
                )
                addListener(ttsListener)
                setMediaItem(MediaItem.fromUri(uri))
                prepare()
                play()
            }
            ttsPlayer = player
            // Long failsafe only — the real end-of-stream signal now
            // comes from ExoPlayer's STATE_ENDED on the finished file.
            startTtsWatchdog(uri.toString())
        } catch (e: Exception) {
            Log.e(tag, "Failed to play URL: ${e.message}")
            finishTtsPlayback("exception")
        }
    }

    private fun downloadToCache(url: String): java.io.File {
        val cacheDir = java.io.File(context.cacheDir, "tts").apply { mkdirs() }
        val ext = url.substringAfterLast('.', "bin")
            .substringBefore('?').take(5).ifEmpty { "bin" }
        val outFile = java.io.File(cacheDir, "tts_${System.currentTimeMillis()}.$ext")
        val conn = (java.net.URL(url).openConnection() as java.net.HttpURLConnection).apply {
            connectTimeout = 5_000
            readTimeout = 30_000
            requestMethod = "GET"
        }
        try {
            conn.connect()
            val code = conn.responseCode
            if (code !in 200..299) error("HTTP $code")
            conn.inputStream.use { input ->
                outFile.outputStream().use { out -> input.copyTo(out) }
            }
        } finally {
            conn.disconnect()
        }
        Log.i(tag, "TTS downloaded ${outFile.length()}B from $url")
        return outFile
    }

    private fun cancelTtsDownload() {
        ttsDownloadJob?.cancel()
        ttsDownloadJob = null
    }

    private val ttsListener = object : Player.Listener {
        override fun onPlaybackStateChanged(playbackState: Int) {
            if (playbackState == Player.STATE_ENDED) {
                Log.d(tag, "TTS playback ended")
                finishTtsPlayback("ended")
            }
        }
        override fun onPlayerError(error: PlaybackException) {
            Log.e(tag, "TTS playback error: ${error.errorCodeName} ${error.message}")
            finishTtsPlayback("error")
        }
    }

    /**
     * Failsafe watchdog. Real end-of-stream comes from ExoPlayer's
     * STATE_ENDED on the downloaded file; this just protects against a
     * pathological stall (network hang mid-download, player deadlock, etc.)
     * so the satellite doesn't stay in "responding" forever.
     */
    private fun startTtsWatchdog(url: String) {
        stopTtsWatchdog()
        val r = Runnable {
            Log.w(tag, "TTS watchdog failsafe fired ($url)")
            finishTtsPlayback("failsafe_timeout")
        }
        ttsWatchdog = r
        mainHandler.postDelayed(r, 120_000L)
    }

    private fun stopTtsWatchdog() {
        ttsWatchdog?.let { mainHandler.removeCallbacks(it) }
        ttsWatchdog = null
    }

    private fun finishTtsPlayback(reason: String) {
        if (ttsCompleted) return
        ttsCompleted = true
        Log.d(tag, "TTS finish: $reason")
        val cb = ttsOnComplete
        ttsOnComplete = null
        stopTtsWatchdog()
        cancelTtsDownload()
        releaseTtsPlayer()
        ttsCacheFile?.let { try { it.delete() } catch (_: Exception) {} }
        ttsCacheFile = null
        cb?.invoke()
    }

    private fun playUrlChain(urls: List<String>, onAllComplete: () -> Unit) {
        if (urls.isEmpty()) { onAllComplete(); return }
        playUrl(urls.first()) { playUrlChain(urls.drop(1), onAllComplete) }
    }

    private fun releaseTtsPlayer() {
        val p = ttsPlayer ?: return
        ttsPlayer = null
        try {
            p.removeListener(ttsListener)
            p.release()
        } catch (_: Exception) {}
    }

    // --- Wake Word Configuration ---

    private fun buildConfigurationResponse(
        request: Api.VoiceAssistantConfigurationRequest
    ): Api.VoiceAssistantConfigurationResponse {
        val wakeWords = mutableListOf<Api.VoiceAssistantWakeWord>()
        wakeWords.addAll(availableWakeWords)

        for (eww in request.externalWakeWordsList) {
            wakeWords.add(
                Api.VoiceAssistantWakeWord.newBuilder()
                    .setId(eww.id)
                    .setWakeWord(eww.wakeWord)
                    .addAllTrainedLanguages(eww.trainedLanguagesList)
                    .build()
            )
            externalWakeWords[eww.id] = eww
        }

        Log.i(tag, "Config response: ${wakeWords.size} wake words, active=$activeWakeWords")
        return Api.VoiceAssistantConfigurationResponse.newBuilder()
            .addAllAvailableWakeWords(wakeWords)
            .addAllActiveWakeWords(activeWakeWords.toList())
            .setMaxActiveWakeWords(2)
            .build()
    }

    // --- Lifecycle ---

    private fun stopAll() {
        isStreamingAudio = false
        pipelineActive = false
        chimeActive = false
        stopMic()
        wyomingClient?.stop()
        wyomingClient = null
        ambient?.stop()
        ambient = null
        streamingAmbient?.stop()
        streamingAmbient = null
        feedbackChannel?.stop()
        feedbackChannel = null
        cancelTtsDownload()
        mainHandler.post {
            stopTtsWatchdog()
            releaseTtsPlayer()
            ttsOnComplete = null
            ttsCompleted = true
            ttsCacheFile?.let { try { it.delete() } catch (_: Exception) {} }
            ttsCacheFile = null
        }
        _uiState.value = UiState.IDLE
        _micLevel.value = 0f
    }

    private fun hasMicPermission(): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
                PackageManager.PERMISSION_GRANTED

    override fun onClientDisconnected() {
        haSubscribed = false
        stopAll()
    }

    override fun stop() {
        stopAll()
        WakeChime.release()
    }

    private fun setUiState(state: UiState) {
        _uiState.value = state
        if (state == UiState.ERROR) {
            // Auto-clear error state after 2s so the overlay doesn't stick
            scope.launch {
                delay(2_000)
                if (_uiState.value == UiState.ERROR) _uiState.value = UiState.IDLE
            }
        }
    }

    /** UI state for the on-screen voice-assistant overlay. */
    enum class UiState { IDLE, LISTENING, PROCESSING, RESPONDING, ERROR }

    companion object {
        // How long the "listening" overlay stays up for an ambient engage
        // ack before settling back to idle (no pipeline events advance it).
        private const val ACK_VISIBLE_MS = 2500L

        // Wake → Muninn routing: re-trigger debounce after a wake word, and the
        // window during which the voice-hub engage SSE for the SAME utterance is
        // treated as already-chimed (so we don't chime twice).
        private const val WAKE_DEBOUNCE_MS = 2500L
        private const val WAKE_CHIME_DEDUP_MS = 6000L

        const val FEATURE_VOICE_ASSISTANT = 1 shl 0  // 1
        const val FEATURE_API_AUDIO = 1 shl 2        // 4
        const val FEATURE_TIMERS = 1 shl 3            // 8
        const val FEATURE_ANNOUNCE = 1 shl 4           // 16
        const val FEATURE_START_CONVERSATION = 1 shl 5 // 32

        fun featureFlags(): Int =
            FEATURE_VOICE_ASSISTANT or FEATURE_API_AUDIO or
                    FEATURE_ANNOUNCE or FEATURE_START_CONVERSATION or FEATURE_TIMERS

        private val _uiState = MutableStateFlow(UiState.IDLE)
        /** Observable UI state for the overlay Activity. */
        val uiState: StateFlow<UiState> = _uiState

        private val _micLevel = MutableStateFlow(0f)
        /** Normalized mic level 0..1, updated while listening. */
        val micLevel: StateFlow<Float> = _micLevel
    }
}
