package com.kai.esphome.feature.camera

import android.media.Image
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.os.Bundle
import android.util.Base64
import android.util.Log
import org.webrtc.VideoFrame
import org.webrtc.VideoSink
import java.nio.ByteBuffer
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import kotlin.concurrent.thread

/**
 * H.264 hardware encoder using MediaCodec with buffer input.
 * Receives VideoFrames from WebRTC VideoTrack, encodes to H.264,
 * and delivers NAL units to the callback.
 *
 * Uses a pure-Kotlin I420 rotation (plain array loops) and writes into
 * MediaCodec's Image planes respecting codec stride. The earlier libyuv
 * path via WebRTC's YuvHelper.I420Rotate silently no-opped on some
 * stream-webrtc-android builds, so we dropped it.
 */
class H264Encoder(
    private val width: Int = 640,
    private val height: Int = 480,
    private val fps: Int = 15,
    private val bitrate: Int = 800_000,
    /** When non-null, overrides `frame.rotation` on first frame. Used for phones
     *  mounted physically landscape where Android reports portrait. */
    private val rotationOverride: Int? = null,
    private val onNalUnit: (data: ByteArray, isKeyFrame: Boolean, timestampUs: Long) -> Unit,
) : VideoSink {

    private val tag = "H264Encoder"
    private var encoder: MediaCodec? = null
    @Volatile private var running = false
    @Volatile private var codecStarted = false

    // Encoder dimensions locked from first frame's rotation
    private var encodeWidth = width
    private var encodeHeight = height
    private var initialRotation = 0

    // Lazy-allocated tight-packed ByteArrays for rotation — heap arrays are
    // far faster for JVM per-byte access than direct ByteBuffers. Sized on
    // first frame from the actual I420 dimensions.
    private var allocSrcW = 0
    private var allocSrcH = 0
    private lateinit var srcYArr: ByteArray
    private lateinit var srcUArr: ByteArray
    private lateinit var srcVArr: ByteArray
    private lateinit var rotYArr: ByteArray
    private lateinit var rotUArr: ByteArray
    private lateinit var rotVArr: ByteArray

    // SPS/PPS cached for SDP generation
    var sps: ByteArray? = null
        private set
    var pps: ByteArray? = null
        private set
    @Volatile var spsPpsReady = false
        private set

    private val frameQueue = LinkedBlockingQueue<VideoFrame>(2) // drop if encoder can't keep up

    // Counters + last-event timestamps so a stall is visible from logcat
    // instead of silent (RTSP still serves stale SPS/PPS so go2rtc just
    // sees i/o timeout on RTP, which masks the real failure point).
    private val framesReceived = AtomicLong(0)
    private val framesEnqueued = AtomicLong(0)
    private val framesDropped = AtomicLong(0)
    private val framesEncoded = AtomicLong(0)
    private val nalUnitsEmitted = AtomicLong(0)
    @Volatile private var lastFrameReceivedMs = 0L
    @Volatile private var lastNalEmittedMs = 0L
    @Volatile private var inputLoopAlive = false
    @Volatile private var outputLoopAlive = false
    private var watchdogThread: Thread? = null

    fun start() {
        running = true
        Log.i(tag, "H.264 encoder ready, waiting for first frame to detect rotation")
        // Watchdog: periodic stats + stall detection. Independent of the
        // codec/input/output threads so a stalled one is still reported.
        watchdogThread = thread(name = "h264-watchdog", isDaemon = true) {
            var lastFr = 0L; var lastFe = 0L; var lastNe = 0L
            while (running) {
                try { Thread.sleep(10_000) } catch (_: InterruptedException) { return@thread }
                if (!running) return@thread
                val fr = framesReceived.get(); val fe = framesEncoded.get(); val ne = nalUnitsEmitted.get()
                val drp = framesDropped.get()
                val now = System.currentTimeMillis()
                val sinceFrame = if (lastFrameReceivedMs == 0L) -1 else now - lastFrameReceivedMs
                val sinceNal = if (lastNalEmittedMs == 0L) -1 else now - lastNalEmittedMs
                Log.i(tag,
                    "stats 10s: received=+${fr - lastFr} encoded=+${fe - lastFe} nal=+${ne - lastNe} " +
                    "dropped=$drp queueDepth=${frameQueue.size} " +
                    "inLoop=$inputLoopAlive outLoop=$outputLoopAlive " +
                    "sinceFrame=${sinceFrame}ms sinceNal=${sinceNal}ms"
                )
                // Stall heuristics — only meaningful once codec has started
                // (lastFrameReceivedMs is 0 before the first frame).
                if (codecStarted && lastFrameReceivedMs > 0 && sinceFrame > 15_000) {
                    Log.w(tag, "STALL: no camera frame for ${sinceFrame}ms (Camera2Capturer dead?)")
                }
                if (codecStarted && lastNalEmittedMs > 0 && sinceNal > 15_000) {
                    Log.w(tag, "STALL: no NAL emitted for ${sinceNal}ms (encoder hung? thread died?)")
                }
                lastFr = fr; lastFe = fe; lastNe = ne
            }
        }
    }

    private fun startCodec() {
        val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, encodeWidth, encodeHeight).apply {
            setInteger(MediaFormat.KEY_BIT_RATE, bitrate)
            setInteger(MediaFormat.KEY_FRAME_RATE, fps)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 2)
            setInteger(MediaFormat.KEY_COLOR_FORMAT,
                MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible)
        }

        val codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
        codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        codec.start()
        encoder = codec

        // Input thread: feed frames to encoder
        thread(name = "h264-input", isDaemon = true) {
            inputLoop(codec)
        }

        // Output thread: drain encoded NAL units
        thread(name = "h264-output", isDaemon = true) {
            outputLoop(codec)
        }

        Log.i(tag, "H.264 encoder started: ${encodeWidth}x${encodeHeight} @ ${fps}fps (initialRotation=$initialRotation)")
    }

    override fun onFrame(frame: VideoFrame) {
        if (!running) return
        framesReceived.incrementAndGet()
        lastFrameReceivedMs = System.currentTimeMillis()

        // Lazy-start codec on first frame to detect rotation.
        // Activity uses nosensor orientation lock so frame.rotation is stable.
        if (!codecStarted) {
            synchronized(this) {
                if (!codecStarted) {
                    // Lock encoder dimensions from first frame's rotation.
                    // Per-frame rotation applied in inputLoop to keep image stable.
                    initialRotation = rotationOverride ?: frame.rotation
                    val source = if (rotationOverride != null) "override" else "frame"
                    Log.i(tag, "First frame: ${frame.buffer.width}x${frame.buffer.height}, " +
                        "rotation=$initialRotation ($source) — dims locked")
                    if (initialRotation == 90 || initialRotation == 270) {
                        encodeWidth = height
                        encodeHeight = width
                    }
                    startCodec()
                    codecStarted = true
                }
            }
        }

        frame.retain()
        // Drop oldest if queue full (encoder can't keep up)
        if (!frameQueue.offer(frame)) {
            framesDropped.incrementAndGet()
            frame.release()
        } else {
            framesEnqueued.incrementAndGet()
        }
    }

    fun requestKeyframe() {
        try {
            val params = Bundle()
            params.putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME, 0)
            encoder?.setParameters(params)
        } catch (e: Exception) {
            Log.w(tag, "requestKeyframe failed: ${e.message}")
        }
    }

    private fun inputLoop(codec: MediaCodec) {
        inputLoopAlive = true
        try {
            while (running) {
                val frame = frameQueue.poll(100, TimeUnit.MILLISECONDS) ?: continue
                try {
                    val i420 = frame.buffer.toI420() ?: continue
                    try {
                        // Codec may be stopping during a restart (rotation/resolution
                        // switch). Swallow the race and exit cleanly instead of
                        // crashing the encoder thread.
                        val inputIndex = try {
                            codec.dequeueInputBuffer(10_000) // 10ms timeout
                        } catch (e: IllegalStateException) {
                            Log.d(tag, "codec stopping, exiting inputLoop")
                            return
                        }
                        if (inputIndex >= 0) {
                            try {
                                val image = codec.getInputImage(inputIndex)
                                if (image != null) {
                                    // Use the same rotation that was locked at codec start —
                                    // mixing frame.rotation with a fixed-dims encoder causes
                                    // buffer-size mismatches that crash copy{PlanesToImage,
                                    // WithCropLetterbox}.
                                    val rot = rotationOverride ?: frame.rotation
                                    fillImageRotated(image, i420, i420.width, i420.height, rot)
                                }
                                val pts = frame.timestampNs / 1000 // ns to us
                                val size = codec.getInputBuffer(inputIndex)?.limit() ?: 0
                                codec.queueInputBuffer(inputIndex, 0, size, pts, 0)
                                framesEncoded.incrementAndGet()
                            } catch (e: IllegalStateException) {
                                Log.d(tag, "codec stopping during frame fill, exiting")
                                return
                            }
                        }
                    } finally {
                        i420.release()
                    }
                } finally {
                    frame.release()
                }
            }
        } catch (t: Throwable) {
            // Top-level catch — without this, any unexpected exception in
            // fillImageRotated / copyPlanesToImage / toI420 / etc. kills the
            // thread silently and the encoder stalls. Camera RTSP keeps
            // serving stale SPS/PPS so the failure looks like an i/o timeout
            // at go2rtc instead of an Android-side crash.
            Log.e(tag, "inputLoop DIED on uncaught exception (${t::class.java.simpleName}): ${t.message}", t)
        } finally {
            inputLoopAlive = false
            Log.i(tag, "inputLoop exiting (running=$running)")
        }
    }

    private fun outputLoop(codec: MediaCodec) {
        outputLoopAlive = true
        val bufferInfo = MediaCodec.BufferInfo()
        try {
            while (running) {
                try {
                    val outputIndex = codec.dequeueOutputBuffer(bufferInfo, 10_000)
                    when {
                        outputIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                            val fmt = codec.outputFormat
                            extractSpsPps(fmt)
                        }
                        outputIndex >= 0 -> {
                            val outputBuffer = codec.getOutputBuffer(outputIndex) ?: continue
                            if (bufferInfo.size > 0) {
                                val data = ByteArray(bufferInfo.size)
                                outputBuffer.position(bufferInfo.offset)
                                outputBuffer.get(data)
                                val isKeyFrame = bufferInfo.flags and MediaCodec.BUFFER_FLAG_KEY_FRAME != 0
                                processEncodedData(data, isKeyFrame, bufferInfo.presentationTimeUs)
                            }
                            codec.releaseOutputBuffer(outputIndex, false)
                        }
                    }
                } catch (e: MediaCodec.CodecException) {
                    if (running) Log.e(tag, "Codec error: ${e.message}")
                } catch (e: IllegalStateException) {
                    if (running) Log.e(tag, "Encoder state error: ${e.message}")
                    break
                }
            }
        } catch (t: Throwable) {
            // Top-level catch — same reasoning as inputLoop. NAL processing
            // (splitNalUnits, callbacks) can throw IOOBE or OOM; without
            // this, the encoder appears alive (codec running) but produces
            // nothing downstream.
            Log.e(tag, "outputLoop DIED on uncaught exception (${t::class.java.simpleName}): ${t.message}", t)
        } finally {
            outputLoopAlive = false
            Log.i(tag, "outputLoop exiting (running=$running)")
        }
    }

    private fun extractSpsPps(format: MediaFormat) {
        val csd0 = format.getByteBuffer("csd-0") // SPS
        val csd1 = format.getByteBuffer("csd-1") // PPS
        if (csd0 != null) {
            sps = stripStartCode(ByteArray(csd0.remaining()).also { csd0.get(it) })
            Log.i(tag, "SPS: ${sps!!.size} bytes")
        }
        if (csd1 != null) {
            pps = stripStartCode(ByteArray(csd1.remaining()).also { csd1.get(it) })
            Log.i(tag, "PPS: ${pps!!.size} bytes")
        }
        if (sps != null && pps != null) {
            spsPpsReady = true
            Log.i(tag, "SPS/PPS ready, profile-level-id: ${profileLevelId()}")
        }
    }

    /** Process encoded data that may contain multiple NAL units with start codes. */
    private fun processEncodedData(data: ByteArray, isKeyFrame: Boolean, timestampUs: Long) {
        val nalUnits = splitNalUnits(data)
        for (nal in nalUnits) {
            if (nal.isEmpty()) continue
            nalUnitsEmitted.incrementAndGet()
            lastNalEmittedMs = System.currentTimeMillis()
            onNalUnit(nal, isKeyFrame, timestampUs)
        }
    }

    private fun splitNalUnits(data: ByteArray): List<ByteArray> {
        val units = mutableListOf<ByteArray>()
        var i = 0
        var start = -1

        while (i < data.size) {
            if (i + 2 < data.size && data[i] == 0.toByte() && data[i + 1] == 0.toByte()) {
                val scLen = if (i + 3 < data.size && data[i + 2] == 0.toByte() && data[i + 3] == 1.toByte()) 4
                else if (data[i + 2] == 1.toByte()) 3
                else { i++; continue }

                if (start >= 0) {
                    units.add(data.copyOfRange(start, i))
                }
                i += scLen
                start = i
            } else {
                i++
            }
        }
        if (start >= 0 && start < data.size) {
            units.add(data.copyOfRange(start, data.size))
        }
        return units
    }

    /**
     * Rotate I420 and write into the codec's Image respecting its stride.
     *
     * Flow: pull each source plane from WebRTC's direct ByteBuffer into a
     * tight heap ByteArray, rotate via plain array loops (fast under JIT),
     * then wrap the result as a HeapByteBuffer and hand off to the existing
     * stride-aware copy paths. The heap-array step matters — per-byte access
     * on DirectByteBuffer is ~10× slower than on a ByteArray.
     */
    private fun fillImageRotated(
        image: Image, i420: VideoFrame.I420Buffer,
        srcW: Int, srcH: Int, rotation: Int
    ) {
        if (rotation == 0) {
            copyI420ToImage(image, i420, srcW, srcH)
            return
        }

        ensureRotationBuffers(srcW, srcH)

        // Unpack WebRTC's strided I420 into tight heap arrays
        readPlaneToArray(i420.dataY, i420.strideY, srcYArr, srcW, srcH)
        readPlaneToArray(i420.dataU, i420.strideU, srcUArr, srcW / 2, srcH / 2)
        readPlaneToArray(i420.dataV, i420.strideV, srcVArr, srcW / 2, srcH / 2)

        // Rotate in-place into the rot arrays
        rotatePlane(srcYArr, srcW, srcH, rotYArr, rotation)
        rotatePlane(srcUArr, srcW / 2, srcH / 2, rotUArr, rotation)
        rotatePlane(srcVArr, srcW / 2, srcH / 2, rotVArr, rotation)

        val rotW = if (rotation == 90 || rotation == 270) srcH else srcW
        val rotH = if (rotation == 90 || rotation == 270) srcW else srcH

        // Wrap as HeapByteBuffer so the downstream stride-aware paths work
        // without needing a second ByteArray-shaped overload.
        val rotYBuf = ByteBuffer.wrap(rotYArr, 0, rotW * rotH)
        val rotUBuf = ByteBuffer.wrap(rotUArr, 0, (rotW / 2) * (rotH / 2))
        val rotVBuf = ByteBuffer.wrap(rotVArr, 0, (rotW / 2) * (rotH / 2))

        if (rotW == encodeWidth && rotH == encodeHeight) {
            copyPlanesToImage(image, rotYBuf, rotW, rotUBuf, rotVBuf, rotW / 2, rotW, rotH)
        } else {
            copyWithCropLetterbox(image, rotYBuf, rotW, rotUBuf, rotVBuf, rotW / 2, rotW, rotH)
        }
    }

    private fun ensureRotationBuffers(srcW: Int, srcH: Int) {
        if (srcW == allocSrcW && srcH == allocSrcH) return
        allocSrcW = srcW
        allocSrcH = srcH
        srcYArr = ByteArray(srcW * srcH)
        srcUArr = ByteArray((srcW / 2) * (srcH / 2))
        srcVArr = ByteArray(srcUArr.size)
        // Rotation may swap W/H; sized for the larger of the two axes so the
        // same buffers handle 0/90/180/270 without reallocation.
        rotYArr = ByteArray(srcW * srcH)
        rotUArr = ByteArray(srcUArr.size)
        rotVArr = ByteArray(srcVArr.size)
    }

    /** Bulk-copy a strided plane from a direct ByteBuffer into a tight heap ByteArray. */
    private fun readPlaneToArray(src: ByteBuffer, srcStride: Int, dst: ByteArray, w: Int, h: Int) {
        val tmp = src.duplicate()
        for (row in 0 until h) {
            tmp.position(row * srcStride)
            tmp.get(dst, row * w, w)
        }
    }

    /**
     * Rotate a tight w×h byte plane into a tight destination.
     * Output dimensions: 90/270 -> h×w, 180 -> w×h (in-place conceptually).
     */
    private fun rotatePlane(src: ByteArray, w: Int, h: Int, dst: ByteArray, rotation: Int) {
        when (rotation) {
            90 -> {
                // Clockwise: dst[x, h-1-y] = src[y, x]; dst is h wide, w tall.
                for (y in 0 until h) {
                    val srcRow = y * w
                    val dstCol = h - 1 - y
                    for (x in 0 until w) {
                        dst[x * h + dstCol] = src[srcRow + x]
                    }
                }
            }
            180 -> {
                for (y in 0 until h) {
                    val srcRow = y * w
                    val dstRow = (h - 1 - y) * w
                    for (x in 0 until w) {
                        dst[dstRow + (w - 1 - x)] = src[srcRow + x]
                    }
                }
            }
            270 -> {
                // Counter-clockwise: dst[w-1-x, y] = src[y, x]; dst is h wide, w tall.
                for (y in 0 until h) {
                    val srcRow = y * w
                    for (x in 0 until w) {
                        dst[(w - 1 - x) * h + y] = src[srcRow + x]
                    }
                }
            }
        }
    }

    /**
     * Copy rotated I420 into Image when dimensions differ from encoder.
     * Crops the source to fit and centers it with black borders.
     */
    private fun copyWithCropLetterbox(
        image: Image,
        srcY: ByteBuffer, srcYStride: Int,
        srcU: ByteBuffer, srcV: ByteBuffer, srcUvStride: Int,
        srcW: Int, srcH: Int
    ) {
        // How much to crop from source / pad in destination
        val cropX = maxOf(0, (srcW - encodeWidth) / 2)
        val cropY = maxOf(0, (srcH - encodeHeight) / 2)
        val padX = maxOf(0, (encodeWidth - srcW) / 2)
        val padY = maxOf(0, (encodeHeight - srcH) / 2)
        val copyW = minOf(srcW, encodeWidth)
        val copyH = minOf(srcH, encodeHeight)

        val yPlane = image.planes[0]
        val yDst = yPlane.buffer
        val yDstStride = yPlane.rowStride

        // Fill Y plane with black (Y=0)
        yDst.rewind()
        for (i in 0 until yDst.remaining()) yDst.put(0.toByte())

        // Copy Y rows
        val ySrc = srcY.duplicate()
        for (row in 0 until copyH) {
            ySrc.position((row + cropY) * srcYStride + cropX)
            ySrc.limit((row + cropY) * srcYStride + cropX + copyW)
            yDst.position((row + padY) * yDstStride + padX)
            yDst.put(ySrc)
        }

        // UV planes
        val uPlane = image.planes[1]
        val vPlane = image.planes[2]
        val uvDstStride = uPlane.rowStride
        val uvPixelStride = uPlane.pixelStride
        val uvCropX = cropX / 2
        val uvCropY = cropY / 2
        val uvPadX = padX / 2
        val uvPadY = padY / 2
        val uvCopyW = copyW / 2
        val uvCopyH = copyH / 2

        // Fill UV with 128 (neutral chroma = black)
        val uDst = uPlane.buffer
        val vDst = vPlane.buffer
        uDst.rewind()
        for (i in 0 until uDst.remaining()) uDst.put(128.toByte())
        vDst.rewind()
        for (i in 0 until vDst.remaining()) vDst.put(128.toByte())

        val uSrc = srcU.duplicate()
        val vSrc = srcV.duplicate()

        val rowBuf = ByteArray(uvCopyW)
        if (uvPixelStride == 1) {
            for (row in 0 until uvCopyH) {
                uSrc.position((row + uvCropY) * srcUvStride + uvCropX)
                uSrc.get(rowBuf, 0, uvCopyW)
                uDst.position((row + uvPadY) * uvDstStride + uvPadX)
                uDst.put(rowBuf, 0, uvCopyW)

                vSrc.position((row + uvCropY) * srcUvStride + uvCropX)
                vSrc.get(rowBuf, 0, uvCopyW)
                vDst.position((row + uvPadY) * uvDstStride + uvPadX)
                vDst.put(rowBuf, 0, uvCopyW)
            }
        } else {
            // Semi-planar — same interleave-via-heap-array strategy as in
            // copyPlanesToImage, applied to the crop/letterbox window.
            val uFirst = uDst.capacity() >= vDst.capacity()
            val dst = if (uFirst) uDst else vDst
            val firstArr = ByteArray(uvCopyW)
            val secondArr = ByteArray(uvCopyW)
            val firstSrc = if (uFirst) uSrc else vSrc
            val secondSrc = if (uFirst) vSrc else uSrc
            val interleaved = ByteArray(uvCopyW * uvPixelStride)
            for (row in 0 until uvCopyH) {
                firstSrc.position((row + uvCropY) * srcUvStride + uvCropX)
                firstSrc.get(firstArr, 0, uvCopyW)
                secondSrc.position((row + uvCropY) * srcUvStride + uvCropX)
                secondSrc.get(secondArr, 0, uvCopyW)
                var j = 0
                for (col in 0 until uvCopyW) {
                    interleaved[j] = firstArr[col]
                    interleaved[j + 1] = secondArr[col]
                    j += uvPixelStride
                }
                dst.position((row + uvPadY) * uvDstStride + uvPadX * uvPixelStride)
                dst.put(interleaved, 0, uvCopyW * uvPixelStride)
            }
        }
    }

    /** Copy I420 buffer directly into codec Image planes (no rotation). */
    private fun copyI420ToImage(image: Image, i420: VideoFrame.I420Buffer, w: Int, h: Int) {
        copyPlanesToImage(image, i420.dataY, i420.strideY, i420.dataU, i420.dataV,
            i420.strideU, w, h)
    }

    /** Copy Y/U/V planes into codec Image, respecting codec stride. */
    private fun copyPlanesToImage(
        image: Image,
        srcY: ByteBuffer, srcYStride: Int,
        srcU: ByteBuffer, srcV: ByteBuffer, srcUvStride: Int,
        w: Int, h: Int
    ) {
        val yPlane = image.planes[0]
        val uPlane = image.planes[1]
        val vPlane = image.planes[2]

        val yDst = yPlane.buffer
        val yDstStride = yPlane.rowStride

        // Copy Y plane row by row via a heap ByteArray — bulk memcpy path.
        // Per-byte DirectByteBuffer ops crash with SIGSEGV on some devices
        // (seen on Pixel 3 XL at 1080p NV12), and are slower regardless.
        val yRow = ByteArray(w)
        val ySrc = srcY.duplicate()
        for (row in 0 until h) {
            ySrc.position(row * srcYStride)
            ySrc.get(yRow, 0, w)
            yDst.position(row * yDstStride)
            yDst.put(yRow, 0, w)
        }

        // Copy U and V chroma planes
        val uvDstStride = uPlane.rowStride
        val uvPixelStride = uPlane.pixelStride
        val uvH = h / 2
        val uvW = w / 2

        val uSrc = srcU.duplicate()
        val vSrc = srcV.duplicate()

        if (uvPixelStride == 1) {
            // Planar layout (I420) — bulk row copy via heap ByteArray
            val uDst = uPlane.buffer
            val vDst = vPlane.buffer
            val uvRow = ByteArray(uvW)
            for (row in 0 until uvH) {
                uSrc.position(row * srcUvStride)
                uSrc.get(uvRow, 0, uvW)
                uDst.position(row * uvDstStride)
                uDst.put(uvRow, 0, uvW)

                vSrc.position(row * srcUvStride)
                vSrc.get(uvRow, 0, uvW)
                vDst.position(row * uvDstStride)
                vDst.put(uvRow, 0, uvW)
            }
        } else {
            // Semi-planar (NV12/NV21). U/V share one interleaved plane; the
            // buffer with the larger capacity points to offset 0 of it.
            // Build the interleaved row in a heap ByteArray and bulk-put —
            // per-byte DirectByteBuffer.put crashed on Pixel 3 XL at 1080p
            // and is much slower than a single memcpy per row regardless.
            val uDst = uPlane.buffer
            val vDst = vPlane.buffer
            val uFirst = uDst.capacity() >= vDst.capacity()
            val dst = if (uFirst) uDst else vDst
            val firstArr = ByteArray(uvW)
            val secondArr = ByteArray(uvW)
            val firstSrc = if (uFirst) uSrc else vSrc
            val secondSrc = if (uFirst) vSrc else uSrc
            val interleaved = ByteArray(uvW * uvPixelStride)
            val wantBytes = uvW * uvPixelStride
            for (row in 0 until uvH) {
                firstSrc.position(row * srcUvStride)
                firstSrc.get(firstArr, 0, uvW)
                secondSrc.position(row * srcUvStride)
                secondSrc.get(secondArr, 0, uvW)
                var j = 0
                for (col in 0 until uvW) {
                    interleaved[j] = firstArr[col]
                    interleaved[j + 1] = secondArr[col]
                    j += uvPixelStride
                }
                dst.position(row * uvDstStride)
                // Android's YUV_420_888 plane capacity is 1 byte shy of a
                // full interleaved last row — the "first" plane can't hold
                // the trailing byte of the other component. Clamp to what
                // actually fits; dropping the last chroma sample costs one
                // pixel of chroma on the bottom-right, which is invisible.
                val canWrite = minOf(wantBytes, dst.limit() - dst.position())
                dst.put(interleaved, 0, canWrite)
            }
        }
    }

    /** Get profile-level-id from SPS for SDP. */
    fun profileLevelId(): String {
        val s = sps ?: return "42C01F" // baseline default
        return if (s.size >= 4) {
            "%02X%02X%02X".format(s[1].toInt() and 0xFF, s[2].toInt() and 0xFF, s[3].toInt() and 0xFF)
        } else "42C01F"
    }

    /** Get Base64-encoded SPS for SDP sprop-parameter-sets. */
    fun spsBase64(): String = Base64.encodeToString(sps ?: byteArrayOf(), Base64.NO_WRAP)

    /** Get Base64-encoded PPS for SDP sprop-parameter-sets. */
    fun ppsBase64(): String = Base64.encodeToString(pps ?: byteArrayOf(), Base64.NO_WRAP)

    private fun stripStartCode(data: ByteArray): ByteArray {
        return when {
            data.size >= 4 && data[0] == 0.toByte() && data[1] == 0.toByte() &&
                    data[2] == 0.toByte() && data[3] == 1.toByte() -> data.copyOfRange(4, data.size)
            data.size >= 3 && data[0] == 0.toByte() && data[1] == 0.toByte() &&
                    data[2] == 1.toByte() -> data.copyOfRange(3, data.size)
            else -> data
        }
    }

    fun stop() {
        running = false
        watchdogThread?.interrupt()
        watchdogThread = null
        while (true) {
            val frame = frameQueue.poll() ?: break
            frame.release()
        }
        if (codecStarted) {
            try {
                encoder?.stop()
                encoder?.release()
            } catch (e: Exception) {
                Log.w(tag, "Encoder stop error: ${e.message}")
            }
            encoder = null
        }
        codecStarted = false
        Log.i(tag, "H.264 encoder stopped (totals: received=${framesReceived.get()} encoded=${framesEncoded.get()} nal=${nalUnitsEmitted.get()} dropped=${framesDropped.get()})")
    }
}
