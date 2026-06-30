package com.kai.esphome

import android.Manifest
import android.annotation.SuppressLint
import android.app.KeyguardManager
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.view.MotionEvent
import android.view.View
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.annotation.RequiresApi
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BatteryChargingFull
import androidx.compose.material.icons.filled.Bluetooth
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Camera
import androidx.compose.material.icons.filled.Language
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Sensors
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.kai.esphome.data.ConfigStore
import com.kai.esphome.data.DeviceConfig
import com.kai.esphome.feature.screen.DashboardReloader
import com.kai.esphome.feature.screen.DreamClockSwitch
import com.kai.esphome.feature.screen.IdleWatcherSwitch
import com.kai.esphome.feature.screen.MotionAwareAutoDim
import com.kai.esphome.feature.screen.ScreenBrightnessEntity
import com.kai.esphome.feature.screen.SlideshowEntity
import com.kai.esphome.feature.screen.VisualizerEntity
import com.kai.esphome.feature.visualizer.VisualizerSettings
import com.kai.esphome.feature.voice.VoiceAssistantEntity
import com.kai.esphome.service.EspHomeService
import com.kai.esphome.ui.DreamClockScreen
import com.kai.esphome.ui.SlideshowScreen
import com.kai.esphome.ui.VideoScreen
import com.kai.esphome.ui.VisualizerScreen
import com.kai.esphome.ui.VoiceAssistantOverlay
import com.kai.esphome.ui.theme.EspHomeTheme
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {

    private lateinit var configStore: ConfigStore

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { /* permissions result handled */ }

    private val companionLauncher = registerForActivityResult(
        ActivityResultContracts.StartIntentSenderForResult()
    ) { result ->
        if (result.resultCode == RESULT_OK) {
            android.util.Log.i("MainActivity", "Companion device associated")
        }
    }

    private val batteryOptimizedState = androidx.compose.runtime.mutableStateOf(false)
    private val serviceRunningState = androidx.compose.runtime.mutableStateOf(false)
    private val showConfigState = androidx.compose.runtime.mutableStateOf(false)

    // Triple-tap top-left corner detection (100x100 px zone)
    private var tapCount = 0
    private var lastTapTime = 0L

    // Inactivity tracking for auto-dim / dream clock
    @Volatile private var lastInteractionMs = System.currentTimeMillis()
    private val TAP_ZONE_PX = 150
    private val TAP_TIMEOUT_MS = 800L

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        configStore = ConfigStore(this)

        // Show on top of the keyguard and wake the screen when launched. The
        // manifest flags handle the cold-boot case; these runtime calls cover
        // re-entry while the device is locked. If the user has no secure lock,
        // requestDismissKeyguard() resolves the keyguard transparently.
        enableLockscreenLaunch()

        // Only start service and request permissions on fresh launch, not rotation
        if (savedInstanceState == null) {
            requestPermissions()
            requestOverlayPermission()
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                setupCompanionDevice()
            }
            startEspHomeService()
        }
        refreshState()

        setContent {
            EspHomeTheme {
                val config by configStore.config.collectAsState(initial = DeviceConfig())
                LaunchedEffect(config.setupComplete, config.haUrl) {
                    android.util.Log.i("MainActivity", "Config: setupComplete=${config.setupComplete} haUrl='${config.haUrl}'")
                }
                val scope = rememberCoroutineScope()
                val showConfig = showConfigState.value
                val dreamClockActive by DreamClockSwitch.isActive.collectAsState()
                val dreamClockInverted by DreamClockSwitch.isInverted.collectAsState()
                val visualizerActive by VisualizerEntity.isActive.collectAsState()
                val visualizerStyle by VisualizerEntity.style.collectAsState()
                val visualizerSettings by VisualizerEntity.settings.collectAsState()
                val videoActive by com.kai.esphome.feature.media.MediaPlayerEntity.videoActive.collectAsState()
                val videoPlayer by com.kai.esphome.feature.media.MediaPlayerEntity.videoPlayer.collectAsState()
                val slideshowActive by SlideshowEntity.isActive.collectAsState()
                val slideshowEnabled by SlideshowEntity.enabled.collectAsState()
                val slideshowAlbum by SlideshowEntity.albumId.collectAsState()
                val slideshowInterval by SlideshowEntity.intervalSec.collectAsState()
                val slideshowWeather by SlideshowEntity.weather.collectAsState()
                // Slideshow can only run when HA's gate is on AND Immich is
                // configured (URL/key device-local, album from the HA Text entity).
                val slideshowReady = slideshowEnabled &&
                    config.immichUrl.isNotBlank() &&
                    config.immichApiKey.isNotBlank() &&
                    slideshowAlbum.isNotBlank()
                val autoDimEnabled by MotionAwareAutoDim.isActive.collectAsState()
                val idleWatcherEnabled by IdleWatcherSwitch.isActive.collectAsState()
                val dimBrightnessVal by MotionAwareAutoDim.dimBrightness01.collectAsState()
                val idleTimeoutMs by MotionAwareAutoDim.idleTimeoutMs.collectAsState()
                val motionPresent by MotionAwareAutoDim.motionPresent.collectAsState()
                val motionGraceMs by MotionAwareAutoDim.motionGraceMs.collectAsState()
                val voiceState by VoiceAssistantEntity.uiState.collectAsState()
                val micLevel by VoiceAssistantEntity.micLevel.collectAsState()

                // Keep screen on while dream clock is active, and dim to the
                // configured dim brightness; restore to HA's last-set brightness
                // when the clock ends.  Notify HA on both transitions so the
                // slider always matches the actual phone brightness.
                // The slideshow keeps the screen on but at full HA brightness —
                // a photo frame should be visible, not dimmed like the clock.
                LaunchedEffect(videoActive, visualizerActive, dreamClockActive, slideshowActive, dimBrightnessVal) {
                    when {
                        videoActive -> {
                            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                            ScreenBrightnessEntity.setSystemBrightness01(
                                this@MainActivity,
                                ScreenBrightnessEntity.haBrightness.value,
                            )
                            ScreenBrightnessEntity.syncState()
                        }
                        visualizerActive -> {
                            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                            ScreenBrightnessEntity.setSystemBrightness01(
                                this@MainActivity,
                                ScreenBrightnessEntity.haBrightness.value,
                            )
                            ScreenBrightnessEntity.syncState()
                        }
                        slideshowActive -> {
                            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                            ScreenBrightnessEntity.setSystemBrightness01(
                                this@MainActivity,
                                ScreenBrightnessEntity.haBrightness.value,
                            )
                            ScreenBrightnessEntity.syncState()
                        }
                        dreamClockActive -> {
                            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                            ScreenBrightnessEntity.setSystemBrightness01(this@MainActivity, dimBrightnessVal)
                            ScreenBrightnessEntity.syncState()
                        }
                        else -> {
                            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                            ScreenBrightnessEntity.setSystemBrightness01(
                                this@MainActivity,
                                ScreenBrightnessEntity.haBrightness.value,
                            )
                            ScreenBrightnessEntity.syncState()
                        }
                    }
                }

                // Inactivity watcher — when auto-dim is ON, activate the
                // dream clock after idleTimeoutMs without any touch.
                // Motion presence resets the timer; after motion clears the
                // grace period must elapse before dim is allowed.
                // Voice activation does not touch the screen, so voice
                // does not reset the timer (by construction).
                LaunchedEffect(autoDimEnabled, idleWatcherEnabled, videoActive, visualizerActive, dreamClockActive, slideshowActive, slideshowReady, idleTimeoutMs, motionPresent, motionGraceMs) {
                    if (!autoDimEnabled || !idleWatcherEnabled || videoActive || visualizerActive || dreamClockActive || slideshowActive) return@LaunchedEffect
                    val effectiveTimeout = idleTimeoutMs
                    val grace = motionGraceMs
                    var motionClearedAt = 0L
                    // Track when motion most recently transitioned clear→detected
                    // so that the grace is only enforced after a clear period,
                    // not after the initial state.
                    if (motionPresent) motionClearedAt = System.currentTimeMillis()
                    while (true) {
                        delay(10_000)
                        val now = System.currentTimeMillis()
                        val idle = now - lastInteractionMs
                        // If motion is present or recently cleared, reset idle.
                        if (motionPresent) {
                            motionClearedAt = now
                            continue
                        }
                        // After motion clears, wait the grace period before
                        // allowing the idle timer to count.
                        if (motionClearedAt > 0 && now - motionClearedAt < grace) {
                            lastInteractionMs = now
                            continue
                        }
                        if (idle >= effectiveTimeout) {
                            // Photos take priority over the clock when HA's gate
                            // is on and Immich is configured for this device.
                            if (slideshowReady) {
                                EspHomeService.slideshowEntity?.activate()
                            } else {
                                EspHomeService.dreamClockSwitch?.activate()
                            }
                            break
                        }
                    }
                }

                when {
                    // First launch — setup screen (skip if HA URL already configured)
                    !config.setupComplete && config.haUrl.isBlank() -> {
                        android.util.Log.i("MainActivity", "Showing setup screen")
                        SetupScreen(
                            haUrl = config.haUrl,
                            deviceName = config.deviceName,
                            onComplete = { name, url ->
                                android.util.Log.i("MainActivity", "Setup completed: name=$name url=$url")
                                scope.launch {
                                    try {
                                        configStore.update(config.copy(
                                            deviceName = name,
                                            haUrl = url,
                                            setupComplete = true,
                                        ))
                                        android.util.Log.i("MainActivity", "Config saved successfully")
                                    } catch (e: Exception) {
                                        android.util.Log.e("MainActivity", "Failed to save config", e)
                                    }
                                }
                            }
                        )
                    }
                    !config.setupComplete && config.haUrl.isNotBlank() -> {
                        android.util.Log.i("MainActivity", "Auto-completing setup, haUrl=${config.haUrl}")
                        scope.launch {
                            configStore.update(config.copy(setupComplete = true))
                        }
                    }
                    // Escape hatch — show full config
                    showConfig -> {
                        ConfigScreen(
                            configStore = configStore,
                            onStartService = { startEspHomeService(); serviceRunningState.value = true },
                            onStopService = { stopEspHomeService(); serviceRunningState.value = false },
                            serviceRunning = serviceRunningState,
                            batteryOptimized = batteryOptimizedState,
                            onRequestBatteryOptimization = { requestBatteryOptimization() },
                            onBack = { showConfigState.value = false },
                        )
                    }
                    // Headless role — no WebView, just a minimal placeholder
                    // (with dream clock / voice overlay on top when active)
                    !config.webviewEnabled -> {
                        androidx.compose.foundation.layout.Box(Modifier.fillMaxSize()) {
                            HeadlessScreen(deviceName = config.deviceName)
                            if (slideshowActive) {
                                SlideshowScreen(
                                    baseUrl = config.immichUrl,
                                    apiKey = config.immichApiKey,
                                    albumId = slideshowAlbum,
                                    intervalSec = slideshowInterval,
                                    weatherText = slideshowWeather,
                                    onDismiss = { EspHomeService.slideshowEntity?.dismiss() },
                                )
                            } else if (dreamClockActive) {
                                DreamClockScreen(
                                    onDismiss = { EspHomeService.dreamClockSwitch?.dismiss() },
                                    inverted = dreamClockInverted,
                                )
                            }
                            // Visualizer sits on top of the kiosk/clock/slideshow
                            // (deliberate HA-triggered mode), but below the voice
                            // overlay so spoken feedback still shows over it.
                            if (visualizerActive) {
                                VisualizerScreen(
                                    style = visualizerStyle,
                                    settings = visualizerSettings,
                                    onDismiss = { EspHomeService.visualizerEntity?.dismiss() },
                                )
                            }
                            // Video overlay (camera feed pushed via play_media) —
                            // same HA-triggered tier; tap to dismiss.
                            videoPlayer?.let { vp ->
                                if (videoActive) {
                                    VideoScreen(
                                        player = vp,
                                        onDismiss = { EspHomeService.mediaPlayerEntity?.dismissVideo() },
                                    )
                                }
                            }
                            VoiceAssistantOverlay(state = voiceState, micLevel = micLevel)
                        }
                    }
                    // Normal — fullscreen HA WebView. The dream clock is
                    // overlaid on top (not swapped) so the WebView stays in
                    // composition and doesn't have to reload HA on dismiss.
                    else -> {
                        androidx.compose.foundation.layout.Box(Modifier.fillMaxSize()) {
                            KioskWebView(url = config.haUrl, deviceName = config.deviceName)
                            if (slideshowActive) {
                                SlideshowScreen(
                                    baseUrl = config.immichUrl,
                                    apiKey = config.immichApiKey,
                                    albumId = slideshowAlbum,
                                    intervalSec = slideshowInterval,
                                    weatherText = slideshowWeather,
                                    onDismiss = { EspHomeService.slideshowEntity?.dismiss() },
                                )
                            } else if (dreamClockActive) {
                                DreamClockScreen(
                                    onDismiss = { EspHomeService.dreamClockSwitch?.dismiss() },
                                    inverted = dreamClockInverted,
                                )
                            }
                            // Visualizer sits on top of the kiosk/clock/slideshow
                            // (deliberate HA-triggered mode), but below the voice
                            // overlay so spoken feedback still shows over it.
                            if (visualizerActive) {
                                VisualizerScreen(
                                    style = visualizerStyle,
                                    settings = visualizerSettings,
                                    onDismiss = { EspHomeService.visualizerEntity?.dismiss() },
                                )
                            }
                            // Video overlay (camera feed pushed via play_media) —
                            // same HA-triggered tier; tap to dismiss.
                            videoPlayer?.let { vp ->
                                if (videoActive) {
                                    VideoScreen(
                                        player = vp,
                                        onDismiss = { EspHomeService.mediaPlayerEntity?.dismissVideo() },
                                    )
                                }
                            }
                            VoiceAssistantOverlay(state = voiceState, micLevel = micLevel)
                        }
                    }
                }
            }
        }
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
            lastInteractionMs = System.currentTimeMillis()
            if (event.x < TAP_ZONE_PX && event.y < TAP_ZONE_PX) {
                val now = System.currentTimeMillis()
                if (now - lastTapTime > TAP_TIMEOUT_MS) {
                    tapCount = 1
                } else {
                    tapCount++
                }
                lastTapTime = now
                if (tapCount >= 3) {
                    tapCount = 0
                    showConfigState.value = !showConfigState.value
                }
            } else {
                tapCount = 0
            }
        }
        return super.dispatchTouchEvent(event)
    }

    override fun onResume() {
        super.onResume()
        refreshState()
        enterImmersiveMode()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) enterImmersiveMode()
    }

    private fun enableLockscreenLaunch() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            setShowWhenLocked(true)
            setTurnScreenOn(true)
            val km = getSystemService(KEYGUARD_SERVICE) as KeyguardManager
            km.requestDismissKeyguard(this, null)
        } else {
            @Suppress("DEPRECATION")
            window.addFlags(
                WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED
                    or WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON
                    or WindowManager.LayoutParams.FLAG_DISMISS_KEYGUARD
            )
        }
    }

    // Block hardware Back so it can't escape the kiosk (this activity is the
    // home launcher; there's nothing meaningful to go "back" to).
    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        // no-op
    }

    @Suppress("DEPRECATION")
    private fun enterImmersiveMode() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            window.insetsController?.let { controller ->
                controller.hide(WindowInsets.Type.statusBars() or WindowInsets.Type.navigationBars())
                controller.systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            }
        } else {
            window.decorView.systemUiVisibility = (
                View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                    or View.SYSTEM_UI_FLAG_FULLSCREEN
                    or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                    or View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                    or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                    or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
            )
        }
    }

    private fun refreshState() {
        batteryOptimizedState.value = isBatteryOptimized()
        serviceRunningState.value = isServiceRunning()
    }

    private fun isServiceRunning(): Boolean {
        val manager = getSystemService(ACTIVITY_SERVICE) as android.app.ActivityManager
        @Suppress("DEPRECATION")
        return manager.getRunningServices(Int.MAX_VALUE)
            .any { it.service.className == EspHomeService::class.java.name }
    }

    private fun isBatteryOptimized(): Boolean {
        val pm = getSystemService(POWER_SERVICE) as PowerManager
        return pm.isIgnoringBatteryOptimizations(packageName)
    }

    private fun requestPermissions() {
        val permissions = mutableListOf(
            Manifest.permission.ACCESS_FINE_LOCATION,
            Manifest.permission.CAMERA,
            Manifest.permission.RECORD_AUDIO,
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            // Android 12+ uses new BLE permissions
            permissions.add(Manifest.permission.BLUETOOTH_SCAN)
            permissions.add(Manifest.permission.BLUETOOTH_CONNECT)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            permissions.add(Manifest.permission.POST_NOTIFICATIONS)
        }
        permissionLauncher.launch(permissions.toTypedArray())
    }

    @SuppressLint("MissingPermission")
    @RequiresApi(Build.VERSION_CODES.O)
    private fun setupCompanionDevice() {
        try {
            val deviceManager = getSystemService(android.companion.CompanionDeviceManager::class.java)

            // Check if we already have an association
            if (deviceManager.associations.isNotEmpty()) {
                android.util.Log.i("MainActivity", "Companion device already associated: ${deviceManager.associations}")
                return
            }

            // Request association with any BLE device — grants background BLE scan permission
            val request = android.companion.AssociationRequest.Builder()
                .addDeviceFilter(
                    android.companion.BluetoothLeDeviceFilter.Builder()
                        .build()
                )
                .setSingleDevice(false)
                .build()

            deviceManager.associate(
                request,
                object : android.companion.CompanionDeviceManager.Callback() {
                    @Deprecated("Deprecated in API 33")
                    override fun onDeviceFound(chooserLauncher: android.content.IntentSender) {
                        companionLauncher.launch(
                            androidx.activity.result.IntentSenderRequest.Builder(chooserLauncher).build()
                        )
                    }

                    override fun onFailure(error: CharSequence?) {
                        android.util.Log.e("MainActivity", "Companion association failed: $error")
                    }
                },
                null
            )
        } catch (e: Exception) {
            android.util.Log.e("MainActivity", "CompanionDeviceManager setup failed: ${e.message}")
        }
    }

    private fun startEspHomeService() {
        val intent = Intent(this, EspHomeService::class.java)
        // startForegroundService is API 26+; ContextCompat routes to
        // startService on older devices where the foreground distinction
        // doesn't exist at the framework level.
        androidx.core.content.ContextCompat.startForegroundService(this, intent)
    }

    private fun stopEspHomeService() {
        stopService(Intent(this, EspHomeService::class.java))
    }

    private fun requestBatteryOptimization() {
        val pm = getSystemService(POWER_SERVICE) as PowerManager
        if (!pm.isIgnoringBatteryOptimizations(packageName)) {
            val intent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
                data = Uri.parse("package:$packageName")
            }
            startActivity(intent)
        }
    }

    /**
     * Request "Display over other apps" (SYSTEM_ALERT_WINDOW). This grants the
     * Background Activity Launch exemption that lets the service-side "Launch
     * App" button bring the kiosk to the foreground (Android 10+ blocks
     * background startActivity() otherwise — BAL_BLOCK).
     *
     * Unlike runtime permissions, this one has no dialog — it opens a system
     * settings page. We only navigate there if it isn't already granted, so it
     * won't nag once allowed (including via the adb appops grant). On headless
     * TV setups the adb grant remains the no-touch path; this just means a
     * freshly-installed device can also self-serve from the remote.
     */
    private fun requestOverlayPermission() {
        if (!Settings.canDrawOverlays(this)) {
            try {
                val intent = Intent(
                    Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:$packageName"),
                )
                startActivity(intent)
            } catch (e: Exception) {
                android.util.Log.w("MainActivity", "Overlay permission screen unavailable: ${e.message}")
            }
        }
    }
}

