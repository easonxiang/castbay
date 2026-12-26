package com.weenas.castbay

import android.content.Context
import android.graphics.BitmapFactory
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.view.FrameMetrics
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.ViewTreeObserver
import android.view.Window
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import java.io.Closeable
import com.weenas.castbay.service.CastScreenPolicy
import com.weenas.castbay.util.DeviceType
import com.weenas.castbay.util.Diagnostics
import androidx.activity.ComponentActivity
import androidx.activity.viewModels
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.weenas.castbay.service.AppLanguage
import com.weenas.castbay.ui.LocalBackgroundImage
import com.weenas.castbay.ui.timedMeasure
import com.weenas.castbay.ui.timedComposition
import com.weenas.castbay.ui.BrowserCastRequestDialog
import com.weenas.castbay.ui.DeviceRequestDialog
import com.weenas.castbay.ui.PairingPinDialog
import com.weenas.castbay.ui.screen.MirrorScreen
import com.weenas.castbay.ui.screen.SettingsScreen
import com.weenas.castbay.ui.screen.SettingsTab
import com.weenas.castbay.ui.screen.ChangelogScreen
import com.weenas.castbay.ui.screen.LicensesScreen
import com.weenas.castbay.ui.screen.DiagnosticsScreen
import com.weenas.castbay.ui.screen.HelpScreen
import com.weenas.castbay.ui.theme.CastBayTheme
import com.weenas.castbay.viewmodel.AirPlayViewModel

class MainActivity : ComponentActivity() {
    companion object {
        /** An intent extra: the activity is started by a cast and turns the screen on. */
        const val EXTRA_WAKE = "wake"
    }

    private val viewModel: AirPlayViewModel by viewModels()
    // A key or touch that woke the screen saver: the rest of it (key up, the touch's moves and
    // lift) goes nowhere either.
    private var wakingKey = -1
    private var wakingTouch = false
    private var frameMetricsLogger: Closeable? = null
    private var firstPreDrawLogged = false
    private var firstCompositionLogged = false

    // The language chosen in Settings (Settings recreates the activity when it changes).
    override fun attachBaseContext(newBase: Context) = super.attachBaseContext(AppLanguage.wrap(newBase))

