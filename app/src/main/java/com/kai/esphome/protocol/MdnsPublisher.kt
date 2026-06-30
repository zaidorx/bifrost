package com.kai.esphome.protocol

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.util.Log

/**
 * Publishes mDNS services via NSD for network discovery.
 * Supports multiple concurrent service registrations (ESPHome + SendSpin).
 */
class MdnsPublisher(context: Context) {

    private val tag = "MdnsPublisher"
    private val nsdManager = context.getSystemService(Context.NSD_SERVICE) as NsdManager
    private val listeners = mutableMapOf<String, NsdManager.RegistrationListener>()

    fun register(deviceName: String, port: Int, macAddress: String) {
        registerService(
            key = "esphome",
            serviceInfo = NsdServiceInfo().apply {
                serviceName = deviceName
                serviceType = "_esphomelib._tcp"
                setPort(port)
                setAttribute("version", "2025.9.0")
                setAttribute("mac", macAddress)
                setAttribute("board", "android")
                setAttribute("platform", "ANDROID")
                setAttribute("network", "wifi")
            }
        )
    }

    /**
     * Register the SendSpin client service for Music Assistant discovery.
     * MA discovers clients via _sendspin._tcp.local. mDNS.
     */
    fun registerSendspin(deviceName: String, port: Int) {
        registerService(
            key = "sendspin",
            serviceInfo = NsdServiceInfo().apply {
                serviceName = deviceName
                serviceType = "_sendspin._tcp"
                setPort(port)
                setAttribute("name", deviceName)
                setAttribute("path", "/sendspin")
            }
        )
    }

    private fun registerService(key: String, serviceInfo: NsdServiceInfo) {
        // Unregister existing service with same key
        unregisterByKey(key)

        val listener = object : NsdManager.RegistrationListener {
            override fun onServiceRegistered(info: NsdServiceInfo) {
                Log.i(tag, "mDNS registered [$key]: ${info.serviceName} (${serviceInfo.serviceType})")
            }
            override fun onRegistrationFailed(info: NsdServiceInfo, errorCode: Int) {
                Log.e(tag, "mDNS registration failed [$key]: $errorCode")
            }
            override fun onServiceUnregistered(info: NsdServiceInfo) {
                Log.i(tag, "mDNS unregistered [$key]: ${info.serviceName}")
            }
            override fun onUnregistrationFailed(info: NsdServiceInfo, errorCode: Int) {
                Log.e(tag, "mDNS unregistration failed [$key]: $errorCode")
            }
        }

        listeners[key] = listener
        nsdManager.registerService(serviceInfo, NsdManager.PROTOCOL_DNS_SD, listener)
    }

    private fun unregisterByKey(key: String) {
        listeners.remove(key)?.let {
            try {
                nsdManager.unregisterService(it)
            } catch (e: Exception) {
                Log.w(tag, "mDNS unregister error [$key]: ${e.message}")
            }
        }
    }

    fun unregister() {
        listeners.keys.toList().forEach { unregisterByKey(it) }
    }
}
