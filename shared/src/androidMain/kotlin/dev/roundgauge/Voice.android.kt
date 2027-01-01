package dev.roundgauge

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import java.util.Locale

class AndroidVoice(context: Context) : Voice {
    private val audio = context.getSystemService(AudioManager::class.java)
    private val kind = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()
    private val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK).setAudioAttributes(kind).build()
    private val speech: TextToSpeech = TextToSpeech(context, ::started)
    private var ready = false
    private var waiting: String? = null // said before the voice was ready

    override var mute = false
        set(value) { field = value; if (value) silence() }

    init {
        speech.setAudioAttributes(kind)
        speech.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(id: String) {}
            override fun onDone(id: String) { if (!speech.isSpeaking) audio.abandonAudioFocusRequest(focus) }
            @Deprecated("Android calls it still") override fun onError(id: String) { audio.abandonAudioFocusRequest(focus) }
        })
    }

    private fun started(status: Int) { // on the main thread
        if (status != TextToSpeech.SUCCESS) return
        ready = speech.setLanguage(Locale.US) >= TextToSpeech.LANG_AVAILABLE
        waiting?.let(::say)
        waiting = null
    }

    override fun say(text: String) {
        if (mute || text.isEmpty()) return
        if (!ready) { waiting = text; return }
        audio.requestAudioFocus(focus)
        speech.speak(text, TextToSpeech.QUEUE_FLUSH, null, "turn")
    }

    override fun silence() {
        waiting = null
        speech.stop()
        audio.abandonAudioFocusRequest(focus)
    }

    fun close() { silence(); speech.shutdown() }
}
