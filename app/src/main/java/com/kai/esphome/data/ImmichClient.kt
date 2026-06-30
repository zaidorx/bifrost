package com.kai.esphome.data

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/**
 * Minimal read-only client for a self-hosted Immich instance, used by the
 * photo slideshow screen saver. Talks to the Immich REST API with the
 * `x-api-key` header. Two operations only:
 *   - list the IMAGE asset IDs of an album
 *   - fetch a single asset as a downsampled Bitmap
 *
 * The API key is passed in per call (sourced from the encrypted TokenStore via
 * DeviceConfig) and is never logged. Cleartext HTTP to the LAN Immich is
 * permitted by network_security_config.xml (same as HA media URLs).
 *
 * The key needs the `asset.view` permission (for thumbnails) in addition to
 * search/album read — mint it with "Select All" if unsure.
 */
object ImmichClient {

    private const val TAG = "ImmichClient"
    private const val PAGE_SIZE = 250
    // Cap the working set — a slideshow doesn't need every photo of a 27k-asset
    // album, and pulling them all is wasteful on low-RAM panels. The album GET
    // endpoint inlines ALL assets (~38 MB for a big album), so we page the
    // search endpoint instead and stop at MAX_ASSETS.
    private const val MAX_ASSETS = 500
    private val JSON = "application/json; charset=utf-8".toMediaType()

    // Disk cache directory, set once from the Application so image thumbnails
    // (immutable per asset id) and JSON GETs survive to disk — faster back-nav /
    // repeats, less load on Immich, and smoother over brief network hiccups.
    @Volatile private var diskCacheDir: java.io.File? = null
    fun setCacheDir(dir: java.io.File) { diskCacheDir = dir }

