package dev.roundgauge.nav

/** Valhalla on the phone. Only one thread at a time calls it. Each question and answer is JSON. null: no way, or an error.
 * On the iPhone this is in Swift, whose errors cannot pass into Kotlin */
interface Roads {
    /** file: a routes.tar */
    fun route(file: String, question: String): String?
    fun trace(file: String, question: String): String?
    fun close()
}
