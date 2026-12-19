package com.sosbeacon.evai

import android.app.Activity
import android.app.KeyguardManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.util.Locale

/**
 * "Hey EV" hands-free listening. A foreground service keeps the phone's speech service listening (also with the screen
 * locked). When it hears the wake phrase it takes the command after it (or listens once more) and runs it like a typed one.
 * "open phone" / "unlock" asks Android to show the lock screen's own fingerprint or PIN prompt: the phone is never unlocked by voice alone.
 */
class WakeService : Service() {
    private val main = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var rec: SpeechRecognizer? = null
    private var running = false
    private var wantCommand = false          // true: the next result is the command (wake phrase already heard)
    private var wakeLock: PowerManager.WakeLock? = null
    private var keep: PowerManager.WakeLock? = null

    override fun onBind(i: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        instance = this
        val nm = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        nm.createNotificationChannel(NotificationChannel("evai_wake", "EV is listening for Hey EV", NotificationManager.IMPORTANCE_LOW))
        val open = PendingIntent.getActivity(this, 11, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val n = Notification.Builder(this, "evai_wake").setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle("EV AI is listening for \"Hey EV\"").setContentText("Turn this off in the Computer screen.")
            .setOngoing(true).setContentIntent(open).build()
        try {
            if (Build.VERSION.SDK_INT >= 29) startForeground(79, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE) else startForeground(79, n)
        } catch (e: Exception) { stopSelf(); return START_NOT_STICKY }
        if (!running) {
            running = true
            try {   // keep the CPU awake so listening continues with the screen off
                val pm = getSystemService(POWER_SERVICE) as PowerManager
                keep = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "evai:listen").also { it.setReferenceCounted(false); it.acquire() }
            } catch (_: Exception) {}
            main.post { listen() }
        }
        return START_STICKY
    }

    override fun onDestroy() {
        if (instance === this) instance = null
        running = false
        try { rec?.destroy() } catch (_: Exception) {}
        rec = null
        try { wakeLock?.release() } catch (_: Exception) {}
        try { keep?.release() } catch (_: Exception) {}
        status = "Off"
        super.onDestroy()
    }

    private fun again(delay: Long = 400) { if (running) main.postDelayed({ listen() }, delay) }

    private fun listen() {
        if (!running) return
        if (paused) { try { rec?.destroy() } catch (_: Exception) {}; rec = null; again(1000); return }   // the in-app Mic button is using the speech service
        if (!SpeechRecognizer.isRecognitionAvailable(this)) { again(15000); return }
        try { rec?.destroy() } catch (_: Exception) {}
        val r = try {
            if (Build.VERSION.SDK_INT >= 33 && SpeechRecognizer.isOnDeviceRecognitionAvailable(this)) SpeechRecognizer.createOnDeviceSpeechRecognizer(this)
            else SpeechRecognizer.createSpeechRecognizer(this)
        } catch (e: Exception) { SpeechRecognizer.createSpeechRecognizer(this) }
        rec = r
        r.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(p: Bundle?) { status = "Listening for Hey EV" }
            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(v: Float) {}
            override fun onBufferReceived(b: ByteArray?) {}
            override fun onEndOfSpeech() {}
            override fun onEvent(t: Int, p: Bundle?) {}
            override fun onPartialResults(p: Bundle?) {}
            override fun onResults(res: Bundle?) {
                val said = res?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty()
                handle(said)
            }
            override fun onError(error: Int) {
                status = "Speech service said error $error (" + when (error) {
                    SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "nothing heard, normal"
                    SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "microphone permission missing"
                    SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> "no internet"
                    SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> "speech service busy"
                    SpeechRecognizer.ERROR_AUDIO -> "microphone blocked by Android"
                    else -> "other"
                } + ")"
                // silence and no-match are normal while waiting; back off a little on real errors (busy, network)
                again(if (error == SpeechRecognizer.ERROR_NO_MATCH || error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT) 300 else 3000)
            }
        })
        val i = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, packageName)
            .putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE, Locale.getDefault().toLanguageTag())
        try { r.startListening(i) } catch (e: Exception) { again(3000) }
    }

    private fun handle(said: String) {
        val t = said.trim()
        if (wantCommand) {
            wantCommand = false
            if (t.isNotEmpty()) run(t) else again()
            return
        }
        status = "Heard: \"" + t.take(40) + "\""
        val m = WAKE.find(t)
        if (m == null) { again(); return }
        val rest = t.substring(m.range.last + 1).trim(' ', ',', '.')
        if (rest.isNotEmpty()) run(rest) else { wantCommand = true; Voice.speakNow("Yes?"); again(700) }
    }

    private fun wake() {
        try {
            val pm = getSystemService(POWER_SERVICE) as PowerManager
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "evai:wake").also { it.acquire(60_000) }
        } catch (_: Exception) {}
    }

    private fun run(cmd: String) {
        wake()
        val low = cmd.lowercase(Locale.ROOT)
        if (Regex("^(open|unlock|wake)( my)?( the)? (phone|screen)\\b").containsMatchIn(low) || low == "unlock") {
            startActivity(Intent(this, UnlockActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            Voice.speakNow("Unlock with your fingerprint or PIN.")
            again(2500)
            return
        }
        scope.launch {
            val reply = try { Ai.chat(cmd) { } } catch (e: Exception) { "Sorry, that didn't work." }
            Ui.messages.add(Ui.Msg(true, cmd)); Ui.messages.add(Ui.Msg(false, reply))
            Voice.speakNow(reply)
            kotlinx.coroutines.delay((reply.length * 55L).coerceIn(1200L, 7000L))
            again(200)
        }
    }

    companion object {
        @Volatile private var instance: WakeService? = null
        @Volatile var status = "Off"
        @Volatile var paused = false
            private set

        /** The in-app Mic button needs the speech service: stop Hey EV's listening until it is done. */
        fun pause(on: Boolean) {
            paused = on
            if (on) instance?.let { w -> w.main.post { try { w.rec?.cancel() } catch (_: Exception) {} } }
        }

        private val WAKE = Regex("\\bhey[, ]+(e\\.? ?v\\.?|evie|eve|ev)\\b", RegexOption.IGNORE_CASE)
        fun start(c: Context) { try { c.startForegroundService(Intent(c, WakeService::class.java)) } catch (_: Exception) {} }
        fun stop(c: Context) { c.stopService(Intent(c, WakeService::class.java)) }
    }
}

/** Shows over the lock screen and asks Android to display its own fingerprint / PIN prompt. */
class UnlockActivity : Activity() {
    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        setShowWhenLocked(true); setTurnScreenOn(true)
        val km = getSystemService(KEYGUARD_SERVICE) as KeyguardManager
        if (Build.VERSION.SDK_INT >= 26) {
            km.requestDismissKeyguard(this, object : KeyguardManager.KeyguardDismissCallback() {
                override fun onDismissSucceeded() { finish() }
                override fun onDismissCancelled() { finish() }
                override fun onDismissError() { finish() }
            })
        } else finish()
    }
}
