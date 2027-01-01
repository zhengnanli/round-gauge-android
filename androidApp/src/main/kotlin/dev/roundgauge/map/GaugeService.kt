package dev.roundgauge.map

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.drawable.Icon
import androidx.compose.runtime.snapshotFlow
import dev.roundgauge.Model
import dev.roundgauge.nav.Route
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/** Lets the app follow the car and hold the gauge while the phone is locked. Its note shows the next turn */
class GaugeService : Service() {
    private val scope = MainScope()

    override fun onBind(i: Intent?) = null

    override fun onCreate() {
        val notes = getSystemService(NotificationManager::class.java)
        notes.createNotificationChannel(NotificationChannel(CHANNEL, "Gauge link", NotificationManager.IMPORTANCE_LOW))
        val model = Phone.open().model
        startForeground(1, note(words(model)), ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION or ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
        scope.launch { snapshotFlow { words(model) }.collect { notes.notify(1, note(it)) } } // only when it has changed: each one wakes other processes
    }

    override fun onStartCommand(i: Intent?, flags: Int, id: Int): Int {
        if (i?.action == STOP) stopSelf()
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        scope.cancel()
        Phone.close()
    }

    /** Title and text */
    private fun words(m: Model): Pair<String, String> {
        val n = m.navigator
        n.beat
        val r = n.route
        return if (r == null || n.preview) "Round Gauge" to m.link.state else "${Route.distance(r.toStep, m.miles)}  ${r.instruction}" to (n.goal?.name ?: "")
    }

    private fun note(words: Pair<String, String>): Notification {
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val stop = PendingIntent.getService(this, 1, Intent(this, GaugeService::class.java).setAction(STOP), PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(this, CHANNEL).setSmallIcon(R.drawable.arrow).setContentTitle(words.first).setContentText(words.second)
            .setContentIntent(open).setOngoing(true).addAction(Notification.Action.Builder(null as Icon?, "Stop", stop).build()).build()
    }

    private companion object {
        const val CHANNEL = "run"
        const val STOP = "stop"
    }
}
