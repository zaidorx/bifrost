package com.kai.esphome.feature.screen

import android.util.Log
import com.google.protobuf.MessageLite
import com.kai.esphome.data.ConfigStore
import com.kai.esphome.data.DeviceConfig
import com.kai.esphome.data.ImmichClient
import com.kai.esphome.feature.FeatureModule
import com.kai.esphome.proto.Api
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Immich photo slideshow — the second idle screen saver (alongside the dream
 * clock). Splits the feature the way the rest of the app does: the device
 * renders the photos (MainActivity overlays SlideshowScreen), while HA owns the
 * *policy* via ESPHome entities so a whole device can be provisioned from HA
 * with no per-device thumb-typing:
 *
 *   - Switch  "Slideshow"          (520) — the "certain days" gate.
 *   - Number  "Slideshow Interval" (521) — seconds per photo.
 *   - Select  "Slideshow Album"    (522) — dropdown of album NAMES, auto-loaded
 *             from Immich once the URL + API key are set (the stored value is
 *             still the album UUID; the dropdown maps name → id).
 *   - Text    "Immich URL"         (523) — server base URL (not secret).
 *   - Text    "Immich API Key"     (524) — PASSWORD mode + WRITE-ONLY.
 *
 * **Album dropdown:** ESPHome Select options are fixed at entity-registration
 * time, so the album list is fetched (by EspHomeService) BEFORE this module is
 * built and passed in via [albums]. When the URL or API key changes, we persist
 * then [restart] the server so the list is re-fetched and the dropdown
 * repopulates — the same restart pattern as the camera-resolution select.
 *
 * **API-key handling:** the key is a secret, so it's stored encrypted in
 * TokenStore and treated write-only: HA can SET it (TextCommandRequest), but the
 * device never reports the real value back — getStates() returns a masked
 * sentinel ([MASK]). This keeps the key out of HA's recorder/history/state
 * machine. The single set command still crosses the ESPHome API in clear unless
 * API encryption (noise PSK) is on, which is a one-time exposure vs. plaintext
 * at rest forever. An echoed [MASK] is ignored so HA can't overwrite the key
 * with the mask.
 *
 * All values are also editable from the device settings screen (DeviceConfig);
 * persistence reads fresh config per field so the two paths don't clobber.
 */
