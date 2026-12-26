package com.halo.music

import android.app.Activity
import android.app.ActivityManager
import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.view.FrameMetrics
import android.view.Window
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Decides how far to step down from what is being measured. Apart from Android so it can be tested.
 * A step down needs two bad stretches in a row; a step back up needs a long good run, and a level that
 * has already proved too much is not tried again until the app is next opened.
 */
class Easing(start: Int, private val floor: Int = 0) {
    var level = start.coerceIn(floor, MOST)
        private set
    private var bad = 0
    private var good = 0
    private var tooMuch = -1

    /** One stretch of [frames] drawn, [late] of them after their deadline. Gives back whether the level moved. */
    fun stretch(frames: Int, late: Int): Boolean {
        if (frames <= 0) return false
        val share = late.toFloat() / frames
        when {
            share > 0.25f -> { bad++; good = 0 }
            share < 0.05f -> { good++; bad = 0 }
            else -> { bad = 0; good = 0 }
        }
        if (bad >= 2 && level < MOST) { tooMuch = maxOf(tooMuch, level); level++; bad = 0; good = 0; return true }
        if (good >= 12 && level > floor && level - 1 > tooMuch) { level--; good = 0; return true }
        return false
    }

    companion object { const val MOST = 3 }
}

/** Auto Optimise: watches real frames, and says how many effects this phone can afford right now. */
class Performance(private val context: Context) {
    private val kept = context.getSharedPreferences("performance", Context.MODE_PRIVATE)
    private val easing = Easing(kept.getInt("level", guess()))
    private val _level = MutableStateFlow(easing.level)
    /** 0 everything the listener chose, up to 3 for the least. */
    val level: StateFlow<Int> = _level

    /** Somewhere sensible to begin, before anything has been measured. */
    private fun guess(): Int {
        if (Build.VERSION.SDK_INT >= 31 && Build.VERSION.MEDIA_PERFORMANCE_CLASS >= 31) return 0
        val manager = context.getSystemService(ActivityManager::class.java)
        val memory = ActivityManager.MemoryInfo().also(manager::getMemoryInfo).totalMem / 1e9
        return when {
            manager.isLowRamDevice || memory < 3.2 -> 3
            Build.SUPPORTED_64_BIT_ABIS.isEmpty() || memory < 5.0 -> 2
            memory < 7.0 -> 1
            else -> 0
        }
    }

    private var watching: Pair<Window, Window.OnFrameMetricsAvailableListener>? = null

    fun watch(activity: Activity) {
        if (watching != null) return
        val thread = HandlerThread("frames").apply { start() }
        val from = SystemClock.elapsedRealtime() + SETTLE
        var frames = 0
        var late = 0
        var last = 0L
        @Suppress("DEPRECATION") val budget = (1.6e9 / activity.windowManager.defaultDisplay.refreshRate.coerceAtLeast(60f)).toLong()
        val listener = Window.OnFrameMetricsAvailableListener { _, metrics, dropped ->
            val now = SystemClock.elapsedRealtime()
            // Opening the app, and the first frame of a window, are slow on every phone and say nothing.
            if (now < from || metrics.getMetric(FrameMetrics.FIRST_DRAW_FRAME) == 1L) return@OnFrameMetricsAvailableListener
            // A gap means nothing was moving: frames on either side do not belong to one stretch.
            if (now - last > 1_500) { frames = 0; late = 0 }
            last = now
            val limit = if (Build.VERSION.SDK_INT >= 31) maxOf(metrics.getMetric(FrameMetrics.DEADLINE), budget / 2) else budget
            frames += 1 + dropped
            if (metrics.getMetric(FrameMetrics.TOTAL_DURATION) > limit) late++
            if (frames >= STRETCH) {
                if (easing.stretch(frames, late)) { _level.value = easing.level; kept.edit().putInt("level", easing.level).apply() }
                frames = 0; late = 0
            }
        }
        activity.window.addOnFrameMetricsAvailableListener(listener, Handler(thread.looper))
        watching = activity.window to listener
        stop = { thread.quitSafely() }
    }

    private var stop: () -> Unit = {}

    fun rest() {
        watching?.let { (window, listener) -> runCatching { window.removeOnFrameMetricsAvailableListener(listener) } }
        watching = null
        stop()
    }

    companion object {
        private const val SETTLE = 5_000L
        private const val STRETCH = 90
        val NAMES = listOf("Everything on", "Soft blurs off", "Moving backgrounds off", "Lightest")
    }
}
