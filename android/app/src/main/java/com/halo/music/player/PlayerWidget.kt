package com.halo.music.player

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.view.View
import android.widget.RemoteViews
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.halo.music.HaloApp
import com.halo.music.MainActivity
import com.halo.music.R
import com.halo.music.library.Artwork
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** The song that is playing, on the home screen. */
class PlayerWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) = later { draw(context) }

    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action
        if (action != TOGGLE && action != NEXT && action != BACK) return super.onReceive(context, intent)
        later {
            val player = HaloApp.get().player
            // The app may only just have been started by this tap, with its queue still on the way.
            withTimeoutOrNull(4_000) { player.now.first { it.song != null } } ?: return@later
            // Through the service, so the music has something to keep it alive.
            val asked = MediaController.Builder(context.applicationContext, SessionToken(context, ComponentName(context, PlaybackService::class.java))).buildAsync()
            withTimeoutOrNull(4_000) { while (!asked.isDone) kotlinx.coroutines.delay(30) }
            when (action) { NEXT -> player.next(); BACK -> player.previous(); else -> if (asked.isDone) runCatching { asked.get().run { if (playWhenReady) pause() else play() } } }
            kotlinx.coroutines.delay(800)
            MediaController.releaseFuture(asked)
        }
    }

    private fun later(work: suspend () -> Unit) {
        val pending = goAsync()
        CoroutineScope(Dispatchers.Main).launch { try { work() } finally { pending.finish() } }
    }

    companion object {
        private const val TOGGLE = "com.appy.music.TOGGLE"
        private const val NEXT = "com.appy.music.NEXT"
        private const val BACK = "com.appy.music.BACK"

        suspend fun draw(context: Context) {
            val manager = AppWidgetManager.getInstance(context)
            val me = ComponentName(context, PlayerWidget::class.java)
            if (manager.getAppWidgetIds(me).isEmpty()) return
            val now = HaloApp.get().player.now.value
            fun press(action: String) = PendingIntent.getBroadcast(context, action.hashCode(), Intent(context, PlayerWidget::class.java).setAction(action), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            val views = RemoteViews(context.packageName, R.layout.widget_player)
            views.setTextViewText(R.id.widget_title, now.song?.title ?: "Appy Music")
            views.setTextViewText(R.id.widget_artist, now.song?.artist ?: "Nothing playing")
            views.setImageViewResource(R.id.widget_toggle, if (now.playing) R.drawable.widget_pause else R.drawable.widget_play)
            views.setContentDescription(R.id.widget_toggle, if (now.playing) "Pause" else "Play")
            views.setOnClickPendingIntent(R.id.widget_toggle, press(TOGGLE))
            views.setOnClickPendingIntent(R.id.widget_next, press(NEXT))
            views.setOnClickPendingIntent(R.id.widget_back, press(BACK))
            views.setOnClickPendingIntent(R.id.widget_root, PendingIntent.getActivity(context, 7, Intent(context, MainActivity::class.java).putExtra(MainActivity.OPEN_PLAYER, true), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
            // A widget cannot be handed a picture that lives on the graphics chip.
            val cover = HaloApp.get().artwork.load(now.song, Artwork.THUMB)?.let { runCatching { it.copy(Bitmap.Config.ARGB_8888, false) }.getOrNull() }
            if (cover != null) views.setImageViewBitmap(R.id.widget_cover, cover) else views.setImageViewResource(R.id.widget_cover, R.drawable.ic_note)
            views.setViewVisibility(R.id.widget_cover, View.VISIBLE)
            manager.updateAppWidget(me, views)
        }
    }
}
