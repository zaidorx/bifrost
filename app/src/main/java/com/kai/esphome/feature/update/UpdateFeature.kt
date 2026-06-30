package com.kai.esphome.feature.update

import android.app.admin.DevicePolicyManager
import android.content.Context
import android.util.Log
import com.google.protobuf.MessageLite
import com.kai.esphome.BuildConfig
import com.kai.esphome.feature.FeatureModule
import com.kai.esphome.proto.Api
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Exposes the self-updater to HA:
 *  - a "Check for Updates" button (manual trigger), and
 *  - an "Update Status" text sensor (current version + progress).
 * Also polls the endpoint on a schedule (startup + every few hours).
 */
class UpdateFeature(
    context: Context,
    private val updateUrl: String,
    private val autoCheck: Boolean,
    private val scope: CoroutineScope,
    private val broadcast: (MessageLite) -> Unit,
) : FeatureModule {

    override val name = "Update"
    private val tag = "UpdateFeature"
    // Own keys 700-701. Were 510/511, which collided with MicMuteSwitch (510)
    // and MotionAwareAutoDim (510/511) — that overlap let the Idle Timeout
    // number (5.0) race the Update Status text sensor on the wire. Keep unique
    // per device (see the allocation map in EspHomeService).
    private val buttonKey = 700
    private val statusKey = 701

    // Silent-install capability, surfaced in the status so a probe shows each
    // device's update mode at a glance: "device-owner" installs silently;
    // "standard" relies on root (if granted) or the system prompt at install
    // time. Cheap, passive check — does NOT invoke su.
    private val installMode: String = try {
        val dpm = context.getSystemService(Context.DEVICE_POLICY_SERVICE) as DevicePolicyManager
        if (dpm.isDeviceOwnerApp(context.packageName)) "device-owner" else "standard"
    } catch (e: Exception) { "standard" }

    @Volatile
    private var statusText =
        "v${BuildConfig.VERSION_NAME} (code ${BuildConfig.VERSION_CODE}) · $installMode"

    private val checker = UpdateChecker(context, updateUrl) { s ->
        statusText = s
        broadcast(buildStatusState())
    }

    fun start() {
        if (!autoCheck || updateUrl.isBlank()) {
            Log.i(tag, "auto-update off (autoCheck=$autoCheck, urlSet=${updateUrl.isNotBlank()})")
            return
        }
        scope.launch {
            delay(STARTUP_DELAY_MS) // let the device settle after boot before pulling
            while (true) {
                checker.check(manual = false)
                delay(CHECK_INTERVAL_MS)
            }
        }
    }

    override fun getEntities(): List<MessageLite> = listOf(
        Api.ListEntitiesButtonResponse.newBuilder()
            .setObjectId("android_check_update")
            .setKey(buttonKey)
            .setName("Check for Updates")
            .setIcon("mdi:cloud-download")
            .setEntityCategory(Api.EntityCategory.ENTITY_CATEGORY_CONFIG)
            .build(),
        Api.ListEntitiesTextSensorResponse.newBuilder()
            .setObjectId("android_update_status")
            .setKey(statusKey)
            .setName("Update Status")
            .setIcon("mdi:update")
            .setEntityCategory(Api.EntityCategory.ENTITY_CATEGORY_DIAGNOSTIC)
            .build(),
    )

    override fun getStates(): List<MessageLite> = listOf(buildStatusState())

    override fun handleMessage(msg: MessageLite): List<MessageLite> {
        if (msg is Api.ButtonCommandRequest && msg.key == buttonKey) {
            Log.i(tag, "manual update check requested from HA")
            scope.launch { checker.check(manual = true) }
        }
        return emptyList()
    }

    private fun buildStatusState(): Api.TextSensorStateResponse =
        Api.TextSensorStateResponse.newBuilder()
            .setKey(statusKey)
            .setState(statusText)
            .build()

    companion object {
        private const val STARTUP_DELAY_MS = 30_000L
        private const val CHECK_INTERVAL_MS = 6 * 60 * 60 * 1000L // 6 hours
    }
}
