package com.kai.esphome

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.os.Build

class EspHomeApp : Application() {

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
        // Disk cache for the photo slideshow (Immich thumbnails + internet fallback).
        com.kai.esphome.data.ImmichClient.setCacheDir(java.io.File(cacheDir, "immich"))
    }

    private fun createNotificationChannel() {
        // NotificationChannel is API 26+ (Oreo). On older Android there's
        // no channel concept — notifications just use the app's default
        // importance — so we simply skip this call.
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return

        val channel = NotificationChannel(
            CHANNEL_ID,
            getString(R.string.notification_channel_name),
            NotificationManager.IMPORTANCE_DEFAULT
        ).apply {
            description = getString(R.string.notification_channel_description)
            setShowBadge(false)
        }
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(channel)
    }

    companion object {
        const val CHANNEL_ID = "esphome_service"
    }
}
