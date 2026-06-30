package com.kai.esphome.feature.voice

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import java.io.Closeable
import java.nio.FloatBuffer
import java.nio.LongBuffer

/**
 * Silero VAD v5 wrapper. Mirrors the VADIterator semantics that
 * `linux_voice_assistant/ambient.py` uses: 512-sample frames @ 16k,
 * stateful, emits Start/End events with hysteresis on silence duration.
 *
 * Bundled model: app/src/main/assets/silero_vad.onnx (the multi-sr v5
 * model from the silero-vad python package).
 */
class SileroVad(
    context: Context,
    private val threshold: Float = 0.5f,
    private val minSilenceMs: Int = 500,
    private val sampleRate: Int = 16000,
) : Closeable {

    sealed class Event {
        object Start : Event()
        object End : Event()
    }

    private val env = OrtEnvironment.getEnvironment()
    private val session: OrtSession

    // State tensors for the v5 model. Shape [2, B=1, 128].
    private var stateBuf = FloatArray(2 * 1 * 128)
    private val srBuf = LongArray(1) { sampleRate.toLong() }
    // Rolling context window — the model takes context (64 @ 16k) + frame
    // (512 @ 16k) = 576 samples per call. Without prepending the context
    // the model silently returns probability ≈ 0 for everything.
    private val contextBuf = FloatArray(CONTEXT_SAMPLES)

    private var triggered = false
    private var silenceSamples = 0
    private val minSilenceSamples = (minSilenceMs * sampleRate) / 1000

    init {
        val bytes = context.assets.open(ASSET_NAME).use { it.readBytes() }
        val opts = OrtSession.SessionOptions().apply {
            setIntraOpNumThreads(1)
            setInterOpNumThreads(1)
        }
        session = env.createSession(bytes, opts)
    }

    /**
     * Feed exactly [FRAME_SAMPLES] float32 samples in [-1,1]. Returns
     * Start/End on a transition, or null otherwise.
     */
    fun process(frame: FloatArray): Event? {
        require(frame.size == FRAME_SAMPLES) {
            "silero v5 @ ${sampleRate}Hz requires exactly $FRAME_SAMPLES samples"
        }
        // context (64) + frame (512) = 576 samples — what the model expects.
        val combined = FloatArray(CONTEXT_SAMPLES + FRAME_SAMPLES)
        System.arraycopy(contextBuf, 0, combined, 0, CONTEXT_SAMPLES)
        System.arraycopy(frame, 0, combined, CONTEXT_SAMPLES, FRAME_SAMPLES)
        // Next call's context = the last 64 samples of this combined window.
        System.arraycopy(combined, combined.size - CONTEXT_SAMPLES, contextBuf, 0, CONTEXT_SAMPLES)
        val inputTensor = OnnxTensor.createTensor(
            env, FloatBuffer.wrap(combined), longArrayOf(1, combined.size.toLong()),
        )
        val stateTensor = OnnxTensor.createTensor(
            env, FloatBuffer.wrap(stateBuf), longArrayOf(2, 1, 128),
        )
        // sr is a SCALAR (rank-0). Passing rank-1 fed garbage to the model
        // and probabilities collapsed to ~0 (no VAD starts ever fired).
        val srTensor = OnnxTensor.createTensor(
            env, LongBuffer.wrap(srBuf), longArrayOf(),
        )
        val inputs = mapOf(
            "input" to inputTensor,
            "state" to stateTensor,
            "sr" to srTensor,
        )
        val prob: Float
        try {
            session.run(inputs).use { result ->
                @Suppress("UNCHECKED_CAST")
                val outArr = result[0].value as Array<FloatArray>
                prob = outArr[0][0]
                @Suppress("UNCHECKED_CAST")
                val newState = result[1].value as Array<Array<FloatArray>>
                // Flatten [2,1,128] back into stateBuf (column-major write).
                var k = 0
                for (i in 0..1) for (j in 0 until 128) {
                    stateBuf[k++] = newState[i][0][j]
                }
            }
        } finally {
            inputTensor.close()
            stateTensor.close()
            srTensor.close()
        }

        // Hysteresis: start once prob >= threshold, end once we've seen
        // minSilenceSamples worth of sub-threshold frames after a start.
        if (prob >= threshold) {
            silenceSamples = 0
            if (!triggered) {
                triggered = true
                return Event.Start
            }
        } else if (triggered) {
            silenceSamples += FRAME_SAMPLES
            if (silenceSamples >= minSilenceSamples) {
                triggered = false
                silenceSamples = 0
                return Event.End
            }
        }
        return null
    }

    /** Reset state — used after force-finalizing a too-long segment. */
    fun reset() {
        stateBuf.fill(0f)
        contextBuf.fill(0f)
        triggered = false
        silenceSamples = 0
    }

    override fun close() {
        try { session.close() } catch (_: Throwable) {}
    }

    companion object {
        const val FRAME_SAMPLES = 512
        /** Rolling-context width fed before each frame (v5 model spec). */
        const val CONTEXT_SAMPLES = 64
        private const val ASSET_NAME = "silero_vad.onnx"
    }
}
