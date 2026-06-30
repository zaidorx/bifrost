package com.kai.esphome.feature.ble

import android.annotation.SuppressLint
import android.bluetooth.BluetoothManager
import android.bluetooth.le.BluetoothLeScanner
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import com.google.protobuf.ByteString
import com.google.protobuf.MessageLite
import com.kai.esphome.feature.FeatureModule
import com.kai.esphome.proto.Api

private const val BATCH_FLUSH_INTERVAL_MS = 500L
private const val MAX_BATCH_SIZE = 32
private const val SCAN_RESTART_INTERVAL_MS = 25 * 60 * 1000L // restart scan every 25 min to avoid Android throttling

/**
 * BLE advertisement proxy. Scans for BLE advertisements and forwards them
 * to Home Assistant via the ESPHome native API for Bermuda presence detection.
 */
class BleProxy(
    private val context: Context,
    private val broadcast: (MessageLite) -> Unit,
    private val configuredMac: String = "",
) : FeatureModule {

    override val name = "BleProxy"
    private val tag = "BleProxy"

    private val bluetoothManager = context.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager
    private val scanner: BluetoothLeScanner? get() = bluetoothManager.adapter?.bluetoothLeScanner
    private val handler = Handler(Looper.getMainLooper())

    private val batch = mutableListOf<Api.BluetoothLERawAdvertisement>()
    private var subscribed = false
    private var scanning = false
    private val restartRunnable = Runnable { restartScanning() }

    val bluetoothMac: String
        @SuppressLint("HardwareIds")
        get() {
            // 1. Use manually configured MAC if set
            if (configuredMac.isNotEmpty() && configuredMac != "02:00:00:00:00:00") {
                return configuredMac.uppercase()
            }
            // 2. Try Settings.Secure (works on rooted devices or system apps)
            val settingsMac = try {
                android.provider.Settings.Secure.getString(
                    context.contentResolver, "bluetooth_address"
                )?.uppercase()
            } catch (_: Exception) { null }
            if (!settingsMac.isNullOrEmpty() && settingsMac != "02:00:00:00:00:00") {
                return settingsMac
            }
            // 3. Try BluetoothAdapter (returns 02:00:00:00:00:00 on Android 12+)
            val adapterMac = try {
                bluetoothManager.adapter?.address?.uppercase()
            } catch (_: SecurityException) { null }
            if (!adapterMac.isNullOrEmpty() && adapterMac != "02:00:00:00:00:00") {
                return adapterMac
            }
            // 4. Generate a stable MAC from ANDROID_ID — unique per device, survives reboots.
            //    Uses the locally-administered bit (second nibble is 2/6/A/E) so it won't
            //    collide with real IEEE-assigned MACs.
            return generateStableMac()
        }

    private fun generateStableMac(): String {
        val androidId = android.provider.Settings.Secure.getString(
            context.contentResolver, android.provider.Settings.Secure.ANDROID_ID
        ) ?: "esphome-android"
        val hash = java.security.MessageDigest.getInstance("SHA-256")
            .digest(androidId.toByteArray())
        // Set locally-administered bit (bit 1 of first byte) and clear multicast bit (bit 0)
        val b0 = (hash[0].toInt() and 0xFC) or 0x02
        return "%02X:%02X:%02X:%02X:%02X:%02X".format(
            b0, hash[1].toInt() and 0xFF, hash[2].toInt() and 0xFF,
            hash[3].toInt() and 0xFF, hash[4].toInt() and 0xFF, hash[5].toInt() and 0xFF
        )
    }

    val featureFlags: Int
        get() = FEATURE_PASSIVE_SCAN or FEATURE_RAW_ADVERTISEMENTS

    /** Start scanning immediately from the foreground service context. */
    fun startPreScanning() {
        subscribed = true
        startScanning()
    }

    override fun handleMessage(msg: MessageLite): List<MessageLite> {
        return when (msg) {
            is Api.SubscribeBluetoothLEAdvertisementsRequest -> {
                Log.i(tag, "BLE subscribe requested")
                subscribed = true
                startScanning()
                emptyList()
            }
            is Api.UnsubscribeBluetoothLEAdvertisementsRequest -> {
                Log.i(tag, "BLE unsubscribe requested")
                subscribed = false
                stopScanning()
                emptyList()
            }
            is Api.SubscribeBluetoothConnectionsFreeRequest -> {
                listOf(Api.BluetoothConnectionsFreeResponse.newBuilder()
                    .setFree(0)
                    .setLimit(0)
                    .build())
            }
            else -> emptyList()
        }
    }

    private fun startScanning() {
        // Must run on main thread for BLE scanner callbacks
        handler.post { doStartScanning() }
    }

    @SuppressLint("MissingPermission")
    private fun doStartScanning() {
        if (scanning) return
        val leScanner = scanner
        if (leScanner == null) {
            Log.e(tag, "BLE scanner not available")
            return
        }

        val settings = ScanSettings.Builder()
            .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
            .build()

        // Use an empty ScanFilter list (not null) to avoid Android classifying this as an
        // "unfiltered" scan which can be downgraded to opportunistic mode. iBeacon packets
        // are delivered as long as the BLUETOOTH_SCAN permission does NOT carry the
        // neverForLocation flag — see manifest.
        val filters = listOf(ScanFilter.Builder().build())

        try {
            leScanner.startScan(filters, settings, scanCallback)
            scanning = true
            scheduleFlush()
            scheduleScanRestart()
            Log.i(tag, "BLE scanning started")
        } catch (e: Exception) {
            Log.e(tag, "Failed to start BLE scan: ${e.message}")
        }
    }

    private fun stopScanning() {
        handler.post { doStopScanning() }
    }

    private fun scheduleScanRestart() {
        handler.removeCallbacks(restartRunnable)
        handler.postDelayed(restartRunnable, SCAN_RESTART_INTERVAL_MS)
    }

    @SuppressLint("MissingPermission")
    private fun restartScanning() {
        if (!subscribed || !scanning) return
        Log.i(tag, "Restarting BLE scan to avoid Android throttling")
        try {
            scanner?.stopScan(scanCallback)
        } catch (_: Exception) {}
        scanning = false
        scanResultCount = 0
        doStartScanning()
    }

    @SuppressLint("MissingPermission")
    private fun doStopScanning() {
        if (!scanning) return
        handler.removeCallbacks(restartRunnable)
        handler.removeCallbacksAndMessages(null)
        try {
            scanner?.stopScan(scanCallback)
        } catch (e: Exception) {
            Log.w(tag, "Error stopping scan: ${e.message}")
        }
        scanning = false
        flushBatch()
        Log.i(tag, "BLE scanning stopped")
    }

    @Volatile private var scanResultCount = 0

    private val scanCallback = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            scanResultCount++
            if (scanResultCount <= 3 || scanResultCount % 100 == 0) {
                Log.d(tag, "onScanResult #$scanResultCount: ${result.device.address} rssi=${result.rssi}")
            }
            // DIAGNOSTIC: on every 50th scan, log what manufacturer IDs the scanRecord exposes.
            // On iBeacon matches, log separately. Remove after diagnosis.
            if (scanResultCount % 50 == 0) {
                val mfgMap = result.scanRecord?.manufacturerSpecificData
                val ids = mutableListOf<String>()
                if (mfgMap != null) {
                    for (i in 0 until mfgMap.size()) {
                        val cid = mfgMap.keyAt(i)
                        val data = mfgMap.valueAt(i)
                        ids.add("${String.format("%04x", cid)}(${data.size})")
                    }
                }
                val raw = result.scanRecord?.bytes
                val rawHex = raw?.take(24)?.joinToString("") { "%02x".format(it) } ?: "null"
                Log.d(tag, "DIAG #$scanResultCount mac=${result.device.address} mfg=$ids rawHex=$rawHex rssi=${result.rssi}")
            }
            val mfg = result.scanRecord?.getManufacturerSpecificData(0x004C)
            if (mfg != null && mfg.size >= 23 && mfg[0].toInt() == 0x02 && mfg[1].toInt() == 0x15) {
                val uuid = mfg.sliceArray(2..17).joinToString("") { "%02x".format(it) }
                val major = ((mfg[18].toInt() and 0xFF) shl 8) or (mfg[19].toInt() and 0xFF)
                val minor = ((mfg[20].toInt() and 0xFF) shl 8) or (mfg[21].toInt() and 0xFF)
                Log.d(tag, "iBeacon mac=${result.device.address} uuid=$uuid maj=$major min=$minor rssi=${result.rssi} cb=$callbackType")
            }
            processScanResult(result)
        }

        override fun onBatchScanResults(results: List<ScanResult>) {
            Log.d(tag, "onBatchScanResults: ${results.size} results")
            for (result in results) {
                processScanResult(result)
            }
        }

        override fun onScanFailed(errorCode: Int) {
            Log.e(tag, "BLE scan failed with error code: $errorCode, will retry in 10s")
            scanning = false
            if (subscribed) {
                handler.postDelayed({ startScanning() }, 10_000)
            }
        }
    }

    private fun processScanResult(result: ScanResult) {
        val address = macToUint64(result.device.address) ?: return
        val rssi = result.rssi
        val addressType = if (result.device.type == android.bluetooth.BluetoothDevice.DEVICE_TYPE_LE) 1 else 0
        val rawData = trimAdData(result.scanRecord?.bytes ?: return)
        if (rawData.isEmpty()) return

        val adv = Api.BluetoothLERawAdvertisement.newBuilder()
            .setAddress(address)
            .setRssi(rssi)
            .setAddressType(addressType)
            .setData(ByteString.copyFrom(rawData))
            .build()

        synchronized(batch) {
            batch.add(adv)
            if (batch.size >= MAX_BATCH_SIZE) {
                flushBatch()
            }
        }
    }

    private fun scheduleFlush() {
        handler.postDelayed({
            flushBatch()
            if (subscribed && scanning) {
                scheduleFlush()
            }
        }, BATCH_FLUSH_INTERVAL_MS)
    }

    private fun flushBatch() {
        val toSend: List<Api.BluetoothLERawAdvertisement>
        synchronized(batch) {
            if (batch.isEmpty()) return
            toSend = ArrayList(batch)
            batch.clear()
        }

        Log.d(tag, "Flushing ${toSend.size} BLE advertisements")
        broadcast(Api.BluetoothLERawAdvertisementsResponse.newBuilder()
            .addAllAdvertisements(toSend)
            .build())
    }

    override fun onClientDisconnected() {
        subscribed = false
        stopScanning()
    }

    override fun stop() {
        subscribed = false
        stopScanning()
    }

    /**
     * Trim raw scan record bytes to only include actual AD structures.
     * Android's ScanRecord.getBytes() returns a fixed 62-byte buffer
     * padded with zeros. ESPHome expects only the real AD data.
     */
    private fun trimAdData(raw: ByteArray): ByteArray {
        var pos = 0
        while (pos < raw.size) {
            val length = raw[pos].toInt() and 0xFF
            if (length == 0) break
            pos += 1 + length
        }
        return if (pos > 0 && pos <= raw.size) raw.copyOfRange(0, pos) else ByteArray(0)
    }

    companion object {
        const val FEATURE_PASSIVE_SCAN = 1
        const val FEATURE_RAW_ADVERTISEMENTS = 32

        fun macToUint64(mac: String): Long? {
            return try {
                java.lang.Long.parseUnsignedLong(mac.replace(":", "").replace("-", ""), 16)
            } catch (_: Exception) {
                null
            }
        }
    }
}
