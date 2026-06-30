package com.kai.esphome.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import com.kai.esphome.MainActivity

class BootReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            Intent.ACTION_BOOT_COMPLETED,
            Intent.ACTION_MY_PACKAGE_REPLACED,
            "com.kai.esphome.START_SERVICE" -> {
                Log.i("BootReceiver", "Starting service (action=${intent.action})")

                // Always start the foreground service directly first. On Android
                // 10+ background activity starts are silently blocked without
                // throwing, so the activity-only path can leave the service
                // completely unstarted. The service's onStartCommand is idempotent
                // (skips if already running), so dual-start is safe.
                val serviceIntent = Intent(context, EspHomeService::class.java)
                androidx.core.content.ContextCompat.startForegroundService(context, serviceIntent)

                // Also try to launch the activity. If it succeeds the service
                // will get the full FGS type set (CAMERA+MIC) from the TOP
                // state. If blocked (background start) the service is already
                // running from the direct path above.
                try {
                    val activityIntent = Intent(context, MainActivity::class.java).apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    context.startActivity(activityIntent)
                } catch (e: Exception) {
                    Log.d("BootReceiver", "Activity start not possible from background: ${e.message}")
                }
            }
        }
    }
}
