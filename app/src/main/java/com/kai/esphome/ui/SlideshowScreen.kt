package com.kai.esphome.ui

import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kai.esphome.data.ImmichClient
import kotlinx.coroutines.delay
import java.util.Calendar
import android.graphics.Bitmap

/**
 * A single slide = one photo, or two same-orientation photos shown together.
 * [captions] is parallel to [photos] (caption i belongs to photo i) so a pair
 * labels each photo with its OWN date/location.
 */
private data class Slide(
    val photos: List<Bitmap>,
    val captions: List<String?> = emptyList(),
    val banner: String? = null,   // e.g. "✨ 3 years ago today" for memories
)

/** A per-photo Ken-Burns move: a focal point and a zoom direction. */
private data class KenBurns(val origin: TransformOrigin, val zoomIn: Boolean)

/**
 * Full-screen Immich photo slideshow used as an idle screen saver.
 *
 * Self-contained like DreamClockScreen: it fetches the album's image IDs once,
 * shuffles them, then advances every [intervalSec], crossfading between slides
 * with a slow Ken-Burns zoom. The next slide is prefetched while the current
 * one is shown so transitions don't stall on the network.
 *
 * Sizing is Nest-style: every photo renders whole via ContentScale.Fit (nothing
 * cropped) and the leftover bars are filled with a blurred copy of the same
 * photo. When the screen is landscape and two consecutive photos are BOTH
 * portrait, they're paired side-by-side to fill the width instead of stranding a
 * lone portrait between two wide blurred bars (and the symmetric case — two
 * landscapes stacked — on a portrait-mounted panel).
 *
 * Tap anywhere to dismiss. If the album is empty or Immich is unreachable, the
 * screen shows a calm clock-on-black and self-heals when reachable.
 */
