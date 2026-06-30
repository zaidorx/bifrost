# Adding visualizer effects — handout

How to add a new style to the native music visualizer. Self-contained: a fresh
session should be able to follow this without prior context.

## What the visualizer is

A fullscreen, audio-reactive screen mode on the esphome-android kiosks. It is
**100% native** (Compose Canvas) — no webview, no third-party client. It reacts
to the PCM this node is already decoding for its own speaker, so it's in perfect
per-room sync with the music. (It replaced an earlier VoltViz-in-a-webview
experiment, which was deleted.)

Turned on/off and styled from Home Assistant:
- `switch.<device>_visualizer` — on/off
- `select.<device>_visualizer_style` — pick a style (dropdown)

## The three files

| File | Role |
|------|------|
| `feature/sendspin/AudioSpectrum.kt` | The DSP engine. PCM → mono ring buffer → Hann window → radix-2 FFT → log-spaced bands → dB normalize → attack/decay smoothing. **You rarely touch this.** |
| `ui/VisualizerScreen.kt` | The rendering. A Compose `Canvas` that pulls bands once per frame and draws them. **This is where new effects go.** |
| `feature/screen/VisualizerEntity.kt` | The HA entities (switch + style select). You add the style's name to the dropdown list here. |

Data flow:
```
AudioRenderer.renderLoop  (feature/sendspin/AudioRenderer.kt, ~line 662)
  → track.write(pcm)                         // the bytes going to the speaker
  → AudioSpectrum.feed(pcm, ch, bits, sr, latencyFrames)
AudioSpectrum  (ring buffer + FFT, latency-aligned to what's audible NOW)
  ← VisualizerScreen calls AudioSpectrum.snapshot(72) every frame
VisualizerScreen  (draws the bands)
```

## Add a new style in 2 steps

### 1. Register the name (dropdown)

In `VisualizerEntity.kt`, add your style id to `STYLES` (this is the HA dropdown,
in order):

```kotlin
val STYLES = listOf("bars", "mirror", "radial", "blocks", "peak", "wave", "dots", "yourstyle")
```

That's the only change here. The switch/select entities, proto, and HA wiring
are already done — a new list entry just shows up in the dropdown.

### 2. Draw it

In `VisualizerScreen.kt`, add a branch to the `when (style.lowercase())` and a
`DrawScope` function:

```kotlin
when (style.lowercase()) {
    ...
    "yourstyle" -> drawYourStyle(bands, n)
    else -> drawBars(bands, n)
}

private fun DrawScope.drawYourStyle(bands: FloatArray, n: Int) {
    // size.width / size.height are the screen px.
    // bands[i] is 0f..1f. barColor(i, n, level) gives the gradient color.
    for (i in 0 until n) {
        val v = bands[i]
        // ...draw something proportional to v...
    }
}
```

Build, deploy, pick it in the HA dropdown. Done. **No entity or proto changes.**

## The data you're given

