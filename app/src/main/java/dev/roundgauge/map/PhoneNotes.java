package dev.roundgauge.map;

import android.app.Notification;
import android.content.ComponentName;
import android.media.MediaMetadata;
import android.media.session.MediaController;
import android.media.session.MediaSessionManager;
import android.media.session.PlaybackState;
import android.os.Bundle;
import android.service.notification.NotificationListenerService;
import android.service.notification.StatusBarNotification;
import java.util.ArrayList;
import java.util.List;

/**
 * Shows the song and a call that rings on the gauge. Android starts it only when the user allows it in the settings.
 * Of all notifications it looks at calls only, and nothing is kept.
 */
public class PhoneNotes extends NotificationListenerService {
    private final List<MediaController> players = new ArrayList<>();
    private String song = "", call;

    private final MediaController.Callback changed = new MediaController.Callback() {
        @Override public void onMetadataChanged(MediaMetadata m) { showSong(); }
        @Override public void onPlaybackStateChanged(PlaybackState s) { showSong(); }
    };
    private final MediaSessionManager.OnActiveSessionsChangedListener sessions = this::follow;

    static ComponentName name(android.content.Context c) { return new ComponentName(c, PhoneNotes.class); }

    @Override public void onListenerConnected() {
        MediaSessionManager m = getSystemService(MediaSessionManager.class);
        m.addOnActiveSessionsChangedListener(sessions, name(this));
        follow(m.getActiveSessions(name(this)));
    }

    @Override public void onListenerDisconnected() {
        getSystemService(MediaSessionManager.class).removeOnActiveSessionsChangedListener(sessions);
        follow(null);
    }

    private void follow(List<MediaController> now) {
        for (MediaController c : players) c.unregisterCallback(changed);
        players.clear();
        if (now != null) players.addAll(now);
        for (MediaController c : players) c.registerCallback(changed);
        showSong();
    }

    private void showSong() {
        GaugeService s = GaugeService.running;
        if (s == null) return;
        for (MediaController c : players) {
            MediaMetadata m = c.getMetadata();
            PlaybackState p = c.getPlaybackState();
            if (m == null || p == null || p.getState() != PlaybackState.STATE_PLAYING) continue;
            String title = m.getString(MediaMetadata.METADATA_KEY_TITLE), artist = m.getString(MediaMetadata.METADATA_KEY_ARTIST), now = title + "\n" + artist;
            if (title == null || now.equals(song)) return;
            song = now;
            s.note(GaugeService.MUSIC, title, artist == null ? "" : artist);
            return;
        }
    }

    @Override public void onNotificationPosted(StatusBarNotification n) {
        Notification a = n.getNotification();
        GaugeService s = GaugeService.running;
        if (s == null || !Notification.CATEGORY_CALL.equals(a.category)) return;
        Bundle e = a.extras;
        // Ringing: Android marks it, or it may cover the screen
        boolean rings = e.getInt(Notification.EXTRA_CALL_TYPE, 0) == 1 || e.getInt(Notification.EXTRA_CALL_TYPE, 0) == 0 && a.fullScreenIntent != null;
        CharSequence who = e.getCharSequence(Notification.EXTRA_TITLE);
        if (rings && !n.getKey().equals(call)) { call = n.getKey(); s.note(GaugeService.CALL, "Call", who == null ? "" : who.toString()); }
        else if (!rings && n.getKey().equals(call)) ended();
    }

    @Override public void onNotificationRemoved(StatusBarNotification n) { if (n.getKey().equals(call)) ended(); }

    private void ended() {
        call = null;
        GaugeService s = GaugeService.running;
        if (s != null) s.note(GaugeService.CALL, "", "");
    }
}
