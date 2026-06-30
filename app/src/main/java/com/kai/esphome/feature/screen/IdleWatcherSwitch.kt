package com.kai.esphome.feature.screen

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
 * Per-device gate for the inactivity → dream-clock watcher.
 * Independent of Auto Dim so HA automations can suppress the screen
 * saver (e.g. while kitchen cabinet LEDs are on, or during the day /
 * when someone is present) without disturbing the auto-dim brightness.
 *
 * The state is PERSISTED: HA owns the on/off logic but only re-asserts on
 * edges (sunrise, presence change). Without persistence an app restart
 * (reboot or self-update) reverted the gate to "clock allowed" and the
 * clock would pop up mid-day until HA's next edge. Persisting restores
 * HA's last command across restarts.
 */
class IdleWatcherSwitch(
    private val configStore: ConfigStore,
    private val scope: CoroutineScope,
    initial: DeviceConfig,
    private val broadcast: (MessageLite) -> Unit,
) : FeatureModule {

    override val name = "IdleWatcher"
    private val tag = "IdleWatcher"
    private val entityKey = 504

    init {
        _isActive.value = initial.idleWatcherEnabled
    }

    override fun getEntities(): List<MessageLite> = listOf(buildEntityResponse())
    override fun getStates(): List<MessageLite> = listOf(buildStateResponse())

    override fun handleMessage(msg: MessageLite): List<MessageLite> {
        if (msg !is Api.SwitchCommandRequest || msg.key != entityKey) return emptyList()
        Log.i(tag, "Idle watcher ${if (msg.state) "ON" else "OFF"}")
        _isActive.value = msg.state
        scope.launch {
            val cur = configStore.config.first()
            configStore.update(cur.copy(idleWatcherEnabled = msg.state))
        }
        return listOf(buildStateResponse())
    }

    private fun buildEntityResponse(): Api.ListEntitiesSwitchResponse =
        Api.ListEntitiesSwitchResponse.newBuilder()
            .setObjectId("android_idle_watcher")
            .setKey(entityKey)
            .setName("Idle Watcher")
            .setIcon("mdi:timer-sand")
            .build()

    private fun buildStateResponse(): Api.SwitchStateResponse =
        Api.SwitchStateResponse.newBuilder()
            .setKey(entityKey)
            .setState(_isActive.value)
            .build()

    companion object {
        private val _isActive = MutableStateFlow(true)
        val isActive: StateFlow<Boolean> = _isActive
    }
}
