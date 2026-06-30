package com.kai.esphome.feature.camera

import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageFormat
import android.graphics.Rect
import android.graphics.YuvImage
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.os.SystemClock
import android.util.Log
import org.webrtc.Camera2Capturer
import org.webrtc.Camera2Enumerator
import org.webrtc.CameraVideoCapturer
import org.webrtc.DefaultVideoDecoderFactory
import org.webrtc.DefaultVideoEncoderFactory
import org.webrtc.EglBase
import org.webrtc.PeerConnectionFactory
import org.webrtc.SurfaceTextureHelper
import org.webrtc.VideoFrame
import org.webrtc.VideoSource
import org.webrtc.VideoTrack
import java.io.ByteArrayOutputStream
import java.util.concurrent.Executors
import kotlin.concurrent.thread

/**
 * Manages camera capture via WebRTC's Camera2Capturer.
 * Bypasses CameraX lifecycle — works reliably in a foreground service without an Activity.
 * Produces a VideoTrack for WebRTC streaming and periodic JPEG snapshots for ESPHome.
 */
class WebRtcCameraManager(
    private val context: Context,
    private var useFrontCamera: Boolean,
    private val captureWidth: Int,
    private val captureHeight: Int,
    private val onJpegFrame: (ByteArray) -> Unit,
) {
    private val tag = "WebRtcCameraManager"

    lateinit var eglBase: EglBase
        private set
    lateinit var factory: PeerConnectionFactory
        private set
    lateinit var videoTrack: VideoTrack
        private set

    private var capturer: Camera2Capturer? = null
    private var videoSource: VideoSource? = null
    private var surfaceHelper: SurfaceTextureHelper? = null

    /** Fixed camera sensor orientation (hardware constant, doesn't change with phone rotation) */
    var sensorOrientation: Int = 0
        private set

    @Volatile
    private var lastSnapshotTime = 0L

    private val enumerator by lazy { Camera2Enumerator(context) }

    // --- Self-heal: detect a dead camera and reclaim it automatically ---
    // The capture client can be evicted by Android's camera arbitration (a
    // higher-priority app opens the camera) or wedge on a HAL error/freeze.
    // When that happens the process stays alive but frames silently stop and
    // never resume. We recover two ways: (1) the CameraEventsHandler below
    // catches the clean disconnect/error/freeze signal, and (2) a watchdog
    // notices frames have stopped arriving and forces a capturer restart —
    // belt-and-suspenders, since an eviction often arrives as a silent freeze
    // with no callback.
    @Volatile private var started = false
    @Volatile private var lastFrameMs = 0L
    @Volatile private var lastRestartMs = 0L
    private var watchdogThread: Thread? = null
    private val recoveryExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "cam-recovery").apply { isDaemon = true }
    }

    private val cameraEvents = object : CameraVideoCapturer.CameraEventsHandler {
        override fun onCameraError(error: String?) {
            Log.e(tag, "Camera error: $error")
            scheduleRestart("onCameraError: $error")
        }
        override fun onCameraDisconnected() {
            Log.w(tag, "Camera disconnected (likely evicted by another app)")
            scheduleRestart("onCameraDisconnected")
        }
        override fun onCameraFreezed(error: String?) {
            Log.w(tag, "Camera frozen: $error")
            scheduleRestart("onCameraFreezed: $error")
        }
        override fun onCameraOpening(cameraName: String?) {}
        override fun onFirstFrameAvailable() {}
        override fun onCameraClosed() {}
    }

    fun start() {
        // Initialize WebRTC
        PeerConnectionFactory.initialize(
            PeerConnectionFactory.InitializationOptions.builder(context)
                .setEnableInternalTracer(false)
                .createInitializationOptions()
        )

        eglBase = EglBase.create()

        factory = PeerConnectionFactory.builder()
            .setVideoEncoderFactory(DefaultVideoEncoderFactory(eglBase.eglBaseContext, true, true))
            .setVideoDecoderFactory(DefaultVideoDecoderFactory(eglBase.eglBaseContext))
            .createPeerConnectionFactory()

        videoSource = factory.createVideoSource(false)

        surfaceHelper = SurfaceTextureHelper.create("CaptureThread", eglBase.eglBaseContext)

        val cameraId = getCameraId(useFrontCamera)
        val camManager = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
        sensorOrientation = camManager.getCameraCharacteristics(cameraId)
            .get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 0
        Log.i(tag, "Camera $cameraId sensor orientation: $sensorOrientation°")

        capturer = Camera2Capturer(context, cameraId, cameraEvents)
        capturer!!.initialize(surfaceHelper, context, videoSource!!.capturerObserver)
        Log.i(tag, "Starting capture at ${captureWidth}x${captureHeight} @ 15fps")
        capturer!!.startCapture(captureWidth, captureHeight, 15)

        videoTrack = factory.createVideoTrack("camera0", videoSource)

        // JPEG snapshot sink for ESPHome CameraImageResponse and MJPEG fallback.
        // This sink also stamps frame liveness on EVERY frame (before the JPEG
        // throttle) so the watchdog can tell a live camera from a dead one.
        videoTrack.addSink { frame ->
            lastFrameMs = SystemClock.elapsedRealtime()
            val now = System.currentTimeMillis()
            if (now - lastSnapshotTime < 500) return@addSink // ~2 FPS
            lastSnapshotTime = now
            extractJpeg(frame)
        }

        started = true
        lastFrameMs = SystemClock.elapsedRealtime()
        startWatchdog()

        Log.i(tag, "WebRTC camera started: ${if (useFrontCamera) "FRONT" else "BACK"}")
    }

    /** Background watchdog: if frames stop arriving, force a capturer restart. */
    private fun startWatchdog() {
        watchdogThread = thread(name = "cam-watchdog", isDaemon = true) {
            while (started) {
                try { Thread.sleep(WATCHDOG_INTERVAL_MS) } catch (_: InterruptedException) { return@thread }
                if (!started) return@thread
                val since = SystemClock.elapsedRealtime() - lastFrameMs
                if (lastFrameMs > 0 && since > FRAME_STALL_MS) {
                    Log.w(tag, "Watchdog: no camera frame for ${since}ms — forcing restart")
                    scheduleRestart("watchdog: no frame for ${since}ms")
                }
            }
        }
    }

    private fun scheduleRestart(reason: String) {
        if (!started) return
        recoveryExecutor.execute { restartCapture(reason) }
    }

    /**
     * Tear down the dead capturer and stand up a fresh one against the SAME
     * videoSource/videoTrack, so every downstream sink (JPEG, RTSP encoder,
     * WHEP) keeps working without re-initializing the PeerConnectionFactory.
     * Debounced so a burst of events + watchdog ticks triggers one restart.
     */
    @Synchronized
    private fun restartCapture(reason: String) {
        if (!started) return
        val now = SystemClock.elapsedRealtime()
        if (now - lastRestartMs < RESTART_DEBOUNCE_MS) {
            Log.d(tag, "Camera restart debounced ($reason)")
            return
        }
        lastRestartMs = now
        Log.w(tag, "Restarting camera capture — reason: $reason")
        try {
            try { capturer?.stopCapture() } catch (e: Exception) { Log.w(tag, "stopCapture during restart: ${e.message}") }
            capturer?.dispose()
            capturer = null

            val cameraId = getCameraId(useFrontCamera)
            val cap = Camera2Capturer(context, cameraId, cameraEvents)
            cap.initialize(surfaceHelper, context, videoSource!!.capturerObserver)
            cap.startCapture(captureWidth, captureHeight, 15)
            capturer = cap

            // Give the fresh capturer a grace window before the watchdog judges it.
            lastFrameMs = SystemClock.elapsedRealtime()
            Log.i(tag, "Camera capture restarted OK")
        } catch (e: Exception) {
            // Camera may still be held by the evicting app; back off and let the
            // watchdog retry after the debounce window.
            Log.e(tag, "Camera restart FAILED ($reason): ${e.message}", e)
        }
    }

    fun switchCamera() {
        capturer?.switchCamera(object : CameraVideoCapturer.CameraSwitchHandler {
            override fun onCameraSwitchDone(isFront: Boolean) {
                useFrontCamera = isFront
                Log.i(tag, "Camera switched to ${if (isFront) "FRONT" else "BACK"}")
            }
            override fun onCameraSwitchError(error: String?) {
                Log.e(tag, "Camera switch failed: $error")
            }
        })
    }

    fun isFrontCamera(): Boolean = useFrontCamera

    private fun extractJpeg(frame: VideoFrame) {
        try {
            val buffer = frame.buffer
            val i420 = buffer.toI420()
            if (i420 == null) return
            try {
                val width = i420.width
                val height = i420.height
                val rotation = frame.rotation

                // Convert I420 to NV21: Y plane + interleaved VU
                val nv21 = i420ToNv21(i420, width, height)

                // NV21 to JPEG
                val yuvImage = YuvImage(nv21, ImageFormat.NV21, width, height, null)
                val out = ByteArrayOutputStream()
                yuvImage.compressToJpeg(Rect(0, 0, width, height), 75, out)

                // Apply rotation if needed
                if (rotation != 0) {
                    val bitmap = android.graphics.BitmapFactory.decodeByteArray(
                        out.toByteArray(), 0, out.size()
                    )
                    val matrix = android.graphics.Matrix().apply {
                        postRotate(rotation.toFloat())
                    }
                    val rotated = Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
                    val rotatedOut = ByteArrayOutputStream()
                    rotated.compress(Bitmap.CompressFormat.JPEG, 75, rotatedOut)
                    bitmap.recycle()
                    rotated.recycle()
                    onJpegFrame(rotatedOut.toByteArray())
                } else {
                    onJpegFrame(out.toByteArray())
                }
            } finally {
                i420.release()
            }
        } catch (e: Exception) {
            Log.e(tag, "JPEG extraction failed: ${e.message}")
        }
    }

    private fun i420ToNv21(i420: VideoFrame.I420Buffer, width: Int, height: Int): ByteArray {
        val nv21 = ByteArray(width * height * 3 / 2)
        val ySize = width * height
        val uvHeight = height / 2
        val uvWidth = width / 2

        // Copy Y plane row by row (stride may differ from width)
        val yBuf = i420.dataY.duplicate()
        val yStride = i420.strideY
        for (row in 0 until height) {
            yBuf.position(row * yStride)
            yBuf.get(nv21, row * width, width)
        }

        // Interleave V and U planes into NV21 (VU order)
        val uBuf = i420.dataU.duplicate()
        val vBuf = i420.dataV.duplicate()
        val uStride = i420.strideU
        val vStride = i420.strideV
        var offset = ySize
        for (row in 0 until uvHeight) {
            for (col in 0 until uvWidth) {
                nv21[offset++] = vBuf.get(row * vStride + col)
                nv21[offset++] = uBuf.get(row * uStride + col)
            }
        }
        return nv21
    }

    private fun getCameraId(front: Boolean): String {
        val deviceNames = enumerator.deviceNames
        for (name in deviceNames) {
            if (front && enumerator.isFrontFacing(name)) return name
            if (!front && enumerator.isBackFacing(name)) return name
        }
        // Fallback to first available camera
        return deviceNames.firstOrNull() ?: throw IllegalStateException("No camera found")
    }

    fun stop() {
        // Halt self-heal first so a watchdog tick can't race the teardown.
        started = false
        watchdogThread?.interrupt()
        watchdogThread = null
        recoveryExecutor.shutdownNow()
        try {
            capturer?.stopCapture()
        } catch (e: Exception) {
            Log.w(tag, "Error stopping capturer: ${e.message}")
        }
        capturer?.dispose()
        capturer = null
        videoTrack.dispose()
        videoSource?.dispose()
        videoSource = null
        surfaceHelper?.dispose()
        surfaceHelper = null
        factory.dispose()
        eglBase.release()
        Log.i(tag, "WebRTC camera stopped")
    }

    companion object {
        private const val WATCHDOG_INTERVAL_MS = 5_000L
        /** No frames for this long ⇒ camera is dead, force a restart. */
        private const val FRAME_STALL_MS = 20_000L
        /** Minimum spacing between restart attempts (events + watchdog coalesce). */
        private const val RESTART_DEBOUNCE_MS = 15_000L
    }
}
