package com.kai.esphome.admin

import android.app.admin.DeviceAdminReceiver

/**
 * Device-admin receiver — exists so the app can be provisioned as the
 * **device owner** on single-app kiosk tablets:
 *
 *   adb shell dpm set-device-owner com.kai.esphome/.admin.KaiDeviceAdminReceiver
 *
 * (run once per device, while NO accounts are configured). A device-owner
 * app may install/update APKs silently via PackageInstaller — no on-screen
 * "Update?" tap. Declaring this receiver is inert until that provisioning
 * step runs; it changes nothing on non-owner devices.
 *
 * Silent self-update logic lives in [com.kai.esphome.feature.update.UpdateChecker];
 * it checks isDeviceOwnerApp() (and falls back to a root `pm install` for
 * rooted-but-not-owner devices like the T90, then the system dialog).
 */
class KaiDeviceAdminReceiver : DeviceAdminReceiver()
