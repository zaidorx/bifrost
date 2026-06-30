package com.kai.esphome.service

import android.companion.CompanionDeviceService
import android.os.Build
import android.util.Log
import androidx.annotation.RequiresApi

/**
 * CompanionDeviceService that allows the app to run in the background
 * and perform BLE scanning even when the screen is off.
 *
 * Once the app is associated via CompanionDeviceManager, this service
 * grants the system permission to keep BLE scans active.
 *
 * Requires API 31+ (Android 12). On older devices, BLE scanning relies
 * on the SCREEN_DIM_WAKE_LOCK instead.
 */
@RequiresApi(Build.VERSION_CODES.S)
class CompanionService : CompanionDeviceService() {

    override fun onDeviceAppeared(address: String) {
        Log.i("CompanionService", "Device appeared: $address")
    }

    override fun onDeviceDisappeared(address: String) {
        Log.i("CompanionService", "Device disappeared: $address")
    }
}
