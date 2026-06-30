package com.kai.esphome.feature.update

import android.app.PendingIntent
import android.app.admin.DevicePolicyManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageInstaller
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.util.Log
import com.kai.esphome.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

/**
 * Self-updater for sideloaded installs. Polls a LAN endpoint for a newer
 * build and installs it via PackageInstaller — removes the need to push
 * APKs over adb for every update.
 *
 * `latest.json` schema:
 *   {
 *     "versionCode": 3,
 *     "versionName": "1.2.0",
 *     "url": "http://host/path/app.apk",
 *     "sha256": "<hex>"          // optional but recommended
 *   }
 *
 * Install path, in priority order (see [installApk]):
 *   1. **Device owner** — silent PackageInstaller (USER_ACTION_NOT_REQUIRED).
 *      Provision once: `adb shell dpm set-device-owner
 *      com.kai.esphome/.admin.KaiDeviceAdminReceiver` (no accounts on device).
 *   2. **Root** — silent `su -c pm install` (covers rooted-but-not-owner
 *      devices like the T90). APK streamed over stdin to dodge SELinux/app-
 *      data read issues.
 *   3. **Fallback** — plain PackageInstaller, which surfaces the system
 *      "Update?" prompt (one on-screen tap).
 *
 * The new APK must be signed with the SAME key as the installed one or the
 * install is rejected regardless of path.
 */
