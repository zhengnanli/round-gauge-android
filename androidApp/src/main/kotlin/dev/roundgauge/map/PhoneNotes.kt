package dev.roundgauge.map

import android.app.Notification
import android.content.ComponentName
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import dev.roundgauge.link.Note

/**
 * Shows the song and a call that rings on the gauge. Android starts it only when the user allows it in the settings.
 * Of all notifications it looks at calls only, and nothing is kept.
 */
class PhoneNotes : NotificationListenerService() {
    private var players = listOf<MediaController>()
    private var song: Pair<String, String?>? = null
    private var call: String? = null

    private val changed = object : MediaController.Callback() {
        override fun onMetadataChanged(m: MediaMetadata?) = showSong()
        override fun onPlaybackStateChanged(s: PlaybackState?) = showSong()
    }
    private val sessions = MediaSessionManager.OnActiveSessionsChangedListener { follow(it.orEmpty()) }
    private val manager get() = getSystemService(MediaSessionManager::class.java)

    override fun onListenerConnected() {
        val me = ComponentName(this, PhoneNotes::class.java)
        manager.addOnActiveSessionsChangedListener(sessions, me)
        follow(manager.getActiveSessions(me))
    }

    override fun onListenerDisconnected() {
        manager.removeOnActiveSessionsChangedListener(sessions)
        follow(emptyList())
    }

    private fun follow(now: List<MediaController>) {
        players.forEach { it.unregisterCallback(changed) }
        players = now
        players.forEach { it.registerCallback(changed) }
        showSong()
    }

    private fun showSong() {
        val model = Phone.now?.model ?: return
        val m = players.firstOrNull { it.metadata != null && it.playbackState?.state == PlaybackState.STATE_PLAYING }?.metadata ?: return
        val now = (m.getString(MediaMetadata.METADATA_KEY_TITLE) ?: return) to m.getString(MediaMetadata.METADATA_KEY_ARTIST)
        if (now == song) return
        song = now
        model.note(Note.MUSIC, now.first, now.second ?: "")
    }

    override fun onNotificationPosted(n: StatusBarNotification) {
        val a = n.notification
        val model = Phone.now?.model ?: return
        if (a.category != Notification.CATEGORY_CALL) return
        // Ringing: Android marks it, or it may cover the screen
        val type = a.extras.getInt(Notification.EXTRA_CALL_TYPE, 0)
        val rings = type == 1 || type == 0 && a.fullScreenIntent != null
        if (rings && n.key != call) {
            call = n.key
            model.note(Note.CALL, "Call", a.extras.getCharSequence(Notification.EXTRA_TITLE)?.toString() ?: "")
        } else if (!rings && n.key == call) ended()
    }

    override fun onNotificationRemoved(n: StatusBarNotification) { if (n.key == call) ended() }

    private fun ended() {
        call = null
        Phone.now?.model?.note(Note.CALL, "", "")
    }
}