class SlideshowEntity(
    private val configStore: ConfigStore,
    private val scope: CoroutineScope,
    initial: DeviceConfig,
    private val broadcast: (MessageLite) -> Unit,
    // Albums pre-fetched by EspHomeService (empty when Immich isn't configured
    // yet). Drives the album dropdown options.
    private val albums: List<ImmichClient.Album> = emptyList(),
    // Re-run setupServer so the album list re-fetches after URL/key changes.
    private val restart: () -> Unit = {},
) : FeatureModule {

    override val name = "Slideshow"
    private val tag = "Slideshow"

    private val enabledKey = 520
    private val intervalKey = 521
    private val albumKey = 522
    private val urlKey = 523
    private val apiKeyKey = 524
    private val showKey = 525   // Switch: show photos now ON/OFF (on-demand, e.g. Muninn voice)
    private val weatherKey = 527 // Text: HA pushes a formatted weather string here

    /** Serializes config read-modify-write so concurrent HA sets don't clobber. */
    private val persistLock = Mutex()

    // In-memory mirrors for state reporting (getStates is not suspending so it
    // can't read DataStore). Seeded from persisted config; updated on HA set.
    private var immichUrl = initial.immichUrl
    private var apiKeySet = initial.immichApiKey.isNotEmpty()

    init {
        _enabled.value = initial.slideshowEnabled
        _intervalSec.value = initial.slideshowIntervalSec
        _albumId.value = initial.slideshowAlbumId
    }

    override fun getEntities(): List<MessageLite> = listOf(
        Api.ListEntitiesSwitchResponse.newBuilder()
            .setObjectId("android_slideshow")
            .setKey(enabledKey)
            .setName("Slideshow")
            .setIcon("mdi:image-multiple")
            .setEntityCategory(Api.EntityCategory.ENTITY_CATEGORY_CONFIG)
            .build(),
        Api.ListEntitiesNumberResponse.newBuilder()
            .setObjectId("android_slideshow_interval")
            .setKey(intervalKey)
            .setName("Slideshow Interval")
            .setIcon("mdi:timer-outline")
            .setEntityCategory(Api.EntityCategory.ENTITY_CATEGORY_CONFIG)
            .setMinValue(3f)
            .setMaxValue(120f)
            .setStep(1f)
            .setMode(Api.NumberMode.NUMBER_MODE_BOX)
            .setUnitOfMeasurement("s")
            .build(),
        // Album dropdown — options are album names (+ a leading "(none)"), or a
        // single placeholder when Immich isn't configured / reachable yet.
        Api.ListEntitiesSelectResponse.newBuilder()
            .setObjectId("android_slideshow_album")
            .setKey(albumKey)
            .setName("Slideshow Album")
            .setIcon("mdi:folder-image")
            .setEntityCategory(Api.EntityCategory.ENTITY_CATEGORY_CONFIG)
            .addAllOptions(albumOptions())
            .build(),
        Api.ListEntitiesTextResponse.newBuilder()
            .setObjectId("android_immich_url")
            .setKey(urlKey)
            .setName("Immich URL")
            .setIcon("mdi:server-network")
            .setEntityCategory(Api.EntityCategory.ENTITY_CATEGORY_CONFIG)
            .setMinLength(0)
            .setMaxLength(255)
            .build(),
        Api.ListEntitiesTextResponse.newBuilder()
            .setObjectId("android_immich_api_key")
            .setKey(apiKeyKey)
            .setName("Immich API Key")
            .setIcon("mdi:key-variant")
            .setEntityCategory(Api.EntityCategory.ENTITY_CATEGORY_CONFIG)
            .setMinLength(0)
            .setMaxLength(128)
            .setMode(Api.TextMode.TEXT_MODE_PASSWORD)  // masked in the HA UI
            .build(),
        // On-demand override — flipped by Muninn ("show my photos on the <place>")
        // or HA automations. A single switch instead of show/hide buttons so HA
        // shows one clear ON/OFF state that mirrors whether the slideshow is up.
        // ON shows immediately regardless of the idle gate (if Immich is
        // configured); OFF dismisses it. The device reports the live state back so
        // a user tap-to-exit or an idle-triggered show keeps HA in sync.
        Api.ListEntitiesSwitchResponse.newBuilder()
            .setObjectId("android_slideshow_show")
            .setKey(showKey)
            .setName("Show Photos")
            .setIcon("mdi:play-circle")
            .build(),
        // Weather text shown on the slideshow frame (Nest-style). HA owns the
        // source — an automation pushes a pre-formatted string (e.g. "8° 🌧
        // Pouring") from weather.* (Environment Canada). The device just renders
        // it, so no weather logic or HA token lives on the kiosk.
        Api.ListEntitiesTextResponse.newBuilder()
            .setObjectId("android_slideshow_weather")
            .setKey(weatherKey)
            .setName("Slideshow Weather")
            .setIcon("mdi:weather-partly-cloudy")
            .setEntityCategory(Api.EntityCategory.ENTITY_CATEGORY_CONFIG)
            .setMinLength(0)
            .setMaxLength(64)
            .build(),
    )

    override fun getStates(): List<MessageLite> = listOf(
        Api.SwitchStateResponse.newBuilder().setKey(enabledKey).setState(_enabled.value).build(),
        // "Show Photos" override mirrors whether the slideshow is currently up.
        Api.SwitchStateResponse.newBuilder().setKey(showKey).setState(_isActive.value).build(),
        Api.NumberStateResponse.newBuilder().setKey(intervalKey).setState(_intervalSec.value.toFloat()).build(),
        Api.SelectStateResponse.newBuilder().setKey(albumKey).setState(selectedAlbumLabel()).build(),
        Api.TextStateResponse.newBuilder().setKey(urlKey).setState(immichUrl).build(),
        // Write-only: never report the real key, only whether one is set.
        Api.TextStateResponse.newBuilder().setKey(apiKeyKey).setState(if (apiKeySet) MASK else "").build(),
        Api.TextStateResponse.newBuilder().setKey(weatherKey).setState(_weather.value).build(),
    )

    override fun handleMessage(msg: MessageLite): List<MessageLite> {
        return when (msg) {
            is Api.SwitchCommandRequest -> when (msg.key) {
                enabledKey -> {
                    _enabled.value = msg.state
                    Log.i(tag, "Slideshow gate ${if (msg.state) "ON" else "OFF"}")
                    persist { it.copy(slideshowEnabled = _enabled.value) }
                    listOf(Api.SwitchStateResponse.newBuilder().setKey(enabledKey).setState(_enabled.value).build())
                }
                showKey -> {
                    Log.i(tag, "Show Photos ${if (msg.state) "ON" else "OFF"}")
                    if (msg.state) activate() else dismiss()
                    listOf(Api.SwitchStateResponse.newBuilder().setKey(showKey).setState(_isActive.value).build())
                }
                else -> emptyList()
            }

            is Api.NumberCommandRequest -> if (msg.key == intervalKey) {
                _intervalSec.value = msg.state.toInt().coerceIn(3, 120)
                Log.i(tag, "Slideshow interval = ${_intervalSec.value}s")
                persist { it.copy(slideshowIntervalSec = _intervalSec.value) }
                listOf(Api.NumberStateResponse.newBuilder().setKey(intervalKey).setState(_intervalSec.value.toFloat()).build())
            } else emptyList()

            is Api.SelectCommandRequest -> if (msg.key == albumKey) {
                // Map the chosen album NAME back to its UUID (stored value).
                val chosen = msg.state.trim()
                val id = albums.firstOrNull { it.name == chosen }?.id ?: ""
                _albumId.value = id
                Log.i(tag, "Slideshow album = '$chosen' ($id)")
                persist { it.copy(slideshowAlbumId = id) }
                listOf(Api.SelectStateResponse.newBuilder().setKey(albumKey).setState(selectedAlbumLabel()).build())
            } else emptyList()

            is Api.TextCommandRequest -> when (msg.key) {
                urlKey -> {
                    immichUrl = msg.state.trim().trimEnd('/')
                    Log.i(tag, "Immich URL set")
                    persist { it.copy(immichUrl = immichUrl) }
                    // Once both URL + key are present, restart so albums load.
                    if (immichUrl.isNotBlank() && apiKeySet) reloadAlbums()
                    listOf(Api.TextStateResponse.newBuilder().setKey(urlKey).setState(immichUrl).build())
                }
                apiKeyKey -> {
                    val v = msg.state
                    // Ignore the masked echo so HA can't overwrite the real key
                    // with the placeholder. Empty intentionally clears.
                    if (v != MASK) {
                        apiKeySet = v.isNotEmpty()
                        Log.i(tag, "Immich API key ${if (apiKeySet) "set" else "cleared"}")
                        persist { it.copy(immichApiKey = v) }
                        if (apiKeySet && immichUrl.isNotBlank()) reloadAlbums()
                    }
                    listOf(Api.TextStateResponse.newBuilder().setKey(apiKeyKey).setState(if (apiKeySet) MASK else "").build())
                }
                weatherKey -> {
                    // Transient display value — HA refreshes it; no need to persist.
                    _weather.value = msg.state
                    listOf(Api.TextStateResponse.newBuilder().setKey(weatherKey).setState(_weather.value).build())
                }
                else -> emptyList()
            }

            else -> emptyList()
        }
    }

    /** Persist a single field. The read-modify-write is serialized by
     *  [persistLock] so several rapid HA sets (e.g. provisioning url+key+album+
     *  interval at once) can't race: `configStore.update` rewrites EVERY field
     *  (incl. the TokenStore api key) from its snapshot, so concurrent partial
     *  updates with stale snapshots would clobber each other back to empty.
     *  Each patch now reads the freshest config after the previous write lands. */
    private fun persist(patch: (DeviceConfig) -> DeviceConfig) {
        scope.launch {
            persistLock.withLock {
                val cur = configStore.config.first()
                configStore.update(patch(cur))
            }
        }
    }

    /** Dropdown options for the album Select. */
    private fun albumOptions(): List<String> =
        if (albums.isEmpty()) listOf(NO_IMMICH_LABEL)
        else listOf(NONE_LABEL) + albums.map { it.name }

    /** Current Select state — the name of the stored album UUID, else a label. */
    private fun selectedAlbumLabel(): String {
        if (albums.isEmpty()) return NO_IMMICH_LABEL
        return albums.firstOrNull { it.id == _albumId.value }?.name ?: NONE_LABEL
    }

    /**
     * Re-run setupServer (after a short grace period so the in-flight HA ack
     * flushes) to re-fetch the album list and rebuild the dropdown with the new
     * Immich credentials. Mirrors CapabilitySwitch's restart-after-ack pattern.
     */
    private fun reloadAlbums() {
        scope.launch {
            delay(400)
            Log.i(tag, "Reloading albums (Immich config changed) — restarting server")
            restart()
        }
    }

    /** Called from the Activity's idle watcher when inactivity triggers the show. */
    fun activate() {
        if (!_isActive.value) {
            _isActive.value = true
            // Keep the HA "Show Photos" switch in sync when the device itself starts.
            broadcast(Api.SwitchStateResponse.newBuilder().setKey(showKey).setState(true).build())
        }
    }

    /** Called from the Activity when the user taps to dismiss the slideshow. */
    fun dismiss() {
        if (_isActive.value) {
            _isActive.value = false
            // Reflect the device-side dismiss (tap-to-exit) back to HA.
            broadcast(Api.SwitchStateResponse.newBuilder().setKey(showKey).setState(false).build())
        }
    }

    companion object {
        /** Masked sentinel reported for the write-only API key. */
        private const val MASK = "••••••••"

        /** Album dropdown labels for the "no real album selected" cases. */
        private const val NONE_LABEL = "(none)"
        private const val NO_IMMICH_LABEL = "— set Immich URL + key —"

        private val _enabled = MutableStateFlow(false)
        private val _isActive = MutableStateFlow(false)
        private val _intervalSec = MutableStateFlow(10)
        private val _albumId = MutableStateFlow("")
        private val _weather = MutableStateFlow("")

        /** HA "certain days" gate — the idle watcher reads this to choose
         *  slideshow vs dream clock. */
        val enabled: StateFlow<Boolean> = _enabled

        /** True while the slideshow is showing (idle screen saver active). */
        val isActive: StateFlow<Boolean> = _isActive

        val intervalSec: StateFlow<Int> = _intervalSec
        val albumId: StateFlow<String> = _albumId

        /** Weather string for the frame, pushed by HA from a weather.* entity. */
        val weather: StateFlow<String> = _weather
    }
}