    private val http: OkHttpClient by lazy {
        val builder = OkHttpClient.Builder()
            .connectTimeout(5, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
        diskCacheDir?.let { builder.cache(okhttp3.Cache(it, 200L * 1024 * 1024)) } // 200 MB
        // Immich thumbnails/JSON don't always send cache headers; rewrite the
        // response so OkHttp will store GETs on disk (POSTs like search/random
        // are never cached, so randomness stays fresh).
        builder.addNetworkInterceptor { chain ->
            chain.proceed(chain.request()).newBuilder()
                .header("Cache-Control", "public, max-age=604800") // 7 days
                .removeHeader("Pragma")
                .build()
        }
        builder.build()
    }

    /** One Immich album — its UUID and display name. */
    data class Album(val id: String, val name: String)

    /**
     * List the albums on the Immich server (GET /api/albums → array of
     * {id, albumName}). Used to populate the slideshow album dropdown. Returns
     * an empty list on any error (bad URL/key, network, non-2xx).
     */
    suspend fun fetchAlbums(
        baseUrl: String,
        apiKey: String,
    ): List<Album> = withContext(Dispatchers.IO) {
        if (baseUrl.isBlank() || apiKey.isBlank()) return@withContext emptyList()
        val endpoint = "${baseUrl.trimEnd('/')}/api/albums"
        try {
            val req = Request.Builder()
                .url(endpoint)
                .header("x-api-key", apiKey)
                .header("Accept", "application/json")
                .get()
                .build()
            http.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    Log.w(TAG, "Album list failed: HTTP ${resp.code}")
                    return@withContext emptyList()
                }
                val body = resp.body?.string() ?: return@withContext emptyList()
                val arr = JSONArray(body)
                val albums = ArrayList<Album>(arr.length())
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val id = o.optString("id", "")
                    val name = o.optString("albumName", "").ifBlank { id }
                    if (id.isNotEmpty()) albums.add(Album(id, name))
                }
                Log.i(TAG, "Fetched ${albums.size} album(s)")
                albums.sortedBy { it.name.lowercase() }
            }
        } catch (e: Exception) {
            Log.w(TAG, "Album list error: ${e.message}")
            emptyList()
        }
    }

    /**
     * Fetch the IMAGE asset IDs of an Immich album via the paginated search
     * endpoint (NOT the album GET, which inlines every asset's full metadata).
     * POST /api/search/metadata {albumIds:[id], size, page}
     *   → { assets: { items: [ {id, type}, ... ], nextPage } }
     * Pages until exhausted or MAX_ASSETS reached. Empty list on any error.
     */
    suspend fun fetchAlbumImageIds(
        baseUrl: String,
        apiKey: String,
        albumId: String,
    ): List<String> = withContext(Dispatchers.IO) {
        if (baseUrl.isBlank() || apiKey.isBlank() || albumId.isBlank()) return@withContext emptyList()
        val endpoint = "${baseUrl.trimEnd('/')}/api/search/metadata"
        val ids = ArrayList<String>()
        var page: Int? = 1
        try {
            while (page != null && ids.size < MAX_ASSETS) {
                val payload = JSONObject()
                    .put("albumIds", JSONArray().put(albumId))
                    .put("size", PAGE_SIZE)
                    .put("page", page)
                    .toString()
                val req = Request.Builder()
                    .url(endpoint)
                    .header("x-api-key", apiKey)
                    .header("Accept", "application/json")
                    .post(payload.toRequestBody(JSON))
                    .build()
                val (items, next) = http.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) {
                        Log.w(TAG, "Search failed: HTTP ${resp.code}")
                        return@withContext ids
                    }
                    val body = resp.body?.string() ?: return@withContext ids
                    val assets = JSONObject(body).optJSONObject("assets") ?: return@withContext ids
                    assets.optJSONArray("items") to assets.optString("nextPage", "").ifEmpty { null }
                }
                if (items == null) break
                for (i in 0 until items.length()) {
                    val a = items.optJSONObject(i) ?: continue
                    if (a.optString("type", "IMAGE").equals("VIDEO", ignoreCase = true)) continue
                    val id = a.optString("id", "")
                    if (id.isNotEmpty()) ids.add(id)
                }
                page = next?.toIntOrNull()
            }
            Log.i(TAG, "Album $albumId → ${ids.size} images")
            ids
        } catch (e: Exception) {
            Log.w(TAG, "Album fetch error: ${e.message}")
            ids
        }
    }

    /**
     * Fetch a RANDOM batch of IMAGE asset IDs from an album, server-side. Lets
     * Postgres shuffle across the WHOLE album (27k+) instead of paging the most
     * recent N — that's how we get true whole-album variety without enumerating
     * every asset client-side.
     * POST /api/search/random {albumIds:[id], size}
     *   → either a bare AssetResponseDto[] or { assets: { items: [...] } }
     *     (handle both — the shape has shifted across Immich versions).
     * Returns up to [size] image IDs. Empty list on any error (caller falls back).
     */
    suspend fun fetchRandomImageIds(
        baseUrl: String,
        apiKey: String,
        albumId: String,
        size: Int = 100,
        personId: String? = null,
    ): List<String> = withContext(Dispatchers.IO) {
        if (baseUrl.isBlank() || apiKey.isBlank() || albumId.isBlank()) return@withContext emptyList()
        val endpoint = "${baseUrl.trimEnd('/')}/api/search/random"
        val payload = JSONObject()
            .put("albumIds", JSONArray().put(albumId))
            .put("size", size)
            .apply { if (!personId.isNullOrBlank()) put("personIds", JSONArray().put(personId)) }
            .toString()
        try {
            val req = Request.Builder()
                .url(endpoint)
                .header("x-api-key", apiKey)
                .header("Accept", "application/json")
                .post(payload.toRequestBody(JSON))
                .build()
            http.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    Log.w(TAG, "Random search failed: HTTP ${resp.code}")
                    return@withContext emptyList()
                }
                val body = resp.body?.string()?.trimStart() ?: return@withContext emptyList()
                val items = when {
                    body.startsWith("[") -> JSONArray(body)
                    else -> JSONObject(body).optJSONObject("assets")?.optJSONArray("items")
                        ?: JSONArray()
                }
                val ids = ArrayList<String>(items.length())
                for (i in 0 until items.length()) {
                    val a = items.optJSONObject(i) ?: continue
                    if (a.optString("type", "IMAGE").equals("VIDEO", ignoreCase = true)) continue
                    val id = a.optString("id", "")
                    if (id.isNotEmpty()) ids.add(id)
                }
                Log.i(TAG, "Random batch for $albumId → ${ids.size} images")
                ids
            }
        } catch (e: Exception) {
            Log.w(TAG, "Random search error: ${e.message}")
            emptyList()
        }
    }

    /**
     * Fetch one asset as a Bitmap, downsampled so the largest edge is at most
     * [maxDim] px (keeps memory sane on low-RAM panels). Uses the "preview"
     * thumbnail (~1440px) rather than the full original — plenty for a wall
     * display and much faster.
     * GET /api/assets/{id}/thumbnail?size=preview
     */
    suspend fun fetchImage(
        baseUrl: String,
        apiKey: String,
        assetId: String,
        maxDim: Int = 1920,
    ): Bitmap? = withContext(Dispatchers.IO) {
        if (baseUrl.isBlank() || apiKey.isBlank() || assetId.isBlank()) return@withContext null
        val url = "${baseUrl.trimEnd('/')}/api/assets/$assetId/thumbnail?size=preview"
        try {
            val req = Request.Builder()
                .url(url)
                .header("x-api-key", apiKey)
                .header("Accept", "application/octet-stream")
                .get()
                .build()
            http.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    Log.w(TAG, "Image fetch failed for $assetId: HTTP ${resp.code}")
                    return@withContext null
                }
                val bytes = resp.body?.bytes() ?: return@withContext null
                decodeDownsampled(bytes, maxDim)
            }
        } catch (e: Exception) {
            Log.w(TAG, "Image fetch error for $assetId: ${e.message}")
            null
        }
    }

    /** Per-asset info: a display caption + the ORIGINAL resolution in megapixels
     *  (for the quality filter). [megapixels] is null when EXIF lacks dimensions. */
    data class AssetInfo(val caption: String?, val megapixels: Double?)

    /**
     * Fetch an asset's caption ("City, Country  •  Mon D, YYYY") plus its original
     * resolution. Date from localDateTime (always present); location from exifInfo
     * (often null for scans → date alone). One GET serves both the caption and the
     * quality filter. Returns AssetInfo(null, null) on error.
     * GET /api/assets/{id}
     */
    suspend fun fetchAssetInfo(
        baseUrl: String,
        apiKey: String,
        assetId: String,
    ): AssetInfo = withContext(Dispatchers.IO) {
        val empty = AssetInfo(null, null)
        if (baseUrl.isBlank() || apiKey.isBlank() || assetId.isBlank()) return@withContext empty
        val url = "${baseUrl.trimEnd('/')}/api/assets/$assetId"
        try {
            val req = Request.Builder()
                .url(url)
                .header("x-api-key", apiKey)
                .header("Accept", "application/json")
                .get()
                .build()
            http.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@withContext empty
                val o = JSONObject(resp.body?.string() ?: return@withContext empty)
                val exif = o.optJSONObject("exifInfo")
                val city = jsonStr(exif, "city")
                val country = jsonStr(exif, "country")
                val place = listOfNotNull(city, country).joinToString(", ").ifBlank { null }
                val iso = jsonStr(o, "localDateTime") ?: jsonStr(exif, "dateTimeOriginal") ?: ""
                val date = formatIsoDate(iso)
                val caption = listOfNotNull(place, date).joinToString("  •  ").ifBlank { null }
                val w = exif?.optInt("exifImageWidth", 0) ?: 0
                val h = exif?.optInt("exifImageHeight", 0) ?: 0
                val mp = if (w > 0 && h > 0) w.toLong() * h / 1_000_000.0 else null
                AssetInfo(caption, mp)
            }
        } catch (e: Exception) {
            empty
        }
    }

    /**
     * Null-safe string read. Android's `optString` returns the literal "null"
     * when the JSON value is `null` (not the default), which is how captions ended
     * up showing "null, null" for photos with no GPS. Treat missing/JSON-null/
     * blank/"null" all as absent.
     */
    private fun jsonStr(o: JSONObject?, key: String): String? {
        if (o == null || o.isNull(key)) return null
        val v = o.optString(key, "").trim()
        return if (v.isEmpty() || v == "null") null else v
    }

    /** "2019-11-13T..." → "Nov 13, 2019". Null if unparseable. */
    private fun formatIsoDate(iso: String): String? {
        if (iso.length < 10) return null
        return try {
            val year = iso.substring(0, 4)
            val month = iso.substring(5, 7).toInt()
            val day = iso.substring(8, 10).toInt()
            val months = arrayOf(
                "Jan", "Feb", "Mar", "Apr", "May", "Jun",
                "Jul", "Aug", "Sep", "Oct", "Nov", "Dec",
            )
            if (month in 1..12) "${months[month - 1]} $day, $year" else null
        } catch (e: Exception) {
            null
        }
    }

    /** A photo taken on today's date in a past year. */
    data class Memory(val id: String, val yearsAgo: Int)

    /**
     * Resolve recognized-person names → (name, personId), for face-based
     * spotlights. Matches case-insensitively against /api/people (named family
     * are top of the list by face count). Returns only the names that matched.
     * GET /api/people?withHidden=false&size=...
     */
    suspend fun fetchPersonIds(
        baseUrl: String,
        apiKey: String,
        names: List<String>,
    ): List<Pair<String, String>> = withContext(Dispatchers.IO) {
        if (baseUrl.isBlank() || apiKey.isBlank() || names.isEmpty()) return@withContext emptyList()
        val url = "${baseUrl.trimEnd('/')}/api/people?withHidden=false&size=1000"
        try {
            val req = Request.Builder().url(url).header("x-api-key", apiKey)
                .header("Accept", "application/json").get().build()
            http.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@withContext emptyList()
                val people = JSONObject(resp.body?.string() ?: "")
                    .optJSONArray("people") ?: return@withContext emptyList()
                // Build lowercase name → id (first/most-photographed wins).
                val byName = HashMap<String, String>()
                for (i in 0 until people.length()) {
                    val p = people.optJSONObject(i) ?: continue
                    val nm = p.optString("name", "").trim()
                    val id = p.optString("id", "")
                    if (nm.isNotEmpty() && id.isNotEmpty()) byName.putIfAbsent(nm.lowercase(), id)
                }
                names.mapNotNull { n -> byName[n.lowercase()]?.let { n to it } }
            }
        } catch (e: Exception) {
            Log.w(TAG, "People fetch error: ${e.message}")
            emptyList()
        }
    }

    /**
     * "On this day" — image asset IDs from the album taken on today's month/day
     * in past years, newest-first, with how many years ago. One metadata query
     * per past year (album-scoped, so safe — never the whole library). Empty list
     * if today has no anniversaries or on error.
     * POST /api/search/metadata {albumIds, takenAfter, takenBefore}
     */
    suspend fun fetchOnThisDay(
        baseUrl: String,
        apiKey: String,
        albumId: String,
        maxYears: Int = 20,
        cap: Int = 40,
    ): List<Memory> = withContext(Dispatchers.IO) {
        if (baseUrl.isBlank() || apiKey.isBlank() || albumId.isBlank()) return@withContext emptyList()
        val cal = java.util.Calendar.getInstance()
        val month = cal.get(java.util.Calendar.MONTH) + 1
        val day = cal.get(java.util.Calendar.DAY_OF_MONTH)
        val year = cal.get(java.util.Calendar.YEAR)
        val endpoint = "${baseUrl.trimEnd('/')}/api/search/metadata"
        val out = ArrayList<Memory>()
        val mm = "%02d".format(month)
        val dd = "%02d".format(day)
        try {
            var y = year - 1
            while (y >= year - maxYears && out.size < cap) {
                val payload = JSONObject()
                    .put("albumIds", JSONArray().put(albumId))
                    .put("takenAfter", "$y-$mm-${dd}T00:00:00.000Z")
                    .put("takenBefore", "$y-$mm-${dd}T23:59:59.999Z")
                    .put("size", 50)
                    .toString()
                val req = Request.Builder()
                    .url(endpoint)
                    .header("x-api-key", apiKey)
                    .header("Accept", "application/json")
                    .post(payload.toRequestBody(JSON))
                    .build()
                http.newCall(req).execute().use { resp ->
                    if (resp.isSuccessful) {
                        val items = JSONObject(resp.body?.string() ?: "")
                            .optJSONObject("assets")?.optJSONArray("items")
                        if (items != null) {
                            for (i in 0 until items.length()) {
                                val a = items.optJSONObject(i) ?: continue
                                if (a.optString("type", "IMAGE").equals("VIDEO", true)) continue
                                val id = a.optString("id", "")
                                if (id.isNotEmpty()) out.add(Memory(id, year - y))
                            }
                        }
                    }
                }
                y--
            }
            Log.i(TAG, "On this day ($mm-$dd) → ${out.size} memories")
            out
        } catch (e: Exception) {
            Log.w(TAG, "On-this-day error: ${e.message}")
            out
        }
    }

    /** Generic image fetch from a public URL (no x-api-key), downsampled. A
     *  browser-ish UA avoids bot blocks on some hosts. */
    private suspend fun fetchUrlImage(url: String, maxDim: Int = 1920): Bitmap? = withContext(Dispatchers.IO) {
        try {
            val req = Request.Builder()
                .url(url)
                .header("User-Agent", "Mozilla/5.0 (compatible; kai-photoframe)")
                .get()
                .build()
            http.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@withContext null
                val bytes = resp.body?.bytes() ?: return@withContext null
                decodeDownsampled(bytes, maxDim)
            }
        } catch (e: Exception) {
            Log.w(TAG, "URL image error (${url.take(40)}): ${e.message}")
            null
        }
    }

    /**
     * Fallback image from the public internet (Lorem Picsum — free, no API key)
     * for when Immich is unreachable, e.g. the k8s cluster rebooting. [seed]
     * varies the photo. Null if the device has no internet (frame stays
     * clock-on-black).
     */
    suspend fun fetchFallbackImage(seed: Int, maxDim: Int = 1920): Bitmap? =
        fetchUrlImage("https://picsum.photos/seed/kai$seed/1920/1080", maxDim)

    // Cached source lists (fetched once) for the ambient art/earth/space modes.
    @Volatile private var metIds: List<Int>? = null
    @Volatile private var epicList: List<Pair<String, String>>? = null
    @Volatile private var hubbleIds: List<Pair<String, String>>? = null
    @Volatile private var webbIds: List<Pair<String, String>>? = null

    /**
     * A public-domain artwork from The Met (free, no key): Bitmap + a
     * "🎨 Title — Artist" banner. Caches the painting objectID list, then tries a
     * few random objects until one is public-domain with an image. Null on failure.
     */
    suspend fun fetchArtImage(): Pair<Bitmap, String>? = withContext(Dispatchers.IO) {
        try {
            var ids = metIds
            if (ids == null) {
                val req = Request.Builder()
                    .url("https://collectionapi.metmuseum.org/public/collection/v1/search?hasImages=true&medium=Paintings&q=painting")
                    .get().build()
                http.newCall(req).execute().use { r ->
                    if (!r.isSuccessful) return@withContext null
                    val arr = JSONObject(r.body?.string() ?: return@withContext null)
                        .optJSONArray("objectIDs") ?: return@withContext null
                    val l = ArrayList<Int>(arr.length())
                    for (i in 0 until arr.length()) l.add(arr.optInt(i))
                    ids = l; metIds = l
                }
            }
            val pool = ids ?: return@withContext null
            if (pool.isEmpty()) return@withContext null
            repeat(5) {
                val oid = pool.random()
                val req = Request.Builder()
                    .url("https://collectionapi.metmuseum.org/public/collection/v1/objects/$oid")
                    .get().build()
                http.newCall(req).execute().use { r ->
                    if (r.isSuccessful) {
                        val o = JSONObject(r.body?.string() ?: "{}")
                        val img = o.optString("primaryImageSmall", "")
                        if (o.optBoolean("isPublicDomain") && img.isNotBlank()) {
                            val bmp = fetchUrlImage(img)
                            if (bmp != null) {
                                val title = o.optString("title", "").ifBlank { "Artwork" }
                                val artist = o.optString("artistDisplayName", "")
                                val banner = if (artist.isNotBlank()) "🎨 $title — $artist" else "🎨 $title"
                                return@withContext bmp to banner
                            }
                        }
                    }
                }
            }
            null
        } catch (e: Exception) {
            Log.w(TAG, "Art fetch error: ${e.message}")
            null
        }
    }

    /**
     * A recent Earth-from-space photo from NASA EPIC (free, no key): Bitmap + a
     * "🌍 Earth from space" banner. Caches the day's image list. Null on failure.
     */
    suspend fun fetchEarthImage(): Pair<Bitmap, String>? = withContext(Dispatchers.IO) {
        try {
            var list = epicList
            if (list == null) {
                val req = Request.Builder().url("https://epic.gsfc.nasa.gov/api/natural").get().build()
                http.newCall(req).execute().use { r ->
                    if (!r.isSuccessful) return@withContext null
                    val arr = JSONArray(r.body?.string() ?: return@withContext null)
                    val l = ArrayList<Pair<String, String>>(arr.length())
                    for (i in 0 until arr.length()) {
                        val e = arr.optJSONObject(i) ?: continue
                        val img = e.optString("image", "")
                        val date = e.optString("date", "")  // "2026-06-05 00:27:13"
                        if (img.isNotBlank() && date.length >= 10) {
                            l.add(img to date.substring(0, 10).replace("-", "/"))
                        }
                    }
                    list = l; epicList = l
                }
            }
            val pool = list ?: return@withContext null
            if (pool.isEmpty()) return@withContext null
            val (img, datePath) = pool.random()
            val bmp = fetchUrlImage("https://epic.gsfc.nasa.gov/archive/natural/$datePath/jpg/$img.jpg")
                ?: return@withContext null
            bmp to "🌍 Earth from space"
        } catch (e: Exception) {
            Log.w(TAG, "Earth fetch error: ${e.message}")
            null
        }
    }

    /**
     * A deep-space photo from the Hubble or James Webb Space Telescope (NASA
     * Image Library — free, no key): Bitmap + a "🔭 Title (Hubble|Webb)" banner.
     * Caches each telescope's search result list, then fetches a random item's
     * asset manifest and picks a sensibly-sized rendition. Null on failure.
     */
    suspend fun fetchSpaceImage(): Pair<Bitmap, String>? = withContext(Dispatchers.IO) {
        try {
            // Alternate telescopes per call for variety.
            val webb = (0..1).random() == 0
            var pool = if (webb) webbIds else hubbleIds
            if (pool == null) {
                val q = if (webb) "James Webb Space Telescope" else "Hubble Space Telescope"
                pool = nasaSearch(q)
                if (webb) webbIds = pool else hubbleIds = pool
            }
            val list = pool ?: return@withContext null
            if (list.isEmpty()) return@withContext null
            repeat(5) {
                val (id, title) = list.random()
                val url = nasaAssetUrl(id) ?: return@repeat
                val bmp = fetchUrlImage(url)
                if (bmp != null) {
                    val src = if (webb) "Webb" else "Hubble"
                    val t = title.ifBlank { "Deep space" }
                    return@withContext bmp to "🔭 $t ($src)"
                }
            }
            null
        } catch (e: Exception) {
            Log.w(TAG, "Space fetch error: ${e.message}")
            null
        }
    }

    /** Search the NASA Image Library → list of (nasa_id, title) for images. */
    private fun nasaSearch(query: String): List<Pair<String, String>>? {
        val req = Request.Builder()
            .url("https://images-api.nasa.gov/search?media_type=image&q=" +
                java.net.URLEncoder.encode(query, "UTF-8"))
            .get().build()
        http.newCall(req).execute().use { r ->
            if (!r.isSuccessful) return null
            val items = JSONObject(r.body?.string() ?: return null)
                .optJSONObject("collection")?.optJSONArray("items") ?: return null
            val l = ArrayList<Pair<String, String>>(items.length())
            for (i in 0 until items.length()) {
                val it = items.optJSONObject(i) ?: continue
                val d = it.optJSONArray("data")?.optJSONObject(0) ?: continue
                val id = d.optString("nasa_id", "")
                if (id.isNotBlank()) l.add(id to d.optString("title", ""))
            }
            return l
        }
    }

    /** Resolve a nasa_id to a usable image URL (prefer large/medium, avoid the
     *  huge ~orig and the tiny ~thumb). */
    private fun nasaAssetUrl(nasaId: String): String? {
        val req = Request.Builder()
            .url("https://images-api.nasa.gov/asset/" +
                java.net.URLEncoder.encode(nasaId, "UTF-8"))
            .get().build()
        http.newCall(req).execute().use { r ->
            if (!r.isSuccessful) return null
            val items = JSONObject(r.body?.string() ?: return null)
                .optJSONObject("collection")?.optJSONArray("items") ?: return null
            val urls = ArrayList<String>(items.length())
            for (i in 0 until items.length()) {
                val h = items.optJSONObject(i)?.optString("href", "") ?: ""
                if (h.endsWith(".jpg", true) || h.endsWith(".png", true)) urls.add(h)
            }
            return urls.firstOrNull { it.contains("~large") }
                ?: urls.firstOrNull { it.contains("~medium") }
                ?: urls.firstOrNull { it.contains("~small") }
                ?: urls.firstOrNull { !it.contains("~thumb") }
                ?: urls.firstOrNull()
        }
    }

    /** Decode JPEG/PNG bytes with inSampleSize chosen so neither edge exceeds maxDim. */
    private fun decodeDownsampled(bytes: ByteArray, maxDim: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        var sample = 1
        var w = bounds.outWidth
        var h = bounds.outHeight
        while (w / 2 >= maxDim || h / 2 >= maxDim) {
            sample *= 2
            w /= 2
            h /= 2
        }
        val opts = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.RGB_565 // halves memory; fine for photos
        }
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
    }
}
