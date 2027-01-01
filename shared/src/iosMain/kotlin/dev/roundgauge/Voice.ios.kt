package dev.roundgauge

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.ObjCSignatureOverride
import platform.AVFAudio.*
import platform.darwin.NSObject
import platform.darwin.dispatch_async
import platform.darwin.dispatch_get_main_queue

@OptIn(ExperimentalForeignApi::class)
class AppleVoice : Voice {
    private val speech = AVSpeechSynthesizer()
    private val session = AVAudioSession.sharedInstance()
    private val delegate = Delegate() // the synthesizer keeps only a weak reference

    override var mute = false
        set(value) { field = value; if (value) silence() }

    init {
        speech.delegate = delegate
        session.setCategory(AVAudioSessionCategoryPlayback, AVAudioSessionModeVoicePrompt, AVAudioSessionCategoryOptionDuckOthers or AVAudioSessionCategoryOptionInterruptSpokenAudioAndMixWithOthers, null)
    }

    override fun say(text: String) {
        if (mute || text.isEmpty()) return
        speech.stopSpeakingAtBoundary(AVSpeechBoundary.AVSpeechBoundaryImmediate)
        if (!session.setActive(true, null)) log("Voice: iOS does not let the app speak now")
        speech.speakUtterance(AVSpeechUtterance(string = text).apply { voice = AVSpeechSynthesisVoice.voiceWithLanguage("en-US") })
    }

    override fun silence() { speech.stopSpeakingAtBoundary(AVSpeechBoundary.AVSpeechBoundaryImmediate) }

    private fun rest() = dispatch_async(dispatch_get_main_queue()) { // a new sentence may have begun
        if (!speech.speaking) session.setActive(false, AVAudioSessionSetActiveOptionNotifyOthersOnDeactivation, null)
    }

    private inner class Delegate : NSObject(), AVSpeechSynthesizerDelegateProtocol {
        @ObjCSignatureOverride override fun speechSynthesizer(synthesizer: AVSpeechSynthesizer, didFinishSpeechUtterance: AVSpeechUtterance) = rest()
        @ObjCSignatureOverride override fun speechSynthesizer(synthesizer: AVSpeechSynthesizer, didCancelSpeechUtterance: AVSpeechUtterance) = rest()
    }
}