@Composable
fun SlideshowScreen(
    baseUrl: String,
    apiKey: String,
    albumId: String,
    intervalSec: Int,
    weatherText: String,
    onDismiss: () -> Unit,
) {
    val configuration = LocalConfiguration.current
    val landscape = configuration.screenWidthDp >= configuration.screenHeightDp

    // Re-key on `landscape` so flipping the panel rebuilds slides with the right
    // pairing layout. `intervalSec` is read live via rememberUpdatedState so HA
    // interval changes take effect without restarting the fetch.
    val intervalState = rememberUpdatedState(intervalSec)

    // Slide history + cursor so touch controls can step back/forward and pause.
    // The producer keeps one slide ahead of [index] and trims old ones to bound
    // memory (each slide holds 1-2 full bitmaps). `current` is whatever index points at.
    val slides = remember(albumId, baseUrl, landscape) { mutableStateListOf<Slide>() }
    var index by remember(albumId, baseUrl, landscape) { mutableIntStateOf(0) }
    var paused by remember(albumId, baseUrl, landscape) { mutableStateOf(false) }
    val current = slides.getOrNull(index)

    fun goNext() { if (index < slides.size - 1) index++ }
    fun goPrev() { if (index > 0) index-- }


    // Producer: keep a rolling buffer of randomly-drawn IDs (server-side shuffle
    // across the WHOLE album), refilling as it drains so a session keeps wandering
    // into different corners of a 27k album instead of looping one 500-photo
    // snapshot. A bounded LRU suppresses near-term repeats. Slides consume 1 or 2
    // IDs (orientation pairing), so we pull from the buffer rather than index.
    LaunchedEffect(albumId, baseUrl, apiKey, landscape) {
        if (baseUrl.isBlank() || apiKey.isBlank() || albumId.isBlank()) return@LaunchedEffect

        val buffer = ArrayDeque<String>()
        val recent = LinkedHashSet<String>()   // insertion-ordered → cheap LRU
        val recentMax = 600
        fun remember(id: String) {
            recent.add(id)
            while (recent.size > recentMax) recent.remove(recent.iterator().next())
        }

        // Top up the buffer with fresh, non-recent IDs. Falls back to the
        // paginated album fetch if random ever yields nothing (older Immich or a
        // rejected albumIds filter) so the slideshow never goes dark.
        suspend fun refill() {
            var batch = ImmichClient.fetchRandomImageIds(baseUrl, apiKey, albumId, 100)
            if (batch.isEmpty()) batch = ImmichClient.fetchAlbumImageIds(baseUrl, apiKey, albumId).shuffled()
            val fresh = batch.filter { it !in recent }
            // Album smaller than the LRU window → allow repeats rather than stall.
            buffer.addAll(if (fresh.isEmpty() && batch.isNotEmpty()) batch else fresh)
        }
        // Internet fallback when Immich can't serve (e.g. k8s rebooting): a free
        // Picsum photo so the frame shows images instead of going black. Random
        // seed per fetch so the images vary across outages/restarts (a counter
        // would replay the same sequence from 0 every time the fallback starts).
        suspend fun buildFallbackSlide(): Slide {
            val bmp = ImmichClient.fetchFallbackImage(kotlin.random.Random.nextInt(1, 1_000_000))
                ?: return Slide(emptyList())
            return Slide(listOf(bmp), listOf(null))
        }

        // "On this day" memories: every N slides, slip in a photo from today's
        // date in a past year (fetched lazily once, then cycled). Labeled with a
        // banner. Empty list (not null) once fetched means today has none.
        var memories: List<ImmichClient.Memory>? = null
        var memIdx = 0
        var slideCount = 0

        // Family spotlight (face-based): every N slides (offset from memories),
        // show a photo of a recognized person with a "👤 Name" banner.
        // Person IDs resolved once from Immich's face data. Populate with the
        // names you want spotlighted (must match Immich's named people); empty
        // disables the spotlight feature.
        val familyNames = emptyList<String>()
        var family: List<Pair<String, String>>? = null  // (name, personId)
        suspend fun buildSpotlightSlide(): Slide? {
            if (family == null) family = ImmichClient.fetchPersonIds(baseUrl, apiKey, familyNames)
            val fam = family ?: return null
            if (fam.isEmpty()) return null
            val (name, pid) = fam.random()
            val id = ImmichClient.fetchRandomImageIds(baseUrl, apiKey, albumId, 8, personId = pid)
                .firstOrNull { it !in recent } ?: return null
            remember(id)
            val bmp = ImmichClient.fetchImage(baseUrl, apiKey, id) ?: return null
            val caption = ImmichClient.fetchAssetInfo(baseUrl, apiKey, id).caption
            return Slide(listOf(bmp), listOf(caption), "👤 $name")
        }

        // Ambient modes (free public sources): a Met public-domain artwork, and a
        // NASA EPIC Earth-from-space photo. Each carries its own banner.
        suspend fun buildArtSlide(): Slide? {
            val (bmp, banner) = ImmichClient.fetchArtImage() ?: return null
            return Slide(listOf(bmp), listOf(null), banner)
        }
        suspend fun buildEarthSlide(): Slide? {
            val (bmp, banner) = ImmichClient.fetchEarthImage() ?: return null
            return Slide(listOf(bmp), listOf(null), banner)
        }
        suspend fun buildSpaceSlide(): Slide? {
            val (bmp, banner) = ImmichClient.fetchSpaceImage() ?: return null
            return Slide(listOf(bmp), listOf(null), banner)
        }

        suspend fun buildMemorySlide(): Slide? {
            if (memories == null) {
                memories = ImmichClient.fetchOnThisDay(baseUrl, apiKey, albumId)
            }
            val pool = memories ?: return null
            if (pool.isEmpty()) return null
            val m = pool[memIdx++ % pool.size]
            val bmp = ImmichClient.fetchImage(baseUrl, apiKey, m.id) ?: return null
            val caption = ImmichClient.fetchAssetInfo(baseUrl, apiKey, m.id).caption
            val years = m.yearsAgo
            val banner = if (years == 1) "✨ 1 year ago today" else "✨ $years years ago today"
            return Slide(listOf(bmp), listOf(caption), banner)
        }

        // Special-slide rotation — the "mix and match" spice. Every `specialEvery`
        // slides, inject one non-default slide, cycling through the sources (skips
        // any that return null, e.g. no memories today or no internet).
        val specialEvery = 8
        val specialBuilders: List<suspend () -> Slide?> = listOf(
            { buildMemorySlide() },
            { buildSpotlightSlide() },
            { buildArtSlide() },
            { buildEarthSlide() },
            { buildSpaceSlide() },
        )
        var specialIdx = 0

        // Build the next slide. Prefers Immich (pairing two same-orientation
        // photos); if Immich is unreachable it backs off re-checking for 30s and
        // serves internet fallbacks, snapping back to your photos when it recovers.
        var immichDownUntil = 0L
        suspend fun buildNextSlide(): Slide {
            // Every `specialEvery` slides, inject one special from the rotation
            // (memory / family spotlight / art / Earth), trying the next sources
            // if one yields nothing. Skipped while Immich is down (fallback owns it).
            slideCount++
            if (System.currentTimeMillis() >= immichDownUntil && slideCount % specialEvery == 0) {
                repeat(specialBuilders.size) {
                    val builder = specialBuilders[specialIdx % specialBuilders.size]
                    specialIdx++
                    builder()?.let { return it }
                }
            }
            val now = System.currentTimeMillis()
            val mayTryImmich = now >= immichDownUntil
            if (mayTryImmich && buffer.size < 2) refill()
            if (buffer.isNotEmpty()) {
                immichDownUntil = 0L  // Immich is answering again
                // Pick the lead photo, skipping clearly-tiny images (icons/memes/
                // junk). Conservative 0.4 MP floor; unknown resolution passes (so
                // legitimate old scans without EXIF dimensions are never dropped).
                // The asset-info GET serves both the quality gate and the caption.
                var info0 = ImmichClient.AssetInfo(null, null)
                var b0: Bitmap? = null
                var tries = 0
                while (buffer.isNotEmpty() && tries < 3) {
                    tries++
                    val cand = buffer.removeAt(0).also { remember(it) }
                    val info = ImmichClient.fetchAssetInfo(baseUrl, apiKey, cand)
                    if (info.megapixels != null && info.megapixels < 0.4) continue
                    val bmp = ImmichClient.fetchImage(baseUrl, apiKey, cand)
                    if (bmp != null) { info0 = info; b0 = bmp; break }
                }
                if (b0 != null) {
                    val caption0 = info0.caption
                    val b0Portrait = b0.height > b0.width
                    val wantsPair = if (landscape) b0Portrait else !b0Portrait
                    if (wantsPair && buffer.isNotEmpty()) {
                        val id1 = buffer.first()
                        val b1 = ImmichClient.fetchImage(baseUrl, apiKey, id1)
                        if (b1 != null && (b1.height > b1.width) == b0Portrait) {
                            buffer.removeAt(0).also { remember(it) }
                            val caption1 = ImmichClient.fetchAssetInfo(baseUrl, apiKey, id1).caption
                            return Slide(listOf(b0, b1), listOf(caption0, caption1))
                        }
                        // Mismatch: leave id1 in the buffer to lead the next slide.
                    }
                    return Slide(listOf(b0), listOf(caption0))
                }
                // Immich image fetch failed → fall through to internet fallback.
            }
            if (mayTryImmich) immichDownUntil = now + 30_000  // just tried, got nothing
            return buildFallbackSlide()
        }

        // Prime the first slide + one ahead, then keep one slide prefetched ahead
        // of `index` as it advances. Trim old slides to a small back-buffer so
        // memory stays bounded (touch "previous" can still step back a few).
        slides.add(buildNextSlide())
        slides.add(buildNextSlide())
        snapshotFlow { index }.collect { i ->
            while (slides.size <= i + 1) slides.add(buildNextSlide())
            val back = 4
            if (i > back) {
                val drop = i - back
                repeat(drop) { slides.removeAt(0) }
                index = i - drop
            }
        }
    }

    // Auto-advance. Re-keys on `index` (so any manual tap resets the dwell) and
    // `paused` (tap-to-pause stops it). Waits for the next slide to be prefetched
    // — by polling, NOT by keying on slides.size, so a background prefetch landing
    // mid-dwell doesn't reset the timer. Then one tick → goNext; the index change
    // re-runs the effect for the following slide.
    LaunchedEffect(index, paused, intervalSec) {
        if (paused) return@LaunchedEffect
        while (slides.size <= index + 1) delay(100)
        delay(intervalState.value.coerceAtLeast(3) * 1000L)
        goNext()
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
            // Touch controls for a family photo frame. Swipe is the primary nav:
            // left = next, right = previous, down = dismiss. Tap = exit,
            // long-press = pause/resume. Tap + drag live in separate pointerInput
            // blocks so they don't fight (a moved pointer becomes a swipe, a still
            // one a tap).
            .pointerInput(Unit) {
                detectTapGestures(
                    onTap = { onDismiss() },
                    onLongPress = { paused = !paused },
                )
            }
            .pointerInput(Unit) {
                var dx = 0f
                var dy = 0f
                detectDragGestures(
                    onDragStart = { dx = 0f; dy = 0f },
                    onDragEnd = {
                        val ax = kotlin.math.abs(dx)
                        val ay = kotlin.math.abs(dy)
                        val threshold = 80f
                        when {
                            ax > ay && ax > threshold -> if (dx < 0) goNext() else goPrev()
                            dy > threshold && ay >= ax -> onDismiss()  // swipe down
                        }
                    },
                ) { change, drag -> dx += drag.x; dy += drag.y; change.consume() }
            },
        contentAlignment = Alignment.Center,
    ) {
        Crossfade(targetState = current, label = "slide") { slide ->
            val photos = slide?.photos.orEmpty()
            if (photos.isNotEmpty()) {
                val durMs = intervalState.value.coerceAtLeast(3) * 1000
                val captions = slide?.captions.orEmpty()
                Box(modifier = Modifier.fillMaxSize()) {
                    // One shared blurred backdrop so no black bars and the pair's
                    // seam sits over a single calm blur.
                    BlurredBackdrop(photos[0])
                    if (photos.size >= 2) {
                        // Each pane carries its OWN caption (bottom-centre of the
                        // pane) so a pair labels each photo correctly.
                        if (landscape) {
                            Row(modifier = Modifier.fillMaxSize()) {
                                PhotoPane(photos[0], captions.getOrNull(0), durMs, Alignment.BottomCenter, Modifier.weight(1f).fillMaxHeight())
                                PhotoPane(photos[1], captions.getOrNull(1), durMs, Alignment.BottomCenter, Modifier.weight(1f).fillMaxHeight())
                            }
                        } else {
                            Column(modifier = Modifier.fillMaxSize()) {
                                PhotoPane(photos[0], captions.getOrNull(0), durMs, Alignment.BottomCenter, Modifier.weight(1f).fillMaxWidth())
                                PhotoPane(photos[1], captions.getOrNull(1), durMs, Alignment.BottomCenter, Modifier.weight(1f).fillMaxWidth())
                            }
                        }
                    } else {
                        // Single photo: caption bottom-right (opposite the clock).
                        PhotoPane(photos[0], captions.getOrNull(0), durMs, Alignment.BottomEnd, Modifier.fillMaxSize())
                    }
                    // "On this day" banner, top-centre — only on memory slides.
                    slide?.banner?.let { b ->
                        CaptionOverlay(
                            text = b,
                            modifier = Modifier
                                .align(Alignment.TopCenter)
                                .padding(28.dp),
                        )
                    }
                }
            }
        }

        // Clock + date overlay, top-left — keeps the bottom corners free for the
        // per-photo captions (which would otherwise collide with the left pane's
        // caption in two-portrait mode).
        ClockOverlay(
            modifier = Modifier
                .align(Alignment.TopStart)
                .padding(28.dp),
        )

        // Ambient weather, top-right (persists across slides like the clock).
        // Pushed by HA from a weather.* entity (Environment Canada).
        if (weatherText.isNotBlank()) {
            CaptionOverlay(
                text = weatherText,
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(28.dp),
            )
        }

        // Paused indicator, top-centre — shown while a centre-tap holds the photo.
        if (paused) {
            CaptionOverlay(
                text = "⏸  Paused",
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(28.dp),
            )
        }
    }
}

