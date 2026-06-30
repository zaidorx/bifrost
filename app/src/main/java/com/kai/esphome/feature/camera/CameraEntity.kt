package com.kai.esphome.feature.camera

import android.content.Context
import android.util.Log
import com.google.protobuf.ByteString
import com.google.protobuf.MessageLite
import com.kai.esphome.feature.FeatureModule
import com.kai.esphome.proto.Api

/**
 * ESPHome camera entity using WebRTC Camera2Capturer.
 * Streams H.264 via RTSP for go2rtc/Frigate (TCP interleaved).
 * Also serves JPEG snapshots via ESPHome CameraImage.
 * WHEP server available for direct WebRTC clients on LAN.
 * Camera (front/back) switchable via ESPHome switch entity.
 */
class CameraEntity(
    private val context: Context,
    private val broadcast: (MessageLite) -> Unit,
    private val webrtcPort: Int,
    private val rtspPort: Int,
    private val captureWidth: Int,
    private val captureHeight: Int,
    /** Explicit rotation in degrees for the H.264 encoder (0/90/180/270), or
     *  null for "auto" = sensor-native (no software rotation). */
    private val rotationOverride: Int? = null,
) : FeatureModule {

    override val name = "Camera"
    private val tag = "CameraEntity"
    private val cameraKey = 300
    private val cameraSwitchKey = 301

    private val prefs = context.getSharedPreferences("camera_prefs", Context.MODE_PRIVATE)
    private var streaming = false
    private var useFrontCamera = prefs.getBoolean("use_front_camera", false)

    private var cameraManager: WebRtcCameraManager? = null
    private var whepServer: WhepServer? = null
    private var rtspServer: RtspServer? = null

    @Volatile
    private var latestJpeg: ByteArray? = null

    fun start() {
        val manager = WebRtcCameraManager(
            context,
            useFrontCamera,
            captureWidth,
            captureHeight,
        ) { jpeg ->
            latestJpeg = jpeg

            if (streaming) {
                broadcast(Api.CameraImageResponse.newBuilder()
                    .setKey(cameraKey)
                    .setData(ByteString.copyFrom(jpeg))
                    .setDone(true)
                    .build())
            }
        }
        manager.start()
        cameraManager = manager

        // WHEP server for direct WebRTC clients on LAN
        val whep = WhepServer(webrtcPort, manager.factory, manager.videoTrack)
        whep.start()
        whepServer = whep

        // RTSP server for go2rtc/Frigate (H.264 over TCP interleaved)
        if (rtspPort > 0) {
            val rtsp = RtspServer(rtspPort, manager.videoTrack, captureWidth, captureHeight, rotationOverride)
            rtsp.start()
            rtspServer = rtsp
        }

        Log.i(tag, "Camera entity started: RTSP on port $rtspPort, WebRTC on port $webrtcPort (rotation=${rotationOverride ?: "auto"})")
    }

    // --- ESPHome entity interface ---

    override fun getEntities(): List<MessageLite> = listOf(
        Api.ListEntitiesCameraResponse.newBuilder()
            .setObjectId("android_camera")
            .setKey(cameraKey)
            .setName("Camera")
            .setIcon("mdi:camera")
            .build(),
        Api.ListEntitiesSwitchResponse.newBuilder()
            .setObjectId("camera_front")
            .setKey(cameraSwitchKey)
            .setName("Front Camera")
            .setIcon("mdi:camera-flip")
            .setAssumedState(false)
            .setEntityCategory(Api.EntityCategory.ENTITY_CATEGORY_CONFIG)
            .build(),
    )

    override fun getStates(): List<MessageLite> = listOf(
        Api.SwitchStateResponse.newBuilder()
            .setKey(cameraSwitchKey)
            .setState(useFrontCamera)
            .build(),
    )

    override fun handleMessage(msg: MessageLite): List<MessageLite> {
        return when (msg) {
            is Api.CameraImageRequest -> {
                if (msg.stream) streaming = true
                val jpeg = latestJpeg
                if (jpeg != null) {
                    listOf(Api.CameraImageResponse.newBuilder()
                        .setKey(cameraKey)
                        .setData(ByteString.copyFrom(jpeg))
                        .setDone(true)
                        .build())
                } else emptyList()
            }
            is Api.SwitchCommandRequest -> {
                if (msg.key == cameraSwitchKey) {
                    val wantFront = msg.state
                    val currentlyFront = cameraManager?.isFrontCamera() ?: useFrontCamera
                    if (wantFront != currentlyFront) {
                        cameraManager?.switchCamera()
                    }
                    useFrontCamera = wantFront
                    prefs.edit().putBoolean("use_front_camera", useFrontCamera).commit()
                    listOf(Api.SwitchStateResponse.newBuilder()
                        .setKey(cameraSwitchKey)
                        .setState(useFrontCamera)
                        .build())
                } else emptyList()
            }
            else -> emptyList()
        }
    }

    override fun onClientDisconnected() {
        streaming = false
    }

    override fun stop() {
        streaming = false
        rtspServer?.stop()
        rtspServer = null
        whepServer?.stop()
        whepServer = null
        cameraManager?.stop()
        cameraManager = null
        Log.i(tag, "Camera entity stopped")
    }
}
