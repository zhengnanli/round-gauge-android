package dev.roundgauge.map

import android.app.Application
import android.content.Context
import android.os.Build
import android.provider.Settings
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.roundgauge.AndroidLocator
import dev.roundgauge.AndroidVoice
import dev.roundgauge.Internet
import dev.roundgauge.Model
import dev.roundgauge.context
import dev.roundgauge.link.AndroidRadio
import dev.roundgauge.nav.AndroidRoads
import dev.roundgauge.nav.Route
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import okhttp3.Dispatcher
import okhttp3.OkHttpClient
import org.maplibre.android.MapLibre
import org.maplibre.android.module.http.HttpRequestUtil
import org.maplibre.android.offline.OfflineManager

class RoundGauge : Application() {
    override fun onCreate() {
        super.onCreate()
        context = this
    }
}

/** What the shared code needs from the phone. The screen, the service and PhoneNotes use the same model */
class Phone private constructor(private val app: Context, scope: CoroutineScope) : Model.Phone {
    override val name = Settings.Global.getString(app.contentResolver, Settings.Global.DEVICE_NAME)?.takeIf { it.matches(Regex("[ -~]+")) } ?: Build.MODEL // the gauge has ASCII letters only
    override val width get() = app.resources.configuration.smallestScreenWidthDp.toDouble()
    override val radio = AndroidRadio(app)
    override val locator = AndroidLocator(app)
    override val voice = AndroidVoice(app)
    override val roads = AndroidRoads(app)
    val model = Model(this, scope)
    val watch = WatchLink(app, model)

    override fun turn(route: Route?, goal: String, model: Model) = watch.drive(route.takeIf { !model.navigator.preview })

    private fun close() {
        watch.close()
        model.close()
        locator.stop()
        voice.close()
        roads.close()
    }

    companion object {
        var now by mutableStateOf<Phone?>(null); private set // null: it is stopped
        private var scope = MainScope()

        fun open(): Phone = now ?: run {
            if (!guarded) guardMap()
            scope = MainScope()
            Phone(context, scope).also { now = it; it.model.open() }
        }

        fun close() {
            now?.close()
            now = null
            scope.cancel()
        }

        private var guarded = false

        /** MapLibre loads squares by itself: they follow the rule of the driver too, and stand in the list of what was sent */
        private fun guardMap() {
            guarded = true
            MapLibre.getInstance(context)
            OfflineManager.getInstance(context).setMaximumAmbientCacheSize(500L shl 20, null) // what was seen once stays
            HttpRequestUtil.setOkHttpClient(OkHttpClient.Builder().dispatcher(Dispatcher().apply { maxRequestsPerHost = 20 }).addInterceptor { chain ->
                if (!Internet.allowsMap) throw Internet.Off()
                val url = chain.request().url
                Internet.note(url.host, "Map squares on the screen", Internet.place(url.encodedPath))
                chain.proceed(chain.request().newBuilder().header("User-Agent", Internet.AGENT).build())
            }.build())
        }
    }
}