class UpdateChecker(
    private val context: Context,
    private val updateUrl: String,
    private val onStatus: (String) -> Unit,
) {
    private val tag = "UpdateChecker"
    private val client = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(120, TimeUnit.SECONDS)
        .build()

    @Volatile private var checking = false

    private fun setStatus(s: String) {
        Log.i(tag, s)
        onStatus(s)
    }

    /** Check the endpoint and, if a newer build exists, download + install it. */
    suspend fun check(manual: Boolean) = withContext(Dispatchers.IO) {
        if (updateUrl.isBlank()) { setStatus("no update URL configured"); return@withContext }
        if (checking) { Log.d(tag, "check already in progress"); return@withContext }
        checking = true
        try {
            setStatus("checking for updates…")
            val json = httpGet(updateUrl) ?: run { setStatus("check failed (server unreachable)"); return@withContext }
            val obj = JSONObject(json)
            val remoteCode = obj.getInt("versionCode")
            val remoteName = obj.optString("versionName", remoteCode.toString())
            val apkUrl = obj.getString("url")
            val sha256 = obj.optString("sha256", "").lowercase()

            if (remoteCode <= BuildConfig.VERSION_CODE) {
                setStatus("up to date (v${BuildConfig.VERSION_NAME})")
                return@withContext
            }

            setStatus("downloading v$remoteName…")
            val apk = downloadApk(apkUrl) ?: run { setStatus("download failed"); return@withContext }

            if (sha256.isNotEmpty()) {
                val actual = sha256(apk)
                if (!actual.equals(sha256, ignoreCase = true)) {
                    apk.delete()
                    setStatus("checksum mismatch — aborted")
                    Log.e(tag, "sha256 mismatch: want=$sha256 got=$actual")
                    return@withContext
                }
            }

            setStatus("installing v$remoteName…")
            installApk(apk, remoteName)
        } catch (e: Exception) {
            Log.e(tag, "update check error", e)
            setStatus("error: ${e.message}")
        } finally {
            checking = false
        }
    }

    private fun httpGet(url: String): String? = try {
        client.newCall(Request.Builder().url(url).build()).execute().use { r ->
            if (!r.isSuccessful) { Log.w(tag, "GET $url -> ${r.code}"); null }
            else r.body?.string()
        }
    } catch (e: Exception) { Log.w(tag, "GET $url failed: ${e.message}"); null }

    private fun downloadApk(url: String): File? = try {
        client.newCall(Request.Builder().url(url).build()).execute().use { r ->
            if (!r.isSuccessful) { Log.w(tag, "APK GET -> ${r.code}"); return null }
            val out = File(context.cacheDir, "update.apk")
            r.body?.byteStream()?.use { input -> out.outputStream().use { input.copyTo(it) } }
            out
        }
    } catch (e: Exception) { Log.w(tag, "APK download failed: ${e.message}"); null }

    private fun sha256(f: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        f.inputStream().use { ins ->
            val buf = ByteArray(8192)
            while (true) { val n = ins.read(buf); if (n < 0) break; md.update(buf, 0, n) }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    private fun installApk(apk: File, versionName: String) {
        val pm = context.packageManager
        val deviceOwner = isDeviceOwner()

        // 1. Rooted-but-not-owner devices (e.g. T90): silent shell install.
        //    Skip when we're device owner — the session path is cleaner there.
        if (!deviceOwner && tryRootInstall(apk, versionName)) return

        // 2. Non-owner devices need the "install unknown apps" grant for the
        //    session path. Device owner is exempt.
        if (!deviceOwner && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
            && !pm.canRequestPackageInstalls()) {
            setStatus("grant 'install unknown apps' to enable updates")
            try {
                context.startActivity(
                    Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                        Uri.parse("package:${context.packageName}"))
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            } catch (_: Exception) {}
            return
        }

        // 3. PackageInstaller session. Silent when device owner; otherwise the
        //    receiver surfaces the system "Update?" prompt.
        val installer = pm.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
        if (deviceOwner && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            // A privileged installer must opt out of the confirmation UI.
            params.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
        }
        val sessionId = installer.createSession(params)
        installer.openSession(sessionId).use { session ->
            apk.inputStream().use { input ->
                session.openWrite("apk", 0, apk.length()).use { out ->
                    input.copyTo(out)
                    session.fsync(out)
                }
            }
            val action = "com.kai.esphome.UPDATE_INSTALL.$sessionId"
            registerInstallReceiver(action, versionName)
            val flags = PendingIntent.FLAG_UPDATE_CURRENT or
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0
            val pi = PendingIntent.getBroadcast(
                context, sessionId, Intent(action).setPackage(context.packageName), flags
            )
            session.commit(pi.intentSender)
        }
    }

    /** True if this app has been provisioned as the device owner. */
    private fun isDeviceOwner(): Boolean = try {
        val dpm = context.getSystemService(Context.DEVICE_POLICY_SERVICE) as DevicePolicyManager
        dpm.isDeviceOwnerApp(context.packageName)
    } catch (e: Exception) {
        Log.w(tag, "device-owner check failed: ${e.message}"); false
    }

    /**
     * Silent install via root: `su -c pm install -r -S <size>` with the APK
     * streamed over stdin (avoids pm reading our app-private cache dir under
     * SELinux). Returns true on a confirmed "Success". Returns false — letting
     * the caller fall through — when su is absent or the install fails.
     *
     * Note: a successful reinstall kills this process, so the trailing status
     * may never be delivered; the kiosk autostart relaunches the new build.
     */
    private fun tryRootInstall(apk: File, versionName: String): Boolean {
        return try {
            val proc = ProcessBuilder("su", "-c", "pm install -r -S ${apk.length()}")
                .redirectErrorStream(true)
                .start()
            apk.inputStream().use { it.copyTo(proc.outputStream) }
            proc.outputStream.close()
            val out = proc.inputStream.bufferedReader().readText().trim()
            val ok = proc.waitFor() == 0 && out.contains("Success", ignoreCase = true)
            if (ok) {
                setStatus("updated to v$versionName (silent/root)")
                Log.i(tag, "root install ok: $out")
            } else {
                Log.w(tag, "root install not used (rc/out): $out")
            }
            ok
        } catch (e: Exception) {
            // No su binary / not rooted → fall through to the next path.
            Log.d(tag, "root install unavailable: ${e.message}")
            false
        }
    }

    private fun registerInstallReceiver(action: String, versionName: String) {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context, intent: Intent) {
                when (val code = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, -999)) {
                    PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                        // Normal (non-owner) app: surface the system install prompt.
                        val confirm = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU)
                            intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
                        else @Suppress("DEPRECATION") intent.getParcelableExtra(Intent.EXTRA_INTENT)
                        confirm?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        try { context.startActivity(confirm) } catch (e: Exception) {
                            Log.e(tag, "confirm launch failed", e)
                        }
                        setStatus("tap Update on screen (v$versionName)")
                    }
                    PackageInstaller.STATUS_SUCCESS -> {
                        setStatus("updated to v$versionName")
                        unregister(this)
                    }
                    else -> {
                        val msg = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)
                        setStatus("install failed: $msg")
                        Log.e(tag, "install failed code=$code msg=$msg")
                        unregister(this)
                    }
                }
            }
        }
        val filter = IntentFilter(action)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            context.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            @Suppress("UnspecifiedRegisterReceiverFlag")
            context.registerReceiver(receiver, filter)
        }
    }

    private fun unregister(r: BroadcastReceiver) {
        try { context.unregisterReceiver(r) } catch (_: Exception) {}
    }
}