/**
 * One photo plus its own date/location caption, anchored at [captionAlign] within
 * this pane. Used both for a full-screen single photo and for each half of a
 * portrait pair — so a pair labels each photo with its own caption.
 */
@Composable
private fun PhotoPane(
    bmp: Bitmap,
    caption: String?,
    durationMs: Int,
    captionAlign: Alignment,
    modifier: Modifier,
) {
    Box(modifier = modifier) {
        FitPhoto(bmp, durationMs, Modifier.fillMaxSize())
        if (!caption.isNullOrBlank()) {
            CaptionOverlay(
                text = caption,
                modifier = Modifier
                    .align(captionAlign)
                    .padding(20.dp),
            )
        }
    }
}

/**
 * Draws [bmp] whole (ContentScale.Fit, nothing cropped) with a varied Ken-Burns
 * move: each photo picks a random focal point and a zoom direction (in OR out),
 * so the drift changes shot to shot instead of always zooming into the centre.
 * Anchoring the zoom at a corner via transformOrigin fakes a pan without needing
 * pixel sizes. A fresh remember(bmp) restarts the sweep for every photo.
 */
@Composable
private fun FitPhoto(bmp: Bitmap, durationMs: Int, modifier: Modifier) {
    val move = remember(bmp) {
        val origins = listOf(
            TransformOrigin(0f, 0f), TransformOrigin(1f, 0f),
            TransformOrigin(0f, 1f), TransformOrigin(1f, 1f),
            TransformOrigin(0.5f, 0.5f),
        )
        KenBurns(origins.random(), kotlin.random.Random.nextBoolean())
    }
    var started by remember(bmp) { mutableStateOf(false) }
    LaunchedEffect(bmp) { started = true }
    val progress by animateFloatAsState(
        targetValue = if (started) 1f else 0f,
        animationSpec = tween(durationMillis = durationMs, easing = LinearEasing),
        label = "kenburns",
    )
    val from = if (move.zoomIn) 1.0f else 1.08f
    val to = if (move.zoomIn) 1.08f else 1.0f
    val scale = from + (to - from) * progress
    Image(
        bitmap = bmp.asImageBitmap(),
        contentDescription = null,
        contentScale = ContentScale.Fit,
        modifier = modifier.graphicsLayer(
            scaleX = scale,
            scaleY = scale,
            transformOrigin = move.origin,
        ),
    )
}

