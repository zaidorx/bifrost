package com.kai.esphome.data

import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import java.net.HttpURLConnection
import java.net.URL

/**
 * Simple HA REST API client for fetching entity lists.
 */
object HaApiClient {

    private const val TAG = "HaApiClient"

    /**
     * Fetch all entity IDs from HA that match the given domain prefix.
     * e.g. domain="switch" returns ["switch.living_room", "switch.bedroom", ...]
     */
    suspend fun fetchEntities(haUrl: String, token: String, domain: String = ""): List<String> {
        if (haUrl.isEmpty() || token.isEmpty()) return emptyList()

        return withContext(Dispatchers.IO) {
            try {
                val url = URL("${haUrl.trimEnd('/')}/api/states")
                val conn = url.openConnection() as HttpURLConnection
                conn.requestMethod = "GET"
                conn.setRequestProperty("Authorization", "Bearer $token")
                conn.setRequestProperty("Content-Type", "application/json")
                conn.connectTimeout = 5000
                conn.readTimeout = 5000

                if (conn.responseCode != 200) {
                    Log.w(TAG, "HA API returned ${conn.responseCode}")
                    return@withContext emptyList()
                }

                val body = conn.inputStream.bufferedReader().readText()
                val arr = JSONArray(body)
                val entities = mutableListOf<String>()

                for (i in 0 until arr.length()) {
                    val entityId = arr.getJSONObject(i).getString("entity_id")
                    if (domain.isEmpty() || entityId.startsWith("$domain.")) {
                        entities.add(entityId)
                    }
                }

                entities.sorted()
            } catch (e: Exception) {
                Log.e(TAG, "Failed to fetch entities: ${e.message}")
                emptyList()
            }
        }
    }
}
