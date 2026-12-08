package dev.ridehailing.mobile.presentation.driver.trip

import android.content.Context
import android.speech.tts.TextToSpeech
import java.util.Locale

/**
 * Small Android TTS wrapper for driver maneuver speech.
 *
 * The caller owns the lifecycle (DisposableEffect) and the mute decision. This
 * class only guarantees:
 * - Vietnamese is requested, with the device default as a fallback.
 * - A spoken [key] is never repeated, so one maneuver is voiced at most once
 *   even while its distance text keeps shrinking.
 * - Speech requested before engine initialization is deferred, not lost.
 */
internal class DriverTripVoiceGuidance(context: Context) {

    private data class Utterance(val key: String, val text: String)

    private var tts: TextToSpeech? = null
    private var ready = false
    private var released = false
    private var lastSpokenKey: String? = null
    private var pending: Utterance? = null

    init {
        tts = TextToSpeech(
            context.applicationContext,
            TextToSpeech.OnInitListener { status -> onInitialized(status) }
        )
    }

    fun speak(key: String, text: String) {
        if (released || key == lastSpokenKey) return
        lastSpokenKey = key
        val utterance = Utterance(key, text)
        if (!ready) {
            pending = utterance
            return
        }
        speakNow(utterance)
    }

    /** Stops the current utterance (mute or trip end) but keeps the spoken key. */
    fun stop() {
        pending = null
        tts?.stop()
    }

    fun release() {
        if (released) return
        released = true
        pending = null
        ready = false
        tts?.stop()
        tts?.shutdown()
        tts = null
    }

    private fun onInitialized(status: Int) {
        if (released) return
        ready = status == TextToSpeech.SUCCESS
        if (!ready) return
        val engine = tts ?: return
        val vietnamese = engine.setLanguage(Locale.forLanguageTag("vi-VN"))
        if (vietnamese == TextToSpeech.LANG_MISSING_DATA ||
            vietnamese == TextToSpeech.LANG_NOT_SUPPORTED
        ) {
            engine.setLanguage(Locale.getDefault())
        }
        pending?.let { utterance ->
            pending = null
            speakNow(utterance)
        }
    }

    private fun speakNow(utterance: Utterance) {
        tts?.speak(
            utterance.text,
            TextToSpeech.QUEUE_FLUSH,
            null,
            "driver-guidance-${utterance.key}"
        )
    }
}
