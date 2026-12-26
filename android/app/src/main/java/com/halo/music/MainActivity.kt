package com.halo.music

import android.Manifest
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutLinearInEasing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.core.graphics.createBitmap
import androidx.core.view.WindowCompat
import androidx.lifecycle.lifecycleScope
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.google.common.util.concurrent.ListenableFuture
import com.halo.music.glass.OilLens
import com.halo.music.library.rememberCoverColors
import com.halo.music.player.PlaybackService
import com.halo.music.ui.HaloTheme
import com.halo.music.ui.Label
import com.halo.music.ui.Nav
import com.halo.music.ui.Pill
import com.halo.music.ui.Root
import com.halo.music.ui.Type
import com.halo.music.ui.frameSeconds
import kotlin.math.roundToInt
import com.halo.music.ui.palette

class MainActivity : ComponentActivity() {
    private val nav by lazy { Nav(HaloApp.get().store.data.value.settings.startTab) }
    internal var allowed by mutableStateOf(false)
        private set
    private var refused by mutableStateOf(false)
    private var controller: ListenableFuture<MediaController>? = null

    private val audioPermission = if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_AUDIO else Manifest.permission.READ_EXTERNAL_STORAGE

    private val ask = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        checkAccess()
        refused = !allowed
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(navigationBarStyle = SystemBarStyle.auto(0, 0))
        if (Build.VERSION.SDK_INT >= 29) window.isNavigationBarContrastEnforced = false
        runCatching { com.halo.music.ui.AppIcon.tidy(this) }
        checkAccess()
        openFrom(intent)
        val intro = savedInstanceState == null && !nav.playerOpen
        setContent {
            val chosen by HaloApp.get().store.data.collectAsState()
            val level by HaloApp.get().performance.level.collectAsState()
            // Only what is drawn is eased; the listener's own choices stay as they are.
            val user = androidx.compose.runtime.remember(chosen, level) { if (chosen.settings.autoOptimise) chosen.copy(settings = chosen.settings.eased(level)) else chosen }
            LaunchedEffect(chosen.settings.autoOptimise) { HaloApp.get().performance.run { if (chosen.settings.autoOptimise) watch(this@MainActivity) else rest() } }
            val now by HaloApp.get().player.now.collectAsState()
            val look = user.settings.glass
            // The stain moves with the song, so it glides rather than jumps.
            val cover by rememberCoverColors(now.song)
            val stain by animateColorAsState(cover.vivid, tween(700))
            HaloTheme(user.settings, stain.takeIf { look.stain > 0f && now.song != null }, stain.takeIf { user.settings.coverAccent && now.song != null }) {
                LaunchedEffect(user.settings.theme) { styleBars(nav.playerOpen) }
                val view = androidx.compose.ui.platform.LocalView.current
                LaunchedEffect(user.settings.highRefresh, user.settings.refreshRate) { askForRate(user.settings, view) }
                if (allowed || user.settings.started && user.settings.online) Root(nav, user, chosen.settings, ::styleBars)
                else Welcome(refused, user.settings.started, onOnline = { HaloApp.get().store.settings { it.copy(started = true, online = true) } }) {
                    HaloApp.get().store.settings { it.copy(started = true, online = false) }
                    requestAccess()
                }
                if (intro && !user.settings.reduceMotion) Intro()
            }
        }
    }

    /** Asks the screen for a rate, straight away. Android may still lower it when the phone is hot or low on battery. */
    private fun askForRate(settings: com.halo.music.library.Settings, view: android.view.View) = runCatching {
        val modes = screenModes(this)
        val mode = if (!settings.highRefresh) null else modes.firstOrNull { it.refreshRate.roundToInt() == settings.refreshRate } ?: modes.maxByOrNull { it.refreshRate }
        window.attributes = window.attributes.apply { preferredDisplayModeId = mode?.modeId ?: 0 }
        if (Build.VERSION.SDK_INT >= 35) {
            window.setFrameRatePowerSavingsBalanced(mode == null)
            view.requestedFrameRate = mode?.refreshRate ?: android.view.View.REQUESTED_FRAME_RATE_CATEGORY_DEFAULT
        }
    }

    private fun checkAccess() {
        val now = ContextCompat.checkSelfPermission(this, audioPermission) == PackageManager.PERMISSION_GRANTED
        // Without access there is nothing to find, but the rest of the app waits to be told so.
        if (now && !allowed || !now && !HaloApp.get().library.catalog.value.loaded) HaloApp.get().library.refresh()
        allowed = now
    }

    internal fun requestAccess() {
        if (refused && !shouldShowRequestPermissionRationale(audioPermission)) {
            // Android stops asking after two refusals; only its own settings page can undo that.
            startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null)))
        } else {
            ask.launch(listOfNotNull(audioPermission, Manifest.permission.POST_NOTIFICATIONS.takeIf { Build.VERSION.SDK_INT >= 33 }).toTypedArray())
        }
    }

    /** The player is dark in both themes, so the clock over it has to be white. */
    private fun styleBars(playerOpen: Boolean) {
        val night = when (HaloApp.get().store.data.value.settings.theme) {
            1 -> false
            2 -> true
            else -> resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK == android.content.res.Configuration.UI_MODE_NIGHT_YES
        }
        WindowCompat.getInsetsController(window, window.decorView).apply {
            isAppearanceLightStatusBars = !night && !playerOpen
            isAppearanceLightNavigationBars = !night && !playerOpen
        }
    }

    private fun openFrom(intent: Intent?) {
        intent?.data?.takeIf { it.scheme == "appymusic" && it.host == "spotify" }?.let { answer ->
            intent.data = null
            lifecycleScope.launch {
                val said = try { HaloApp.get().spotify.finish(answer); "Spotify connected" } catch (e: Exception) { e.message ?: "Spotify sign-in failed" }
                android.widget.Toast.makeText(this@MainActivity, said, android.widget.Toast.LENGTH_LONG).show()
            }
        }
        // A playlist shared from another app, as its link with some words around it.
        if (intent?.action == Intent.ACTION_SEND) intent.getStringExtra(Intent.EXTRA_TEXT)?.take(2_000)?.let { text ->
            intent.action = Intent.ACTION_MAIN
            intent.removeExtra(Intent.EXTRA_TEXT)
            nav.open(com.halo.music.ui.Route.LinkPage(text))
        }
        if (intent?.getBooleanExtra(OPEN_PLAYER, false) == true) nav.playerOpen = true
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        openFrom(intent)
    }

    override fun onStart() {
        super.onStart()
        checkAccess()
        if (HaloApp.get().store.data.value.settings.autoOptimise) HaloApp.get().performance.watch(this)
        HaloApp.get().store.data.value.settings.let { if (it.online && it.updateCheck && it.started || it.online && it.updateCheck && allowed) HaloApp.get().updates.glance() }
        // Connecting is what starts the playback service and its notification.
        controller = MediaController.Builder(this, SessionToken(this, ComponentName(this, PlaybackService::class.java))).buildAsync()
    }

    override fun onStop() {
        controller?.let(MediaController::releaseFuture)
        controller = null
        HaloApp.get().performance.rest()
        HaloApp.get().player.savePlace()
        super.onStop()
    }

    companion object { const val OPEN_PLAYER = "open_player" }
}

