package com.kai.esphome.feature.screen

import android.util.Log
import com.google.protobuf.MessageLite
import com.kai.esphome.data.ConfigStore
import com.kai.esphome.data.DeviceConfig
import com.kai.esphome.feature.FeatureModule
import com.kai.esphome.feature.visualizer.VisualizerSettings
import com.kai.esphome.proto.Api
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * Native music visualizer — a fullscreen, audio-reactive screen mode. When ON,
 * MainActivity shows [com.kai.esphome.ui.VisualizerScreen], which renders a
 * spectrum from [com.kai.esphome.feature.sendspin.AudioSpectrum] (the PCM this
 * node is already decoding for the speaker) — so it's in perfect per-room sync
 * with the music, with no webview and no third-party client.
 *
 * Split like the rest of the app: HA owns the *policy* via ESPHome entities, the
 * device renders. Entities:
 *   - Switch "Visualizer"           (530) — turn the visualizer screen on/off.
 *   - Select "Visualizer Style"     (531) — pick a look from [STYLES] (dropdown).
 *   - Number "Viz Sensitivity"      (532) — audio reactivity 0..2
 *   - Number "Viz Speed"            (533) — animation speed 0..2
 *   - Number "Viz Hue Shift"        (534) — hue rotation 0..360
 *   - Number "Viz Scale"            (535) — render scale 0.5..2.0
 *
 * State is in-memory (like [DreamClockSwitch]): sensible defaults, and HA
 * re-asserts after a restart. Not persisted to DeviceConfig — a fast-follow.
 */