/**
 * A small date/location caption on a faint rounded scrim so it stays legible
 * over bright or busy photos. Mirrors the clock overlay's styling.
 */
@Composable
private fun CaptionOverlay(text: String, modifier: Modifier = Modifier) {
    androidx.compose.material3.Text(
        text = text,
        color = Color.White.copy(alpha = 0.92f),
        fontSize = 18.sp,
        fontWeight = FontWeight.Normal,
        modifier = modifier
            .background(
                Color.Black.copy(alpha = 0.35f),
                androidx.compose.foundation.shape.RoundedCornerShape(8.dp),
            )
            .padding(horizontal = 14.dp, vertical = 8.dp),
    )
}

/**
 * Nest-style fill: a blurred, darkened copy of [bmp] behind the sharp photo so
 * the bars are never plain black. The blur comes from upscaling a tiny ~96px
 * bitmap — soft on every device, including the API-29 Pixel XL where
 * Modifier.blur is a no-op. Modifier.blur + a dark scrim refine it on newer panels.
 */
@Composable
private fun BlurredBackdrop(bmp: Bitmap) {
    val bg = remember(bmp) { downscaleForBlur(bmp) }
    Image(
        bitmap = bg.asImageBitmap(),
        contentDescription = null,
        contentScale = ContentScale.Crop,
        modifier = Modifier
            .fillMaxSize()
            .blur(32.dp)
            // Slight over-scale hides any blur bleed at the edges.
            .graphicsLayer(scaleX = 1.1f, scaleY = 1.1f),
    )
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.40f)),
    )
}