    /** Every key as it arrives (Diagnostics): which keys a remote or a car's buttons send. */
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
            Diagnostics.record("key", KeyEvent.keyCodeToString(event.keyCode).removePrefix("KEYCODE_") +
                " (${event.keyCode}) from ${event.device?.name ?: "?"}")
        }
        // Media keys (a steering wheel's too) always work and don't wake the screen saver;
        // any other key wakes it, and does nothing else.
        if (event.keyCode !in MEDIA_KEYS) {
            if (event.action == KeyEvent.ACTION_DOWN) {
                val asleep = viewModel.screenSaverOn
                viewModel.noteActivity()
                if (asleep) {
                    wakingKey = event.keyCode
                    return true
                }
            } else if (event.action == KeyEvent.ACTION_UP && event.keyCode == wakingKey) {
                wakingKey = -1
                return true
            }
        }
        return super.dispatchKeyEvent(event)
    }

    /** A touch wakes the screen saver (and does nothing else); any touch counts as activity. */
    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
            val asleep = viewModel.screenSaverOn
            viewModel.noteActivity()
            wakingTouch = asleep
        }
        if (wakingTouch) {
            if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) wakingTouch = false
            return true
        }
        return super.dispatchTouchEvent(event)
    }

    private val lastInteractionMs = androidx.compose.runtime.mutableLongStateOf(android.os.SystemClock.uptimeMillis())

    override fun onUserInteraction() {
        super.onUserInteraction()
        lastInteractionMs.longValue = android.os.SystemClock.uptimeMillis()
    }

    override fun onStart() {
        super.onStart()
        com.weenas.castbay.service.ScreenLauncher.visible = true
        Diagnostics.record("app", "Activity entered foreground")
    }

    override fun onStop() {
        com.weenas.castbay.service.ScreenLauncher.visible = false
        Diagnostics.record("app", "Activity entered background")
        // Only the start for a cast turns the screen on, not every later return to the app.
        allowWakeUp(false)
        super.onStop()
    }

    /** Started by a cast ([com.weenas.castbay.service.ScreenLauncher]): the screen is turned on, and a screen saver over it ends. */
    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (intent.getBooleanExtra(EXTRA_WAKE, false)) allowWakeUp(true)
    }

    private fun allowWakeUp(on: Boolean) {
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O_MR1) {
            setTurnScreenOn(on)
            setShowWhenLocked(on)
        } else {
            val flags = android.view.WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON or android.view.WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED
            if (on) window.addFlags(flags) else window.clearFlags(flags)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        val activityStartedAt = SystemClock.elapsedRealtime()
        // The manifest theme only paints the launch screen; the app itself has a plain background.
        setTheme(R.style.Theme_CastBay)
        super.onCreate(savedInstanceState)
        com.weenas.castbay.util.Log.i(
            "CastBayStartup",
            "activity stage=super.onCreate elapsed=${SystemClock.elapsedRealtime() - activityStartedAt}ms"
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            frameMetricsLogger = FrameMetricsLogger(window)
        }
        if (intent?.getBooleanExtra(EXTRA_WAKE, false) == true) allowWakeUp(true)
        Diagnostics.init(this)
        Diagnostics.record("app", "Opened")
        com.weenas.castbay.util.Log.i(
            "CastBayStartup",
            "activity stage=setContent.begin elapsed=${SystemClock.elapsedRealtime() - activityStartedAt}ms"
        )
        val backgroundImageState = mutableStateOf<ImageBitmap?>(null)
        lifecycleScope.launch {
            val imageLookupStartedAt = SystemClock.elapsedRealtimeNanos()
            val backgroundImage = withContext(Dispatchers.IO) {
                BitmapFactory.decodeResource(resources, R.drawable.splash_image)?.asImageBitmap()
            }
            backgroundImageState.value = backgroundImage
            com.weenas.castbay.util.Log.i(
                "CastBayStartup",
                "activity stage=splash-image.ready elapsed=${SystemClock.elapsedRealtime() - activityStartedAt}ms " +
                    "decode=${(SystemClock.elapsedRealtimeNanos() - imageLookupStartedAt) / 1_000_000}ms"
            )
        }
        setContent {
            SideEffect {
                if (!firstCompositionLogged) {
                    firstCompositionLogged = true
                    com.weenas.castbay.util.Log.i(
                        "CastBayStartup",
                        "activity stage=first.composition elapsed=${SystemClock.elapsedRealtime() - activityStartedAt}ms"
                    )
                }
            }
            CompositionLocalProvider(LocalBackgroundImage provides backgroundImageState.value) {
                CastBayTheme {
                    timedComposition("screens.root") { Screens(window) }
                }
            }
        }
        com.weenas.castbay.util.Log.i(
            "CastBayStartup",
            "activity stage=setContent.returned elapsed=${SystemClock.elapsedRealtime() - activityStartedAt}ms"
        )
        val decor = window.decorView
        val observer = decor.viewTreeObserver
        observer.addOnPreDrawListener(object : android.view.ViewTreeObserver.OnPreDrawListener {
            override fun onPreDraw(): Boolean {
                if (firstPreDrawLogged) return true
                firstPreDrawLogged = true
                if (decor.viewTreeObserver.isAlive) decor.viewTreeObserver.removeOnPreDrawListener(this)
                com.weenas.castbay.util.Log.i(
                    "CastBayStartup",
                    "activity stage=first.preDraw elapsed=${SystemClock.elapsedRealtime() - activityStartedAt}ms"
                )
                return true
            }
        })
    }

    override fun onDestroy() {
        frameMetricsLogger?.close()
        frameMetricsLogger = null
        super.onDestroy()
    }
}