@Composable
private fun Welcome(refused: Boolean, local: Boolean, onOnline: () -> Unit, onLocal: () -> Unit) {
    Column(Modifier.fillMaxSize().background(palette.page).padding(36.dp), androidx.compose.foundation.layout.Arrangement.Center, Alignment.CenterHorizontally) {
        Image(remember { logo(480) }.asImageBitmap(), null, Modifier.size(150.dp))
        Label(if (local) "Your music, offline" else "All your music", Type.Hero, align = TextAlign.Center, lines = 2)
        Spacer(Modifier.height(12.dp))
        Label(
            if (refused) "Appy Music can't see your songs without access to music and audio. You can turn it on in Settings."
            else "Play anything from YouTube Music, or keep to the songs already on this phone. You can change this later in Settings.",
            Type.Body, palette.dim, lines = 6, align = TextAlign.Center,
        )
        Spacer(Modifier.height(30.dp))
        Pill("Start With YouTube Music", null, color = Color.White, background = palette.accent, onClick = onOnline)
        Spacer(Modifier.height(12.dp))
        Pill(if (refused) "Open Settings" else "Local Music Only", null, color = palette.text, onClick = onLocal)
    }
}

/** The icon surfaces through a lens of oil, the name rises beside it, and both sweep past into the app. */
@Composable
private fun Intro() {
    var done by remember { mutableStateOf(false) }
    if (done) return
    val spread = remember { Animatable(0f) }
    val name = remember { Animatable(0f) }
    val leave = remember { Animatable(0f) }
    LaunchedEffect(Unit) {
        // Nothing moves until the first frames are really on screen; a cold start drops several.
        repeat(3) { androidx.compose.runtime.withFrameNanos { } }
        launch { delay(480); name.animateTo(1f, spring(0.72f, 210f)) }
        spread.animateTo(1f, tween(1_000, easing = FastOutSlowInEasing))
        delay(260)
        leave.animateTo(1f, tween(380, easing = FastOutLinearInEasing))
        done = true
    }
    val icon = remember { com.halo.music.ui.AppIcon.current(HaloApp.get()) }
    val picture = remember { tile(icon, 600) }
    Box(Modifier.fillMaxSize().graphicsLayer { alpha = 1f - leave.value }.background(Color.Black), Alignment.Center) {
        Column(Modifier.graphicsLayer { val s = 1f + leave.value * 1.6f; scaleX = s; scaleY = s }, horizontalAlignment = Alignment.CenterHorizontally) {
            val shape = com.kyant.shapes.RoundedRectangle(34.dp)
            if (Build.VERSION.SDK_INT >= 33) {
                val black = remember { createBitmap(600, 600).apply { eraseColor(android.graphics.Color.BLACK) } }
                val time = frameSeconds()
                OilLens(black, picture, { spread.value }, { time.value }, Modifier.size(148.dp).clip(shape))
            } else {
                Image(picture.asImageBitmap(), null, Modifier.size(148.dp).graphicsLayer { alpha = spread.value; val s = 0.7f + 0.3f * spread.value; scaleX = s; scaleY = s }.clip(shape))
            }
            Spacer(Modifier.height(26.dp))
            Label("Appy Music", Type.Hero, Color.White, Modifier.graphicsLayer { alpha = name.value.coerceIn(0f, 1f); translationY = (1 - name.value) * 40.dp.toPx() })
        }
    }
}

/** An icon as launchers show it: the middle two thirds of both layers. */
private fun tile(icon: com.halo.music.ui.AppIcon, px: Int): Bitmap = createBitmap(px, px).also { bitmap ->
    val canvas = Canvas(bitmap)
    listOf(icon.background, icon.foreground).forEach { id ->
        ContextCompat.getDrawable(HaloApp.get(), id)!!.apply { setBounds(-px / 4, -px / 4, px * 5 / 4, px * 5 / 4) }.draw(canvas)
    }
}

private fun logo(px: Int): Bitmap = createBitmap(px, px).also { bitmap ->
    ContextCompat.getDrawable(HaloApp.get(), R.drawable.icon_midnight_fg)!!.apply { setBounds(0, 0, px, px) }.draw(Canvas(bitmap))
}

/** What the screen can run at without changing its resolution. */
internal fun screenModes(activity: android.app.Activity): List<android.view.Display.Mode> {
    @Suppress("DEPRECATION") val screen = activity.windowManager.defaultDisplay
    return screen.supportedModes.filter { it.physicalWidth == screen.mode.physicalWidth }
}