// --- Setup Screen (first launch only) ---

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SetupScreen(
    haUrl: String,
    deviceName: String,
    onComplete: (String, String) -> Unit,
) {
    var url by remember { mutableStateOf(haUrl.ifEmpty { "http://homeassistant.local:8123" }) }
    var name by remember { mutableStateOf(deviceName) }

    Scaffold(
        topBar = {
            TopAppBar(title = { Text("Bifrost Setup") })
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(32.dp),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(
                "Device Setup",
                style = MaterialTheme.typography.headlineSmall,
            )

            Spacer(modifier = Modifier.height(24.dp))

            OutlinedTextField(
                value = name,
                onValueChange = { name = it },
                label = { Text("Device Name") },
                placeholder = { Text("kitchen-tablet") },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
            )

            Spacer(modifier = Modifier.height(12.dp))

            OutlinedTextField(
                value = url,
                onValueChange = { url = it },
                label = { Text("HA URL") },
                placeholder = { Text("http://homeassistant.local:8123") },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
            )

            Spacer(modifier = Modifier.height(24.dp))

            Button(
                onClick = { onComplete(name.trim(), url.trimEnd('/')) },
                modifier = Modifier.fillMaxWidth(),
                enabled = name.isNotBlank() && url.isNotBlank(),
            ) {
                Text("Done")
            }

            Spacer(modifier = Modifier.height(16.dp))

            Text(
                "Most features are off by default — enable what you need in settings.\nTriple-tap the top-left corner to access settings later.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

// --- Headless screen (webview disabled — e.g. audio-only endpoints) ---

@Composable
fun HeadlessScreen(deviceName: String) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = deviceName,
                style = MaterialTheme.typography.titleLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                text = "headless endpoint",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

// --- Kiosk WebView (normal mode) ---

// WebView memory-watchdog tuning. Sample every 5 min. Two reload tiers:
//  • SOFT — a refresh we'd LIKE to do (page aged past SOFT_AGE, or memory dipped
//    below LOW_MULTIPLIER× the system kill threshold). Only fires while the
//    WebView is hidden behind the dim-clock / slideshow overlay, so the user
//    never sees it. If no idle window appears, it just waits.
//  • HARD — a refresh we MUST do: memory critical (below CRITICAL_MULTIPLIER×
//    threshold, freeze imminent) or the page is older than HARD_AGE. Fires
//    regardless of what's on screen.
// MIN_RELOAD_INTERVAL stops soft reloads from looping. Measured: an empty
// dashboard's renderer was flat at ~140MB over 5h with ~750MB free, so HARD_AGE
// is generous (12h) and the low-memory tiers are the real protection.
private const val WEBVIEW_MEM_CHECK_INTERVAL_MS = 5 * 60 * 1000L
private const val WEBVIEW_MEM_MIN_RELOAD_INTERVAL_MS = 20 * 60 * 1000L
private const val WEBVIEW_RELOAD_SOFT_AGE_MS = 2 * 60 * 60 * 1000L
private const val WEBVIEW_RELOAD_HARD_AGE_MS = 12 * 60 * 60 * 1000L
private const val WEBVIEW_MEM_LOW_MULTIPLIER = 2L
private const val WEBVIEW_MEM_CRITICAL_MULTIPLIER = 1.3

@SuppressLint("SetJavaScriptEnabled")
@Composable
fun KioskWebView(url: String, deviceName: String) {
    val effectiveUrl = url.ifBlank { "http://homeassistant.local:8123" }
    val webViewRef = remember { mutableStateOf<WebView?>(null) }

    // When HA reconnects to this device (reboot/upgrade), DashboardReloader
    // emits here. Wait a short settle delay for HA's frontend to finish coming
    // up, then reload the page so the cards drop their "disconnected" symbols
    // and re-open a fresh websocket. Active only while this WebView is composed.
    LaunchedEffect(Unit) {
        DashboardReloader.reloadRequests.collect {
            delay(DashboardReloader.RELOAD_SETTLE_MS)
            webViewRef.value?.let { wv ->
                android.util.Log.i("KioskWebView", "HA reconnected — reloading dashboard")
                wv.reload()
            }
        }
    }

    // Memory watchdog. The HA frontend is a long-lived single-page app; left
    // loaded for days its Chromium renderer can creep up, and on a low-RAM kiosk
    // panel (~1.4GB Galaxy Tab 4) memory exhaustion HARD-FREEZES the tablet (see
    // reference_smt350_kiosk_freeze_oom). Sample device memory every few minutes
    // and reload() the page — that drops the old document + V8 heap and re-opens
    // a fresh websocket, reclaiming any growth. To keep a wall panel seamless,
    // prefer to reload only while the screen is dimmed to the idle clock or the
    // slideshow is up (the WebView is hidden behind that overlay, so the reload
    // is invisible); force it anyway only when memory is critical or the page is
    // very stale. Only runs while the WebView is composed (dashboard enabled).
    val context = LocalContext.current
    LaunchedEffect(Unit) {
        val am = context.getSystemService(android.content.Context.ACTIVITY_SERVICE)
            as android.app.ActivityManager
        var lastReloadAt = android.os.SystemClock.elapsedRealtime()
        while (true) {
            delay(WEBVIEW_MEM_CHECK_INTERVAL_MS)
            val mi = android.app.ActivityManager.MemoryInfo()
            am.getMemoryInfo(mi)
            val now = android.os.SystemClock.elapsedRealtime()
            val sinceReload = now - lastReloadAt

            val lowMem = mi.lowMemory || mi.availMem < mi.threshold * WEBVIEW_MEM_LOW_MULTIPLIER
            val criticalMem = mi.lowMemory ||
                mi.availMem < (mi.threshold * WEBVIEW_MEM_CRITICAL_MULTIPLIER).toLong()
            // WebView is hidden (and a reload therefore invisible) while the
            // idle dim-clock or the slideshow overlay is up.
            val webViewHidden = DreamClockSwitch.isActive.value || SlideshowEntity.isActive.value

            val softWanted = (lowMem || sinceReload >= WEBVIEW_RELOAD_SOFT_AGE_MS) &&
                sinceReload >= WEBVIEW_MEM_MIN_RELOAD_INTERVAL_MS
            val hardWanted = criticalMem || sinceReload >= WEBVIEW_RELOAD_HARD_AGE_MS

            android.util.Log.d(
                "KioskWebView",
                "mem check — avail=${mi.availMem / (1024 * 1024)}MB " +
                    "threshold=${mi.threshold / (1024 * 1024)}MB low=$lowMem crit=$criticalMem " +
                    "hidden=$webViewHidden sinceReloadMin=${sinceReload / 60_000} " +
                    "soft=$softWanted hard=$hardWanted"
            )

            if (hardWanted || (softWanted && webViewHidden)) {
                webViewRef.value?.let { wv ->
                    val reason = when {
                        criticalMem -> "critical-mem"
                        sinceReload >= WEBVIEW_RELOAD_HARD_AGE_MS -> "hard-age"
                        lowMem -> "low-mem-idle"
                        else -> "soft-age-idle"
                    }
                    android.util.Log.i(
                        "KioskWebView",
                        "memory reload — avail=${mi.availMem / (1024 * 1024)}MB " +
                            "ageMin=${sinceReload / 60_000} hidden=$webViewHidden (reason=$reason)"
                    )
                    wv.reload()
                    lastReloadAt = now
                }
            }
        }
    }

    AndroidView(
        factory = { context ->
            if (BuildConfig.DEBUG) {
                WebView.setWebContentsDebuggingEnabled(true)
            }
            WebView(context).apply {
                settings.javaScriptEnabled = true
                settings.domStorageEnabled = true
                settings.mediaPlaybackRequiresUserGesture = false
                settings.loadWithOverviewMode = true
                settings.useWideViewPort = true

                // Custom user agent so HA / browser_mod can identify this kiosk
                val defaultUa = settings.userAgentString
                settings.userAgentString = "$defaultUa ESPHome-Kiosk/$deviceName"

                webViewClient = object : WebViewClient() {
                    override fun shouldOverrideUrlLoading(
                        view: WebView?,
                        request: WebResourceRequest?
                    ): Boolean = false

                    override fun onPageStarted(view: WebView?, pageUrl: String?, favicon: android.graphics.Bitmap?) {
                        super.onPageStarted(view, pageUrl, favicon)
                        // Inject browser_mod browserID before HA JS loads
                        view?.evaluateJavascript("""
                            localStorage.setItem('browser_mod-browser-id', '$deviceName');
                            localStorage.setItem('lovelace-player-device-id', '$deviceName');
                        """.trimIndent(), null)
                    }

                    override fun onPageFinished(view: WebView?, url: String?) {
                        super.onPageFinished(view, url)
                        // Patch HA sidebar: this WebView resolves CSS 'vh' to 0 and
                        // doesn't propagate flex heights through HA's shadow DOM.
                        // Fix: set pixel heights on sidebar + .panels-list, then let
                        // the internal flex chain (now with a valid parent size)
                        // render the 'before-spacer' panels list AND the
                        // 'after-spacer' footer (notifications + user profile).
                        view?.evaluateJavascript("""
                            (function(){
                                const applyFix = () => {
                                    try {
                                        const ha = document.querySelector('home-assistant');
                                        const main = ha?.shadowRoot?.querySelector('home-assistant-main');
                                        const drawer = main?.shadowRoot?.querySelector('ha-drawer');
                                        const sidebar = drawer?.querySelector('ha-sidebar');
                                        if (!sidebar?.shadowRoot) return;
                                        const h = window.innerHeight;
                                        if (!h) return;
                                        sidebar.style.setProperty('height', h + 'px', 'important');
                                        sidebar.style.setProperty('min-height', h + 'px', 'important');
                                        sidebar.style.setProperty('display', 'flex', 'important');
                                        sidebar.style.setProperty('flex-direction', 'column', 'important');
                                        const panelsList = sidebar.shadowRoot.querySelector('.panels-list');
                                        if (panelsList) {
                                            const plh = h - 56;  // sidebar height minus .menu header
                                            panelsList.style.setProperty('height', plh + 'px', 'important');
                                            panelsList.style.setProperty('min-height', plh + 'px', 'important');
                                        }
                                        const wrapper = sidebar.shadowRoot.querySelector('.panels-list .wrapper');
                                        if (wrapper) {
                                            wrapper.style.setProperty('flex', '1 1 auto', 'important');
                                            wrapper.style.setProperty('min-height', '0', 'important');
                                            wrapper.style.setProperty('overflow', 'hidden', 'important');
                                        }
                                        const beforeList = sidebar.shadowRoot.querySelector('ha-md-list.before-spacer');
                                        if (beforeList) {
                                            beforeList.style.removeProperty('height');
                                            beforeList.style.setProperty('flex', '1 1 auto', 'important');
                                            beforeList.style.setProperty('min-height', '0', 'important');
                                            beforeList.style.setProperty('overflow-y', 'auto', 'important');
                                        }
                                    } catch(e){}
                                };
                                if (window.__kaiSidebarPatchTimer) clearInterval(window.__kaiSidebarPatchTimer);
                                window.__kaiSidebarPatchTimer = setInterval(applyFix, 500);
                                applyFix();
                            })();
                        """.trimIndent(), null)
                    }
                }
                webChromeClient = WebChromeClient()

                loadUrl(effectiveUrl)
            }.also { webViewRef.value = it }
        },
        modifier = Modifier.fillMaxSize(),
    )
}

// --- Config Screen (escape hatch) ---

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ConfigScreen(
    configStore: ConfigStore,
    onStartService: () -> Unit,
    onStopService: () -> Unit,
    serviceRunning: androidx.compose.runtime.MutableState<Boolean>,
    batteryOptimized: androidx.compose.runtime.State<Boolean>,
    onRequestBatteryOptimization: () -> Unit,
    onBack: () -> Unit = {},
) {
    val config by configStore.config.collectAsState(initial = DeviceConfig())
    val scope = rememberCoroutineScope()

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Bifrost") },
                navigationIcon = {
                    TextButton(onClick = onBack) {
                        Text("Back")
                    }
                },
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(16.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // Device config (collapsible)
            var configExpanded by remember { mutableStateOf(false) }
            Card(
                modifier = Modifier.fillMaxWidth().clickable { configExpanded = !configExpanded },
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.surfaceVariant
                )
            ) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text("Device Configuration", style = MaterialTheme.typography.titleMedium)
                        Icon(
                            imageVector = if (configExpanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                            contentDescription = if (configExpanded) "Collapse" else "Expand",
                        )
                    }

                    androidx.compose.animation.AnimatedVisibility(visible = configExpanded) {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedTextField(
                                value = config.deviceName,
                                onValueChange = { name ->
                                    scope.launch { configStore.update(config.copy(deviceName = name)) }
                                },
                                label = { Text("Device Name") },
                                supportingText = { Text("The name reported to HA. Change here + restart to update it; HA can't push a name back. To only relabel in HA, use HA's device rename instead — changing this after the device is added may register it as new.") },
                                modifier = Modifier.fillMaxWidth(),
                                singleLine = true,
                            )

                            OutlinedTextField(
                                value = config.room,
                                onValueChange = { r ->
                                    scope.launch { configStore.update(config.copy(room = r)) }
                                },
                                label = { Text("Room") },
                                placeholder = { Text("Leave empty to use HA area") },
                                supportingText = { Text("Override the HA-assigned area (varies, basement, kitchen, gym, …).") },
                                modifier = Modifier.fillMaxWidth(),
                                singleLine = true,
                            )

                            OutlinedTextField(
                                value = config.haUrl,
                                onValueChange = { url ->
                                    scope.launch { configStore.update(config.copy(haUrl = url)) }
                                },
                                label = { Text("HA URL") },
                                placeholder = { Text("http://homeassistant.local:8123") },
                                modifier = Modifier.fillMaxWidth(),
                                singleLine = true,
                            )

                            OutlinedTextField(
                                value = config.apiPort.toString(),
                                onValueChange = { port ->
                                    port.toIntOrNull()?.let { p ->
                                        scope.launch { configStore.update(config.copy(apiPort = p)) }
                                    }
                                },
                                label = { Text("API Port") },
                                modifier = Modifier.fillMaxWidth(),
                                singleLine = true,
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            )

                            OutlinedTextField(
                                value = config.bluetoothMac,
                                onValueChange = { mac ->
                                    scope.launch { configStore.update(config.copy(bluetoothMac = mac)) }
                                },
                                label = { Text("Bluetooth MAC") },
                                placeholder = { Text("AA:BB:CC:DD:EE:FF") },
                                modifier = Modifier.fillMaxWidth(),
                                singleLine = true,
                            )
                        }
                    }
                }
            }

            // Photo slideshow (Immich) — device-local connection secrets. The
            // album, interval, and on/off gate are controlled from HA via the
            // Slideshow ESPHome entities, so they aren't duplicated here.
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.surfaceVariant
                )
            ) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Photo Slideshow (Immich)", style = MaterialTheme.typography.titleMedium)
                    Text(
                        "All of these can also be set from Home Assistant (Slideshow / " +
                            "Immich URL / Immich API Key entities). The API key is write-only " +
                            "over HA — it's stored encrypted here and never reported back.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )

                    OutlinedTextField(
                        value = config.immichUrl,
                        onValueChange = { url ->
                            scope.launch { configStore.update(config.copy(immichUrl = url.trimEnd('/'))) }
                        },
                        label = { Text("Immich URL") },
                        placeholder = { Text("http://192.168.99.x:2283") },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                    )

                    OutlinedTextField(
                        value = config.immichApiKey,
                        onValueChange = { key ->
                            scope.launch { configStore.update(config.copy(immichApiKey = key.trim())) }
                        },
                        label = { Text("Immich API Key") },
                        placeholder = { Text("stored encrypted on-device") },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                    )
                }
            }

            // Feature toggles
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.surfaceVariant
                )
            ) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("Features", style = MaterialTheme.typography.titleMedium)
                    Spacer(modifier = Modifier.height(4.dp))

                    FeatureToggle(
                        icon = Icons.Default.Bluetooth,
                        label = "BLE Proxy",
                        description = "Forward BLE advertisements for Bermuda",
                        checked = config.bleEnabled,
                        onCheckedChange = { scope.launch { configStore.update(config.copy(bleEnabled = it)) } }
                    )

                    FeatureToggle(
                        icon = Icons.Default.Sensors,
                        label = "Sensors",
                        description = "Battery, charging, WiFi signal",
                        checked = config.sensorsEnabled,
                        onCheckedChange = { scope.launch { configStore.update(config.copy(sensorsEnabled = it)) } }
                    )

                    FeatureToggle(
                        icon = Icons.Default.PlayArrow,
                        label = "Media Player",
                        description = "TTS and media playback from HA",
                        checked = config.mediaPlayerEnabled,
                        onCheckedChange = { scope.launch { configStore.update(config.copy(mediaPlayerEnabled = it)) } }
                    )

                    FeatureToggle(
                        icon = Icons.Default.Camera,
                        label = "Camera",
                        description = "Stream to Frigate via WebRTC",
                        checked = config.cameraEnabled,
                        onCheckedChange = { scope.launch { configStore.update(config.copy(cameraEnabled = it)) } }
                    )

                    FeatureToggle(
                        icon = Icons.Default.Mic,
                        label = "Voice Assistant",
                        description = "HA Assist pipeline via mic & speaker",
                        checked = config.voiceAssistantEnabled,
                        onCheckedChange = { scope.launch { configStore.update(config.copy(voiceAssistantEnabled = it)) } }
                    )

                    FeatureToggle(
                        icon = Icons.Default.MusicNote,
                        label = "SendSpin",
                        description = "Music Assistant streaming backend",
                        checked = config.sendspinEnabled,
                        onCheckedChange = { scope.launch { configStore.update(config.copy(sendspinEnabled = it)) } }
                    )

                    FeatureToggle(
                        icon = Icons.Default.Language,
                        label = "Kiosk Dashboard",
                        description = "Show HA dashboard in foreground (off = headless)",
                        checked = config.webviewEnabled,
                        onCheckedChange = { scope.launch { configStore.update(config.copy(webviewEnabled = it)) } }
                    )

                    FeatureToggle(
                        icon = Icons.Default.BatteryChargingFull,
                        label = "Battery Management",
                        description = "HA-controlled charge min/max limits",
                        checked = config.batteryManagementEnabled,
                        onCheckedChange = { scope.launch { configStore.update(config.copy(batteryManagementEnabled = it)) } }
                    )
                }
            }


            // Service controls
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.surfaceVariant
                )
            ) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Service", style = MaterialTheme.typography.titleMedium)

                    val ipAddress = EspHomeService.getLocalIpAddress() ?: "unknown"
                    Text(
                        "IP: $ipAddress",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(
                        "API: $ipAddress:${config.apiPort}",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    if (config.cameraEnabled) {
                        Text(
                            "RTSP: rtsp://$ipAddress:${config.mjpegPort}/cam",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }

                    Spacer(modifier = Modifier.height(4.dp))

                    Button(
                        onClick = {
                            if (serviceRunning.value) {
                                onStopService()
                            } else {
                                onStartService()
                            }
                        },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(if (serviceRunning.value) "Stop Service" else "Start Service")
                    }

                    if (!batteryOptimized.value) {
                        Button(
                            onClick = onRequestBatteryOptimization,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text("Disable Battery Optimization")
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun EntitySearchField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    haUrl: String,
    haToken: String,
    domain: String,
) {
    var query by remember { mutableStateOf(value) }
    var allEntities by remember { mutableStateOf<List<String>>(emptyList()) }
    var filtered by remember { mutableStateOf<List<String>>(emptyList()) }
    var expanded by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    // Fetch entities when HA credentials are available
    LaunchedEffect(haUrl, haToken) {
        if (haUrl.isNotEmpty() && haToken.isNotEmpty()) {
            allEntities = com.kai.esphome.data.HaApiClient.fetchEntities(haUrl, haToken, domain)
        }
    }

    // Filter as user types
    LaunchedEffect(query, allEntities) {
        filtered = if (query.isEmpty()) {
            allEntities.take(20)
        } else {
            allEntities.filter { it.contains(query, ignoreCase = true) }.take(20)
        }
    }

    // Sync external value changes
    LaunchedEffect(value) { if (value != query) query = value }

    Column {
        OutlinedTextField(
            value = query,
            onValueChange = { text ->
                query = text
                expanded = text.isNotEmpty() && allEntities.isNotEmpty()
                onValueChange(text)
            },
            label = { Text(label) },
            placeholder = { Text("switch.pixel_charger") },
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
        )

        androidx.compose.animation.AnimatedVisibility(visible = expanded && filtered.isNotEmpty()) {
            Card(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 200.dp),
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.surface
                ),
                elevation = CardDefaults.cardElevation(defaultElevation = 4.dp)
            ) {
                Column(
                    modifier = Modifier.verticalScroll(rememberScrollState())
                ) {
                    filtered.forEach { entity ->
                        Text(
                            text = entity,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    query = entity
                                    onValueChange(entity)
                                    expanded = false
                                }
                                .padding(horizontal = 16.dp, vertical = 10.dp),
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    }
                }
            }
        }
    }
}

@Composable
fun FeatureToggle(
    icon: ImageVector,
    label: String,
    description: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = label,
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.padding(end = 12.dp),
        )
        Column(modifier = Modifier.weight(1f)) {
            Text(label, style = MaterialTheme.typography.bodyLarge)
            Text(
                description,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}
