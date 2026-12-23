package com.sosbeacon.evai

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import org.json.JSONObject
import org.vosk.Recognizer
import java.util.Locale

/**
 * In-app voice input: listens inside EV AI (the core shows LISTENING, the words appear in the input box as you speak) instead of
 * opening Google's full-screen "Speak now" window. By default it uses the offline engine, which makes no sound; the phone's own speech
 * service (more accurate, but it plays a "ding") is used when the offline engine is not installed or you chose it in Settings, Voice.
 * Call everything on the main thread.
 */
object VoiceInput {
    private var rec: SpeechRecognizer? = null
    private val main = Handler(Looper.getMainLooper())
    @Volatile private var offStop = false      // stop(): finish and deliver what was heard
    @Volatile private var offCancel = false    // cancel(): finish and deliver nothing
    @Volatile private var offRunning = false
    private val sess = java.util.concurrent.atomic.AtomicInteger()     // each offline session has a number; an older one stops and says nothing

    private fun useOffline(app: Context) = Prefs.micEngine == "offline" && !WakeService.offlineBroken && VoskModelStore.ready(app)

    fun start(ctx: Context, onPartial: (String) -> Unit, onResult: (String) -> Unit, onError: (String) -> Unit) {
        stop()
        WakeService.pause(true)
        val app = ctx.applicationContext
        try { rec?.destroy() } catch (_: Exception) {}          // an older phone recogniser must not live on and answer later
        rec = null
        if (useOffline(app)) { startOffline(app, onPartial, onResult, onError); return }
        if (!SpeechRecognizer.isRecognitionAvailable(app)) { finish(); onError("Voice input isn't available on this phone."); return }
        val my = sess.incrementAndGet()
        val r = SpeechRecognizer.createSpeechRecognizer(app)
        rec = r
        r.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) { Quiet.mute(900) }
            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(rmsdB: Float) {}
            override fun onBufferReceived(buffer: ByteArray?) {}
            override fun onEndOfSpeech() { Quiet.mute(1000) }
            override fun onEvent(eventType: Int, params: Bundle?) {}
            override fun onPartialResults(partialResults: Bundle?) {
                if (sess.get() != my) return
                partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.let(onPartial)
            }
            override fun onResults(results: Bundle?) {
                if (sess.get() != my) return                  // a newer session owns the microphone now
                Quiet.mute(1000)
                finish()
                onResult(results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty())
            }
            override fun onError(error: Int) {
                if (sess.get() != my) return
                Quiet.mute(1000)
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
        Quiet.mute(1500)                                   // the "ding" that starts listening
        try { r.startListening(intent) } catch (e: Exception) { finish(); onError("Voice input couldn't start.") }
    }

    private fun jsonField(json: String, key: String): String = try { JSONObject(json).optString(key).trim() } catch (e: Exception) { "" }

    /** Silent listening on the phone: the words appear as you speak and it stops by itself when you stop talking. */
    private fun startOffline(app: Context, onPartial: (String) -> Unit, onResult: (String) -> Unit, onError: (String) -> Unit) {
        val my = sess.incrementAndGet()
        offStop = false; offCancel = false
        Thread {
            var waited = 0
            while (offRunning && waited < 1500) { Thread.sleep(50); waited += 50 }     // an earlier session is still closing the microphone
            offRunning = true
            var ar: android.media.AudioRecord? = null
            var r: Recognizer? = null
            var said = ""
            var err: String? = null
            try {
                val model = VoskModelStore.model(app)
                if (model == null) err = "The offline voice model could not load. In Settings, Voice, choose the phone speech service for the Mic button."
                else {
                    r = Recognizer(model, 16000f)
                    ar = Mic.open() ?: run { Thread.sleep(350); Mic.open() }      // Hey EV may still be letting go of the microphone
                    if (ar == null) err = "The microphone is busy or not allowed."
                    else {
                        val buf = ShortArray(1600)
                        val t0 = SystemClock.elapsedRealtime()
                        var heard = false
                        var last = ""
                        var endpoint = false
                        while (!offStop && !offCancel && sess.get() == my) {
                            val n = ar.read(buf, 0, buf.size)
                            if (n <= 0) break
                            val now = SystemClock.elapsedRealtime()
                            if (r.acceptWaveForm(buf, n)) { endpoint = true; break }
                            val p = jsonField(r.partialResult, "partial")
                            if (p.isNotEmpty()) {
                                heard = true
                                if (p != last) { last = p; main.post { if (!offCancel) onPartial(p) } }
                            }
                            if (!heard && now - t0 > 7000) break                  // nobody spoke
                            if (now - t0 > 30000) break
                        }
                        if (!offCancel && sess.get() == my) said = jsonField(if (endpoint) r.result else r.finalResult, "text")
                    }
                }
            } catch (t: Throwable) {
                err = "Voice input stopped: ${t.javaClass.simpleName}."
            } finally {
                try { ar?.stop() } catch (_: Exception) {}
                try { ar?.release() } catch (_: Exception) {}
                try { r?.close() } catch (_: Exception) {}
                offRunning = false
            }
            val cancelled = offCancel || sess.get() != my
            val e = err
            main.post {
                if (sess.get() == my) finish()                    // a newer session owns the microphone and the pause now
                if (!cancelled) { if (e != null) onError(e) else onResult(said) }
            }
        }.also { it.name = "evai-mic"; it.isDaemon = true; it.start() }
    }

    private fun finish() { try { rec?.destroy() } catch (_: Exception) {}; rec = null; WakeService.pause(false) }

    /** Stops listening; the words heard so far are still delivered as a result. */
    fun stop() {
        offStop = true
        try { rec?.stopListening() } catch (_: Exception) {}
    }

    fun cancel() {
        offCancel = true
        sess.incrementAndGet()
        try { rec?.cancel() } catch (_: Exception) {}
        finish()
    }
}
