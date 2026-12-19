package com.sosbeacon.evai

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import java.util.Locale

/**
 * In-app voice input: listens inside EV AI (the core shows LISTENING, the words appear in the input box as you speak) instead of
 * opening Google's full-screen "Speak now" window. Uses the phone's own speech service; call everything on the main thread.
 */
object VoiceInput {
    private var rec: SpeechRecognizer? = null

    fun start(ctx: Context, onPartial: (String) -> Unit, onResult: (String) -> Unit, onError: (String) -> Unit) {
        stop()
        WakeService.pause(true)
        val app = ctx.applicationContext
        if (!SpeechRecognizer.isRecognitionAvailable(app)) { onError("Voice input isn't available on this phone."); return }
        val r = SpeechRecognizer.createSpeechRecognizer(app)
        rec = r
        r.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) {}
            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(rmsdB: Float) {}
            override fun onBufferReceived(buffer: ByteArray?) {}
            override fun onEndOfSpeech() {}
            override fun onEvent(eventType: Int, params: Bundle?) {}
            override fun onPartialResults(partialResults: Bundle?) {
                partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.let(onPartial)
            }
            override fun onResults(results: Bundle?) {
                finish()
                onResult(results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty())
            }
            override fun onError(error: Int) {
                finish()
                when (error) {
                    SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> onResult("")   // nothing said: just stop quietly
                    SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> onError("EV AI needs the microphone permission for voice input.")
                    SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> onError("Voice input needs an internet connection.")
                    SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> onError("The speech service is busy. Try again in a moment.")
                    else -> onError("Couldn't hear that. Try again.")
                }
            }
        })
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            .putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, app.packageName)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE, Locale.getDefault().toLanguageTag())
        try { r.startListening(intent) } catch (e: Exception) { finish(); onError("Voice input couldn't start.") }
    }

    private fun finish() { try { rec?.destroy() } catch (_: Exception) {}; rec = null; WakeService.pause(false) }

    /** Stops listening; the words heard so far are still delivered as a result. */
    fun stop() { try { rec?.stopListening() } catch (_: Exception) {} }

    fun cancel() { try { rec?.cancel() } catch (_: Exception) {}; finish() }
}
