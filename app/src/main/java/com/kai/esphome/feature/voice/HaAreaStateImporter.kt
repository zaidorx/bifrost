package com.kai.esphome.feature.voice

import android.util.Log
import com.google.protobuf.MessageLite
import com.kai.esphome.feature.FeatureModule
import com.kai.esphome.proto.Api
import org.json.JSONObject

/**
 * Pulls this device's assigned area from HA over the existing ESPHome
 * native API connection — no per-device HA token required.
 *
 * Wire-level flow (proto ids 38 / 39 / 40):
 *   1. HA → device: SubscribeHomeAssistantStatesRequest (id 38)
 *   2. device → HA: SubscribeHomeAssistantStateResponse (id 39)
 *      — declaring `entity_id="sensor.esphome_device_rooms" attribute="rooms"`.
 *   3. HA → device: HomeAssistantStateResponse (id 40)
 *      — pushed initially and on every change. `state` carries the
 *      sensor's `rooms` attribute (a Python repr of `{node: area, ...}`
 *      from the HA template sensor — see HA config in
 *      kai-hq/scripts/voice-hub/SATELLITE_ROOM_RMS_HANDOUT.md).
 *
 * On each push we parse the dict, look up our own node (with hyphens
 * underscored — matching ESPHome's entity_id slugification), and feed
 * [[RoomState]].
 */
class HaAreaStateImporter(
    deviceName: String,
) : FeatureModule {

    override val name = "HaAreaStateImporter"
    private val tag = "HaAreaImport"

    /**
     * Local node name normalised to HA's entity_id slug shape: lowercase
     * with hyphens / spaces collapsed to underscores. We compare against
     * the dict keys HA produces from `device_attr(dev, 'name')` slugified
     * the same way.
     */
    private val node: String = deviceName.lowercase()
        .replace(Regex("[\\s-]+"), "_")
        .replace(Regex("[^a-z0-9_]+"), "")

    private val targetEntity = "sensor.esphome_device_rooms"
    private val targetAttribute = "rooms"

    override fun handleMessage(msg: MessageLite): List<MessageLite> {
        return when (msg) {
            is Api.SubscribeHomeAssistantStatesRequest -> {
                Log.i(tag, "HA asked for state subscriptions; requesting $targetEntity.$targetAttribute")
                listOf(
                    Api.SubscribeHomeAssistantStateResponse.newBuilder()
                        .setEntityId(targetEntity)
                        .setAttribute(targetAttribute)
                        .setOnce(false)
                        .build()
                )
            }
            is Api.HomeAssistantStateResponse -> {
                if (msg.entityId == targetEntity && msg.attribute == targetAttribute) {
                    handleRoomsPush(msg.state)
                }
                emptyList()
            }
            else -> emptyList()
        }
    }

    /**
     * HA template attributes come back as a Python-repr dict literal:
     *   {'pixel_6a': 'Gym', 't90': 'Master bedroom', ...}
     * single-quoted, no JSON guarantee. Normalise to JSON and parse.
     * Empty or malformed payload → log + leave RoomState alone.
     */
    private fun handleRoomsPush(raw: String) {
        if (raw.isBlank()) {
            Log.w(tag, "empty rooms payload")
            return
        }
        val jsonish = raw.replace('\'', '"')
        val area = try {
            val obj = JSONObject(jsonish)
            // Try multiple slugifications — HA device names can be prefixed
            // with `android_` or not, and the local deviceName may have an
            // extra `old_` legacy prefix or differ in word boundaries.
            val candidates = sequenceOf(
                node,
                "android_$node",
                node.removePrefix("android_"),
                node.removePrefix("old_"),
            ).distinct().toList()
            // Exact-key match first…
            val direct = candidates
                .map { obj.optString(it, "") }
                .firstOrNull { it.isNotEmpty() }
            // …then fall back to fuzzy: any dict key whose substring of
            // alnums matches our node's substring. Picks the longest match
            // to avoid mistaking "android_pixel" for "android_pixel_xl".
            val fuzzy = direct ?: run {
                val keys = obj.keys().asSequence().toList()
                val nodeBare = node.replace("_", "")
                keys.asSequence()
                    .map { it to it.replace("_", "") }
                    .filter { (_, bare) -> bare == nodeBare || bare.contains(nodeBare) || nodeBare.contains(bare) }
                    .sortedByDescending { (_, bare) -> bare.length }
                    .map { (k, _) -> obj.optString(k, "") }
                    .firstOrNull { it.isNotEmpty() }
            }
            fuzzy ?: ""
        } catch (e: Throwable) {
            Log.w(tag, "parse failed: ${e.message} payload[0..60]=${raw.take(60)}")
            return
        }
        if (area.isEmpty()) {
            Log.i(tag, "no area assigned for node='$node' in rooms dict; leaving RoomState as-is")
            return
        }
        Log.i(tag, "HA→room push for node='$node' → '$area'")
        RoomState.setFromHa(area)
    }
}
