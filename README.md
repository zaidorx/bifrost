# Bifrost

An Android voice satellite and wall-display companion that joins Home Assistant
as a **native ESPHome device**. Install it on a tablet, phone, or Android TV and
it shows up in Home Assistant exactly like an ESP32 — discovered over mDNS,
speaking the ESPHome native API — except it brings a screen, a camera, a mic,
and a GPU along with it.

Bifrost is part of *The Northern Ravens* project family and is built to pair
with the companion [`voice-pipeline`](../voice-pipeline) and an assistant called
**Muninn**, but it works as a standalone ESPHome/Home Assistant satellite on its
own.

MIT licensed.

## What it does

Bifrost runs a foreground service that opens an ESPHome native API server and
advertises itself over mDNS. Home Assistant adds it as an ESPHome integration,
and every capability below surfaces as standard HA entities (switches, selects,
numbers, sensors, media player, camera) that you control from dashboards and
automations.

Capabilities (each independent, see **Safe by default** below):

- **Voice satellite** — on-device Silero VAD, an ambient streaming pipeline,
  optional Wyoming wake-word, a wake chime, mic-mute, room/area awareness, and a
  voice-assistant overlay. Captured speech is forwarded to your voice hub.
- **Display surface** — kiosk/launcher mode, a webview dashboard, a dream clock,
  an Immich photo slideshow, brightness control, motion-aware auto-dim, and an
  idle watcher.
- **Native music visualizer** — a fullscreen, audio-reactive Compose Canvas
  driven by the PCM the device is already decoding (FFT → log-spaced bands). Many
  built-in styles; see [`docs/visualizer-effects.md`](docs/visualizer-effects.md).
- **Music playback + light sync** — a media player entity, a "sendspin" audio
  bridge, and music-reactive light sync to WLED matrices and WiZ bulbs.
- **Camera** — expose the device camera to HA over MJPEG / RTSP / WebRTC (WHEP),
  with selectable resolution and rotation.
- **BLE proxy** — relay Bluetooth Low Energy advertisements to HA (with
  Companion Device Manager background scanning on supported devices).
- **Sensors** — battery, charging control (charge-min/max with a charger switch
  entity), and other device sensors as HA sensors.
- **Self-update** — optional LAN-served APK auto-update for sideloaded fleets.

## Safe by default

This is the central design rule, and it matters for a public build: **every
capability that touches hardware or the network defaults OFF or empty.** A fresh
install is quiet — no Bluetooth scanning, no camera, no mic, no sensors, no media
player, no wake-word loop, no self-updater, no light sync, and no Home Assistant
connection — until you explicitly opt in.

Configuration is entirely **runtime**, not baked into the build:

- The in-app **Settings** screen writes config to an encrypted on-device store
  (`ConfigStore` over Jetpack DataStore; secrets like tokens and API keys go in
  `TokenStore`). See [`DeviceConfig`](app/src/main/java/com/kai/esphome/data/DeviceConfig.kt)
  for the full field list and per-field defaults.
- Once connected, most toggles and settings are also exposed as ESPHome entities,
  so Home Assistant can flip them and persist state across reboots/updates.

There is no compile-time endpoint injection: you ship the same APK to everyone,
and each device is configured from its own screen after install. Connection
targets — Home Assistant URL + token, the voice/Immich/light endpoints, the
optional self-update feed — all start empty and are entered per device.

## Building

Standard Gradle Android project. Requires JDK 17 and the Android SDK
(`compileSdk` / `targetSdk` 35, `minSdk` 23).

```bash
# point Gradle at your SDK, e.g. via local.properties or ANDROID_HOME
echo "sdk.dir=$ANDROID_HOME" > local.properties

./gradlew :app:assembleDebug      # build/outputs/apk/debug/app-debug.apk
./gradlew :app:assembleRelease    # minified release build
```

`local.properties` only carries the SDK path (it is git-ignored) — it holds **no
connection settings**. There is nothing secret in the build; everything
deployment-specific is configured on the device at runtime.

Install and launch on a connected device:

```bash
adb install -r app/build/outputs/apk/debug/app-debug.apk
adb shell am start -n com.kai.esphome/.MainActivity
```

### Notes for kiosk / TV installs

- `minSdk 23` keeps support broad; newer APIs are runtime-gated with
  `Build.VERSION.SDK_INT`, and the `CompanionService` component is API-gated via
  `@bool/companion_service_enabled` so it loads only on Android 12+.
- Some powerful features need a one-time per-device grant via `adb` (e.g.
  `SYSTEM_ALERT_WINDOW` for background activity launch, or `dpm set-device-owner`
  for silent self-updates on a managed kiosk). These are documented inline in
  the `AndroidManifest.xml` and the relevant feature files.
- The self-updater only installs an APK signed with the **same key** as the one
  already installed, so keep a consistent signing key across a fleet.

## Project layout

```
app/src/main/java/com/kai/esphome/
  protocol/   ESPHome native API server, framing, mDNS, message routing
  feature/    capability modules — voice, camera, sensor, ble, screen,
              sendspin, lightsync, media, visualizer, battery, update
  ui/         Compose screens (visualizer, slideshow, video, dream clock,
              voice overlay)
  data/       ConfigStore / TokenStore / DeviceConfig / HA + Immich clients
  service/    foreground services, boot receiver, companion service
  admin/      device-admin receiver (for silent self-update on owned devices)
docs/         feature handouts (e.g. adding visualizer effects)
```

The Android package namespace is `com.kai.esphome`, reflecting the app's nature
as an ESPHome device implementation.

## License

MIT.