private const val SLOW_FRAME_NS = 50_000_000L

/** API-24-only frame diagnostics; instantiate only after checking the runtime API level. */
@androidx.annotation.RequiresApi(Build.VERSION_CODES.N)
private class FrameMetricsLogger(private val window: Window) : Closeable {
    private val thread = HandlerThread(
        "CastBayFrameMetrics",
        android.os.Process.THREAD_PRIORITY_BACKGROUND
    ).apply { start() }

    private val listener = Window.OnFrameMetricsAvailableListener { _, metrics, _ ->
        val totalNs = metrics.getMetric(FrameMetrics.TOTAL_DURATION)
        if (totalNs >= SLOW_FRAME_NS) {
            fun millis(metric: Int) = metrics.getMetric(metric) / 1_000_000.0
            com.weenas.castbay.util.Log.w(
                "CastBayFrame",
                "Slow UI frame total=${millis(FrameMetrics.TOTAL_DURATION)}ms " +
                    "layout=${millis(FrameMetrics.LAYOUT_MEASURE_DURATION)}ms " +
                    "draw=${millis(FrameMetrics.DRAW_DURATION)}ms " +
                    "sync=${millis(FrameMetrics.SYNC_DURATION)}ms " +
                    "command=${millis(FrameMetrics.COMMAND_ISSUE_DURATION)}ms " +
                    "swap=${millis(FrameMetrics.SWAP_BUFFERS_DURATION)}ms"
            )
        }
    }

    init {
        window.addOnFrameMetricsAvailableListener(listener, Handler(thread.looper))
    }

    override fun close() {
        window.removeOnFrameMetricsAvailableListener(listener)
        thread.quitSafely()
    }
}

@Composable
private fun Screens(window: Window) {
    // A phone is the sender, not the receiver: it gets an explanation, not the home screen.
    if (DeviceType.isPhone(LocalContext.current)) {
        PhoneNotSupportedScreen()
        return
    }
    // Saved, so recreating the activity for a new language stays in Settings.
    var currentScreen by rememberSaveable { mutableStateOf("mirror") }
    var settingsTab by rememberSaveable { mutableStateOf(SettingsTab.CONNECTION) }
    val viewModel: AirPlayViewModel = viewModel()

    val navigateTo by viewModel.navigateTo.collectAsState()
    val navigateBack by viewModel.navigateBack.collectAsState()
    // Diagnostics is opened from Settings or the error screen; Back returns to where it came from.
    var diagnosticsBack by rememberSaveable { mutableStateOf("settings") }

    LaunchedEffect(navigateTo) {
        navigateTo?.let {
            if (it == "diagnostics") diagnosticsBack = if (currentScreen == "mirror") "mirror" else "settings"
            currentScreen = it
            viewModel.onNavigateToConsumed()
        }
    }

    LaunchedEffect(navigateBack) {
        if (navigateBack) {
            currentScreen = "mirror"
            viewModel.onNavigateBackConsumed()
        }
    }

    // A cast that starts while Settings is open takes the screen, as on an Apple TV.
    // Only on the transition: opening Settings during a cast still works.
    val state by viewModel.state.collectAsState()
    val streaming = state.connectionState == com.weenas.castbay.service.AirPlayConnectionState.Streaming
    if (CastScreenPolicy.immersiveMirror(currentScreen, state.connectionState, state.streamInfo)) {
        ImmersiveMirror(window)
    }
    LaunchedEffect(streaming) {
        if (streaming) currentScreen = "mirror"
    }

    // The remote's Back key leaves Settings and Help for the home screen instead of closing the app.
    BackHandler(enabled = currentScreen != "mirror") {
        // Diagnostics and release notes opened from the About tab return to Settings.
        currentScreen = when (currentScreen) {
            "diagnostics" -> diagnosticsBack
            "changelog", "licenses" -> "settings"
            else -> "mirror"
        }
    }

    Box(modifier = Modifier.fillMaxSize().timedMeasure("screen.$currentScreen")) {
        when (currentScreen) {
            "mirror" -> timedComposition("screen.mirror") { MirrorScreen(viewModel = viewModel) }
            "settings" -> SettingsScreen(viewModel = viewModel, tab = settingsTab, onTabSelected = { settingsTab = it })
            "help" -> HelpScreen(viewModel = viewModel)
            "diagnostics" -> DiagnosticsScreen()
            "changelog" -> ChangelogScreen(viewModel = viewModel)
            "licenses" -> LicensesScreen()
        }
        val pairingPin by viewModel.pairingPin.collectAsState()
        PairingPinDialog(pairingPin, onDismiss = viewModel::dismissPairingPin)
        val deviceRequest by viewModel.deviceRequest.collectAsState()
        DeviceRequestDialog(deviceRequest, onAnswer = viewModel::answerDeviceRequest, onDismiss = viewModel::dismissDeviceRequest)
        if (BuildConfig.REMOTE_CAST_ENABLED) {
            val browserCastRequest by viewModel.browserCastRequest.collectAsState()
            BrowserCastRequestDialog(browserCastRequest, onAnswer = viewModel::answerBrowserCastRequest)
        }
    }
}