`bands: FloatArray` (size **72**), refreshed every frame:
- Each value is **0f..1f** — a smoothed, dB-normalized magnitude.
- Index 0 = low frequency (~40 Hz), index 71 = high (~16 kHz), **log-spaced**.
- Already smoothed: jumps up instantly, eases down (so bars don't flicker).
- During silence all values decay toward 0.

If you need a value that persists across frames (e.g. a falling peak cap, a
particle's position, a rotation angle), keep it in a `remember { }` in
`VisualizerScreen` and update it in the frame loop next to `peaks` — see the
`peak` style for the pattern:

```kotlin
val peaks = remember { FloatArray(bandCount) }
LaunchedEffect(Unit) {
    while (true) {
        withFrameNanos { }
        val b = AudioSpectrum.snapshot(bandCount)
        for (i in peaks.indices) peaks[i] = maxOf(b[i], peaks[i] - PEAK_FALL)  // your state update
        bands = b.copyOf()
    }
}
```

### Drawing toolkit (Compose `DrawScope`)

- `drawLine(color, start: Offset, end: Offset, strokeWidth, cap = StrokeCap.Round)`
- `drawRect(color, topLeft: Offset, size: Size)`
- `drawCircle(color, radius, center: Offset)`
- `drawPath(path: Path, brush | color, style = Fill | Stroke(width))` — build a `Path` with `moveTo/lineTo/close` (see `drawWave`)
- `drawArc(...)`, `drawOval(...)`, `rotate(deg) { ... }`, `translate(x,y) { ... }`
- `size.width`, `size.height` = canvas px. `size.center`.

### Color helper

```kotlin
barColor(i, n, level)   // cyan→magenta→red sweep across the spectrum, brightens with level
```
Or roll your own with `Color.hsv(hue, sat, value)` / `Color(0xFFRRGGBB)`. For
gradient fills use `Brush.horizontalGradient(listOf(...))` / `verticalGradient`.

## If an effect needs raw waveform (oscilloscope)

`bands` is frequency-domain only. For a time-domain scope you need the raw
samples. `AudioSpectrum` already keeps the latency-aligned `window` internally —
add a public accessor and call it from the screen:

```kotlin
// in AudioSpectrum (consumer-thread-only, like snapshot)
fun waveform(out: FloatArray) { /* copy the most recent aligned mono window into out */ }
```
Then draw `out[i]` as a centered line. (Not built yet — note for whoever does the
first scope-style effect.)

## If an effect needs a new HA control (sensitivity, color, speed…)

Follow the existing pattern in `VisualizerEntity.kt`:
1. Add an entity in `getEntities()` (a `Number` for a slider, a `Select` for a
   list, a `Switch` for a toggle) with a fresh **key** — current visualizer keys
   are **530 (switch), 531 (style select)**; the key-allocation map is the comment
   block in `EspHomeService.setupServer` (use a free number, e.g. 532+).
2. Mirror it in `getStates()` and `handleMessage()`.
3. Expose a `StateFlow` in the companion (like `style`).
4. Collect it in `MainActivity` (`val x by VisualizerEntity.x.collectAsState()`)
   and pass it into `VisualizerScreen(...)`.

## Build / deploy / test recipe

```bash
cd ~/bin/kai/apps/android/esphome-android
# bump versionCode + versionName in app/build.gradle.kts (self-updater compares versionCode)
ANDROID_HOME=~/Android/Sdk JAVA_HOME=/usr/lib/jvm/java-21-openjdk-amd64 ./gradlew :app:assembleDebug
ADB=~/Android/Sdk/platform-tools/adb
$ADB -s tv-device:5555 install -r app/build/outputs/apk/debug/app-debug.apk   # .114 = movies-room Google TV Streamer
$ADB -s tv-device:5555 shell am start -n com.kai.esphome/.MainActivity
```
Builds ship via the **debug** keystore (same key as the fleet, so in-place updates
work) — see `reference-esphome-android-self-update` for publishing to the whole
fleet via `.29:8200/latest.json`.

Toggle + style + screenshot to verify (needs an HA token; the LAN one is in
`~/bin/kai/.env` as `HA_TOKEN`):
```bash
HA=http://homeassistant:8123 ; T="Bearer $HA_TOKEN"
curl -s -X POST -H "Authorization: $T" -H 'Content-Type: application/json' \
  -d '{"entity_id":"switch.android_google_tv_streamer_visualizer"}' $HA/api/services/switch/turn_on
curl -s -X POST -H "Authorization: $T" -H 'Content-Type: application/json' \
  -d '{"entity_id":"select.android_google_tv_streamer_visualizer_style","option":"yourstyle"}' \
  $HA/api/services/select/select_option
$ADB -s tv-device:5555 exec-out screencap -p > /tmp/viz.png
```

### Gotchas (learned the hard way)
- **After every `install -r`, the app restarts and Music Assistant takes ~40–60 s
  to re-dial the node.** Screenshots in that window are a legit black/flat frame
  (the all-bars-at-zero frame is consistently ~27 KB), NOT a bug. Confirm audio is
  actually flowing first: `adb … logcat -d | grep -c "Splice#"` should be climbing,
  and `grep -c "StreamOut::write"` > 0.
- **Segmented styles (`blocks`) go fully black in quiet passages** — they need a
  band above the first segment threshold to light up. That's expected, not a bug.
- **Don't trust a single screenshot for "is it reacting?"** — capture a few 0.4 s
  apart; varied file sizes = animating, identical sizes = static/silent.
- The render loop runs the FFT on the main-thread frame callback (60 fps). It's
  cheap at FFT_SIZE 2048, but if you add a very heavy per-frame effect, watch for
  jank on the weaker TV CPUs.

## Effect backlog (ideas for the new session)

Each is just a new `drawX(bands, n)` unless noted:
- **particles / starfield** — spawn dots on bass hits (`bands[0..4]` high), drift
  them up/out; needs a remembered particle list.
- **spectrogram / waterfall** — scroll a history of spectra downward; needs a
  remembered 2D ring of past `bands`.
- **ring pulse** — a circle whose radius tracks overall loudness (avg of bands)
  with band spikes around the rim.
- **oscilloscope** — needs the raw `waveform()` accessor above.
- **mirror-radial / kaleidoscope** — `rotate()` the radial bars in N symmetric copies.
- **theme variants** — same shapes, different `barColor` palettes (mono, fire,
  ice) selectable via a future "Visualizer Theme" select entity.
