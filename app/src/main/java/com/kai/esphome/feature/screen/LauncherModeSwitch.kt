package com.kai.esphome.feature.screen

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.provider.Settings
import android.util.Log
import com.google.protobuf.MessageLite
import com.kai.esphome.data.ConfigStore
import com.kai.esphome.data.DeviceConfig
import com.kai.esphome.feature.FeatureModule
import com.kai.esphome.proto.Api
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * Toggles whether this app is registered as a HOME launcher. ON enables the
 * HomeLauncherAlias component → Android offers Bifrost as a Home app
 * choice and opens the Home-app settings so the user can confirm. OFF
 * disables the alias → Android falls back to the previously-selected
 * launcher.
 *
 * Android does NOT let an app silently become the default Home — the system
 * Home picker is the user's choice. This switch makes the candidate appear /
 * disappear and surfaces the picker; selecting is still a user step.
 */
class LauncherModeSwitch(
    private val context: Context,
    private val configStore: ConfigStore,
    private val scope: CoroutineScope,
    initial: DeviceConfig,
    private val broadcast: (MessageLite) -> Unit,
) : FeatureModule {

    override val name = "LauncherMode"
    private val tag = "LauncherMode"
    private val entityKey = 505

    init {
        _isActive.value = initial.launcherEnabled
        // Reconcile manifest component state with stored config in case the
        // app was reinstalled or the user toggled it before this boot.
        applyComponentState(initial.launcherEnabled)
    }

    override fun getEntities(): List<MessageLite> = listOf(
        Api.ListEntitiesSwitchResponse.newBuilder()
            .setObjectId("android_launcher_mode")
            .setKey(entityKey)
            .setName("Launcher Mode")
            .setIcon("mdi:home-import-outline")
            .setEntityCategory(Api.EntityCategory.ENTITY_CATEGORY_CONFIG)
            .build()
    )

    override fun getStates(): List<MessageLite> = listOf(buildStateResponse())

    override fun handleMessage(msg: MessageLite): List<MessageLite> {
        if (msg !is Api.SwitchCommandRequest || msg.key != entityKey) return emptyList()
        val on = msg.state
        Log.i(tag, "Launcher mode ${if (on) "ON" else "OFF"}")
        _isActive.value = on
        applyComponentState(on)
        scope.launch {
            val cur = configStore.config.first()
            configStore.update(cur.copy(launcherEnabled = on))
        }
        if (on) {
            // Nudge the user to actually select us as the default Home. Without
            // this, the alias is just a candidate sitting in the system list.
            promptHomeAppPicker()
        }
        return listOf(buildStateResponse())
    }

    private fun applyComponentState(enabled: Boolean) {
        val alias = ComponentName(context, "com.kai.esphome.HomeLauncherAlias")
        val target = if (enabled) {
            PackageManager.COMPONENT_ENABLED_STATE_ENABLED
        } else {
            PackageManager.COMPONENT_ENABLED_STATE_DISABLED
        }
        try {
            context.packageManager.setComponentEnabledSetting(
                alias,
                target,
                PackageManager.DONT_KILL_APP,
            )
            Log.i(tag, "HomeLauncherAlias → ${if (enabled) "enabled" else "disabled"}")
        } catch (e: Exception) {
            Log.e(tag, "Failed to toggle HomeLauncherAlias", e)
        }
    }

    private fun promptHomeAppPicker() {
        try {
            val intent = Intent(Settings.ACTION_HOME_SETTINGS).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
        } catch (e: Exception) {
            Log.w(tag, "Could not open Home settings picker: ${e.message}")
        }
    }

    private fun buildStateResponse(): Api.SwitchStateResponse =
        Api.SwitchStateResponse.newBuilder()
            .setKey(entityKey)
            .setState(_isActive.value)
            .build()

    companion object {
        private val _isActive = MutableStateFlow(false)
        val isActive: StateFlow<Boolean> = _isActive
    }
}