/**
 * Shrinks [src] to a tiny bitmap whose width is ~96px (aspect preserved). Drawn
 * back at full screen size with bilinear filtering, the upscale itself produces a
 * soft blur — works on every API level, unlike Modifier.blur (API 31+). Cheap:
 * one small allocation per photo, reused via remember().
 */
private fun downscaleForBlur(src: Bitmap): Bitmap {
    val targetW = 96
    val h = (src.height.toFloat() / src.width.toFloat() * targetW).toInt().coerceAtLeast(1)
    return Bitmap.createScaledBitmap(src, targetW, h, true)
}

@Composable
private fun ClockOverlay(modifier: Modifier = Modifier) {
    var nowMs by remember { mutableStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) {
        while (true) {
            nowMs = System.currentTimeMillis()
            delay(10_000)
        }
    }
    val cal = remember(nowMs) { Calendar.getInstance() }
    val h24 = cal.get(Calendar.HOUR_OF_DAY)
    val h12 = if (h24 % 12 == 0) 12 else h24 % 12
    val min = cal.get(Calendar.MINUTE)
    val ampm = if (h24 < 12) "AM" else "PM"
    val days = arrayOf("Sunday", "Monday", "Tuesday", "Wednesday", "Thursday", "Friday", "Saturday")
    val months = arrayOf("Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec")
    val dow = days[cal.get(Calendar.DAY_OF_WEEK) - 1]
    val dateStr = "$dow, ${months[cal.get(Calendar.MONTH)]} ${cal.get(Calendar.DAY_OF_MONTH)}"

    androidx.compose.foundation.layout.Column(modifier = modifier) {
        // A faint shadow box behind the text for legibility over bright photos.
        androidx.compose.material3.Text(
            text = "%d:%02d %s".format(h12, min, ampm),
            color = Color.White,
            fontSize = 56.sp,
            fontWeight = FontWeight.Light,
        )
        androidx.compose.material3.Text(
            text = dateStr,
            color = Color.White.copy(alpha = 0.85f),
            fontSize = 20.sp,
            fontWeight = FontWeight.Normal,
        )
    }
}
