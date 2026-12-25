package com.halo.music.player

import android.app.PendingIntent
import android.content.Intent
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.DefaultMediaNotificationProvider
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import com.halo.music.HaloApp
import com.halo.music.MainActivity
import com.halo.music.R

/** Keeps the music going with the app away, and puts it on the lock screen. */
class PlaybackService : MediaSessionService() {
    private var session: MediaSession? = null

    @OptIn(UnstableApi::class)
    override fun onCreate() {
        super.onCreate()
        setMediaNotificationProvider(
            DefaultMediaNotificationProvider.Builder(this).build().apply { setSmallIcon(R.drawable.ic_note) },
        )
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java).putExtra(MainActivity.OPEN_PLAYER, true),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        session = MediaSession.Builder(this, HaloApp.get().player).setSessionActivity(open).build()
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo) = session

    override fun onTaskRemoved(rootIntent: Intent?) {
        val app = HaloApp.get()
        app.player.savePlace()
        app.store.flush()
        if (app.store.data.value.settings.stopWithApp) app.player.pause()
        if (!app.player.now.value.playing) stopSelf()
    }

    override fun onDestroy() {
        // The player outlives the service: it belongs to the app.
        session?.release()
        session = null
        super.onDestroy()
    }
}