/**
 * A phone is the sender, not the receiver: instead of the home screen, it gets an
 * explanation that CastBay belongs on the TV.
 */
@Composable
private fun PhoneNotSupportedScreen() {
    Box(
        modifier = Modifier.fillMaxSize().padding(horizontal = 32.dp),
        contentAlignment = Alignment.Center
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(
                stringResource(R.string.phone_not_supported_title),
                fontSize = 28.sp, fontWeight = FontWeight.Bold, color = Color.White,
                textAlign = TextAlign.Center
            )
            Text(
                stringResource(R.string.phone_not_supported_body),
                fontSize = 16.sp, color = Color.White.copy(alpha = 0.85f),
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(top = 12.dp)
            )
        }
    }
}

/**
 * The keys a media session handles (as KeyEvent.isMediaSessionKey, which is Android 12+: before
 * that, calling it crashed on any key).
 */
private val MEDIA_KEYS = setOf(
    KeyEvent.KEYCODE_MEDIA_PLAY, KeyEvent.KEYCODE_MEDIA_PAUSE, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE,
    KeyEvent.KEYCODE_MUTE, KeyEvent.KEYCODE_HEADSETHOOK, KeyEvent.KEYCODE_MEDIA_STOP,
    KeyEvent.KEYCODE_MEDIA_NEXT, KeyEvent.KEYCODE_MEDIA_PREVIOUS, KeyEvent.KEYCODE_MEDIA_REWIND,
    KeyEvent.KEYCODE_MEDIA_RECORD, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD
)

/** Hide Android chrome for the mirror only. Leave transient swipe gestures to the OS. */
@Composable
private fun ImmersiveMirror(window: Window) {
    DisposableEffect(window) {
        val decor = window.decorView
        val controller = WindowCompat.getInsetsController(window, decor)
        val bars = WindowInsetsCompat.Type.statusBars() or WindowInsetsCompat.Type.navigationBars()
        val previousBehavior = controller.systemBarsBehavior
        fun enter() {
            controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            controller.hide(bars)
        }
        val focus = ViewTreeObserver.OnWindowFocusChangeListener { focused ->
            if (focused) enter()
        }
        decor.viewTreeObserver.addOnWindowFocusChangeListener(focus)
        enter()
        onDispose {
            val observer = decor.viewTreeObserver
            if (observer.isAlive) observer.removeOnWindowFocusChangeListener(focus)
            controller.systemBarsBehavior = previousBehavior
            controller.show(bars)
        }
    }
}
