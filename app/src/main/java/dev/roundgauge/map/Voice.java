package dev.roundgauge.map;

import android.content.Context;
import android.media.AudioAttributes;
import android.media.AudioFocusRequest;
import android.media.AudioManager;
import android.speech.tts.TextToSpeech;
import android.speech.tts.UtteranceProgressListener;
import java.util.Locale;

/** Says the turns. Music gets quieter meanwhile. */
final class Voice {
    private final AudioManager audio;
    private final AudioFocusRequest focus;
    private final TextToSpeech speech;
    private volatile boolean ready;
    private String waiting; // said before the voice was ready
    volatile boolean mute;

    Voice(Context c) {
        audio = c.getSystemService(AudioManager.class);
        AudioAttributes kind = new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build();
        focus = new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK).setAudioAttributes(kind).build();
        speech = new TextToSpeech(c, this::started);
        speech.setAudioAttributes(kind);
        speech.setOnUtteranceProgressListener(new UtteranceProgressListener() {
            @Override public void onStart(String id) { }
            @Override public void onDone(String id) { if (!speech.isSpeaking()) audio.abandonAudioFocusRequest(focus); }
            @Override public void onError(String id) { audio.abandonAudioFocusRequest(focus); }
        });
    }

    private synchronized void started(int status) {
        if (status != TextToSpeech.SUCCESS) return;
        ready = speech.setLanguage(Locale.US) >= TextToSpeech.LANG_AVAILABLE;
        if (waiting != null) say(waiting);
        waiting = null;
    }

    synchronized void say(String text) {
        if (mute) return;
        if (!ready) { waiting = text; return; }
        audio.requestAudioFocus(focus);
        speech.speak(text, TextToSpeech.QUEUE_FLUSH, null, "turn");
    }

    void silence() { speech.stop(); audio.abandonAudioFocusRequest(focus); }
    void close() { silence(); speech.shutdown(); }
}