class VisualizerEntity(
    private val configStore: ConfigStore,
    private val persistScope: CoroutineScope,
    initial: DeviceConfig,
    private val broadcast: (MessageLite) -> Unit,
) : FeatureModule {

    override val name = "Visualizer"
    private val tag = "Visualizer"

    private val enabledKey = 530
    private val styleKey = 531
    private val sensitivityKey = 532
    private val speedKey = 533
    private val hueShiftKey = 534
    private val scaleKey = 535

    init {
        // Restore persisted style + tuning (NOT the fullscreen on/off — we don't
        // want a device to boot straight into a fullscreen takeover).
        _style.value = initial.visualizerStyle.takeIf { it in STYLES } ?: DEFAULT_STYLE
        _settings.value = VisualizerSettings(
            sensitivity = initial.visualizerSensitivity,
            speed = initial.visualizerSpeed,
            hueShift = initial.visualizerHueShift,
            scale = initial.visualizerScale,
        )
    }

    /** Persist style + settings (non-clobbering re-read/copy/write). */
    private fun persist() {
        persistScope.launch {
            val cur = configStore.config.first()
            configStore.update(
                cur.copy(
                    visualizerStyle = _style.value,
                    visualizerSensitivity = _settings.value.sensitivity,
                    visualizerSpeed = _settings.value.speed,
                    visualizerHueShift = _settings.value.hueShift,
                    visualizerScale = _settings.value.scale,
                )
            )
        }
    }

    override fun getEntities(): List<MessageLite> = listOf(
        Api.ListEntitiesSwitchResponse.newBuilder()
            .setObjectId("android_visualizer")
            .setKey(enabledKey)
            .setName("Visualizer")
            .setIcon("mdi:waveform")
            .build(),
        Api.ListEntitiesSelectResponse.newBuilder()
            .setObjectId("android_visualizer_style")
            .setKey(styleKey)
            .setName("Visualizer Style")
            .setIcon("mdi:auto-fix")
            .setEntityCategory(Api.EntityCategory.ENTITY_CATEGORY_CONFIG)
            .addAllOptions(STYLES)
            .build(),
        // Sensitivity 0..2.0, default 1.0
        Api.ListEntitiesNumberResponse.newBuilder()
            .setObjectId("viz_sensitivity")
            .setKey(sensitivityKey)
            .setName("Viz Sensitivity")
            .setIcon("mdi:waveform")
            .setEntityCategory(Api.EntityCategory.ENTITY_CATEGORY_CONFIG)
            .setMinValue(0f).setMaxValue(2f).setStep(0.05f)
            .setMode(Api.NumberMode.NUMBER_MODE_SLIDER)
            .build(),
        // Speed 0..2.0, default 1.0
        Api.ListEntitiesNumberResponse.newBuilder()
            .setObjectId("viz_speed")
            .setKey(speedKey)
            .setName("Viz Speed")
            .setIcon("mdi:speedometer")
            .setEntityCategory(Api.EntityCategory.ENTITY_CATEGORY_CONFIG)
            .setMinValue(0f).setMaxValue(2f).setStep(0.05f)
            .setMode(Api.NumberMode.NUMBER_MODE_SLIDER)
            .build(),
        // Hue shift 0..360, default 0
        Api.ListEntitiesNumberResponse.newBuilder()
            .setObjectId("viz_hue_shift")
            .setKey(hueShiftKey)
            .setName("Viz Hue Shift")
            .setIcon("mdi:palette")
            .setEntityCategory(Api.EntityCategory.ENTITY_CATEGORY_CONFIG)
            .setMinValue(0f).setMaxValue(360f).setStep(1f)
            .setMode(Api.NumberMode.NUMBER_MODE_BOX)
            .build(),
        // Scale 0.5..2.0, default 1.0
        Api.ListEntitiesNumberResponse.newBuilder()
            .setObjectId("viz_scale")
            .setKey(scaleKey)
            .setName("Viz Scale")
            .setIcon("mdi:ruler")
            .setEntityCategory(Api.EntityCategory.ENTITY_CATEGORY_CONFIG)
            .setMinValue(0.5f).setMaxValue(2f).setStep(0.05f)
            .setMode(Api.NumberMode.NUMBER_MODE_SLIDER)
            .build(),
    )

    override fun getStates(): List<MessageLite> = listOf(
        Api.SwitchStateResponse.newBuilder().setKey(enabledKey).setState(_isActive.value).build(),
        Api.SelectStateResponse.newBuilder().setKey(styleKey).setState(_style.value).build(),
        Api.NumberStateResponse.newBuilder().setKey(sensitivityKey).setState(_settings.value.sensitivity).build(),
        Api.NumberStateResponse.newBuilder().setKey(speedKey).setState(_settings.value.speed).build(),
        Api.NumberStateResponse.newBuilder().setKey(hueShiftKey).setState(_settings.value.hueShift).build(),
        Api.NumberStateResponse.newBuilder().setKey(scaleKey).setState(_settings.value.scale).build(),
    )

    override fun handleMessage(msg: MessageLite): List<MessageLite> {
        return when (msg) {
            is Api.SwitchCommandRequest -> if (msg.key == enabledKey) {
                Log.i(tag, "Visualizer ${if (msg.state) "ON" else "OFF"}")
                if (msg.state) activate() else dismiss()
                listOf(Api.SwitchStateResponse.newBuilder().setKey(enabledKey).setState(_isActive.value).build())
            } else emptyList()

            is Api.SelectCommandRequest -> if (msg.key == styleKey) {
                val chosen = msg.state.trim().lowercase()
                _style.value = if (chosen in STYLES) chosen else DEFAULT_STYLE
                Log.i(tag, "Visualizer style = ${_style.value}")
                persist()
                listOf(Api.SelectStateResponse.newBuilder().setKey(styleKey).setState(_style.value).build())
            } else emptyList()

            is Api.NumberCommandRequest -> when (msg.key) {
                sensitivityKey -> {
                    val v = msg.state.coerceIn(0f, 2f)
                    _settings.value = _settings.value.copy(sensitivity = v)
                    Log.i(tag, "Sensitivity = $v")
                    persist()
                    listOf(Api.NumberStateResponse.newBuilder().setKey(sensitivityKey).setState(v).build())
                }
                speedKey -> {
                    val v = msg.state.coerceIn(0f, 2f)
                    _settings.value = _settings.value.copy(speed = v)
                    Log.i(tag, "Speed = $v")
                    persist()
                    listOf(Api.NumberStateResponse.newBuilder().setKey(speedKey).setState(v).build())
                }
                hueShiftKey -> {
                    val v = msg.state.coerceIn(0f, 360f)
                    _settings.value = _settings.value.copy(hueShift = v)
                    Log.i(tag, "Hue shift = $v")
                    persist()
                    listOf(Api.NumberStateResponse.newBuilder().setKey(hueShiftKey).setState(v).build())
                }
                scaleKey -> {
                    val v = msg.state.coerceIn(0.5f, 2f)
                    _settings.value = _settings.value.copy(scale = v)
                    Log.i(tag, "Scale = $v")
                    persist()
                    listOf(Api.NumberStateResponse.newBuilder().setKey(scaleKey).setState(v).build())
                }
                else -> emptyList()
            }

            else -> emptyList()
        }
    }

    /** Show the visualizer screen (HA switch ON, or a future on-music trigger). */
    fun activate() {
        if (!_isActive.value) {
            _isActive.value = true
            broadcast(Api.SwitchStateResponse.newBuilder().setKey(enabledKey).setState(true).build())
        }
    }

    /** Hide the visualizer screen (HA switch OFF, or device-side tap-to-exit). */
    fun dismiss() {
        if (_isActive.value) {
            _isActive.value = false
            broadcast(Api.SwitchStateResponse.newBuilder().setKey(enabledKey).setState(false).build())
        }
    }

    companion object {
        const val DEFAULT_STYLE = "bars"

        /** Selectable looks, in dropdown order. Must match the `when` in VisualizerScreen. */
        val STYLES = listOf(
            "bars", "mirror", "radial", "blocks", "peak", "wave", "dots", "neonwave",
            "circular", "polysphere", "tunnel", "waveterrain", "vumeter",
            "sheetmusic", "ascii", "ghostrainbow", "neonhextunnel",
            "fluidsmoke", "cybergrid", "datadashboard", "razor1911",
            "glitchdatabend", "psychedelicskull", "crterminal", "msdefrag",
            "threeDequalizer", "milkdrop", "fireworksshow", "cosmicparticles",
            "aurorawaves",
            "cybermatrix",
            "flame",
            "audiodebug",
            "holoblinds",
            "mossball",
            "aurumleaf",
            "shambhala",
            "cybercity",
            "datacloud",
            "glowsphere",
            "disneydronesh",
            "defqonmainstage",
            "festivalstage",
            "hexglobe",
            "trailsstream",
            "anunakisphere",
            "fractalorb",
            "insidequantum",
            "milkdropwarp",
        )
        private val _isActive = MutableStateFlow(false)
        private val _style = MutableStateFlow(DEFAULT_STYLE)
        private val _settings = MutableStateFlow(VisualizerSettings())

        /** True while the visualizer screen is up. */
        val isActive: StateFlow<Boolean> = _isActive

        /** Render style — one of [STYLES]. */
        val style: StateFlow<String> = _style

        /** Global visualizer settings (sensitivity, speed, hue shift, scale). */
        val settings: StateFlow<VisualizerSettings> = _settings
    }
}
