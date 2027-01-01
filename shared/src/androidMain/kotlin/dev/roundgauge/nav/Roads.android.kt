package dev.roundgauge.nav

import android.content.Context
import com.valhalla.valhalla.Valhalla
import com.valhalla.valhalla.config.ValhallaConfigFactory
import dev.roundgauge.log

class AndroidRoads(private val context: Context) : Roads {
    private val engines = mutableMapOf<String, Valhalla>()
    private fun engine(file: String) = engines.getOrPut(file) { Valhalla(context, ValhallaConfigFactory.usingTileExtract(file, null)) }
    override fun route(file: String, question: String) = tried { engine(file).routeRaw(question) }
    override fun trace(file: String, question: String) = tried { engine(file).traceAttributesRaw(question) }
    private fun tried(what: () -> String) = runCatching(what).onFailure { log("Valhalla: ${it.message}") }.getOrNull()
    override fun close() {
        engines.values.forEach { it.close() }
        engines.clear()
    }
}
