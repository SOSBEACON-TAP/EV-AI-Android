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
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.ToneGenerator
import android.os.BatteryManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.json.JSONObject
import org.vosk.Recognizer
import java.util.Locale

/**
 * "Hey EV" hands-free listening. A foreground service listens (also with the screen locked); when it hears the wake phrase it takes the
 * command after it and runs it like a typed one. Two engines:
 *  - phone: the phone's own speech service in a loop (works everywhere, needs no download);
 *  - offline: a small speech model on the phone. While waiting, nothing leaves the phone and nothing is recorded or kept. It also gives EV the
 *    audio it needs to check whose voice it is (Settings, Recognise my voice).
 * "open phone" / "unlock" shows the lock screen's own fingerprint or PIN prompt: the phone is never unlocked by voice alone.
 */
class WakeService : Service() {
    private val main = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var rec: SpeechRecognizer? = null
    @Volatile private var running = false
    private var wantCommand = false          // phone engine: the next result is the command (wake phrase already heard)
    private var wakeLock: PowerManager.WakeLock? = null
    private var keep: PowerManager.WakeLock? = null
    @Volatile private var gen = 0            // bumps when the engine changes, so an old engine stops itself
    @Volatile private var mutedUntil = 0L

    override fun onBind(i: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        instance = this
        val nm = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        nm.createNotificationChannel(NotificationChannel("evai_wake", "EV is listening for Hey EV", NotificationManager.IMPORTANCE_LOW))
        val open = PendingIntent.getActivity(this, 11, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val n = Notification.Builder(this, "evai_wake").setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle("EV AI is listening for \"Hey EV\"")
            .setContentText(if (engine() == "offline") "On this phone only. Turn it off in Settings." else "Using the phone's speech service. Turn it off in Settings.")
            .setOngoing(true).setContentIntent(open).build()
        try {
            if (Build.VERSION.SDK_INT >= 29) startForeground(79, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE) else startForeground(79, n)
        } catch (e: Exception) {
            // Either the Microphone permission is missing, or Android 14+ refused a microphone service started from the background
            val noMic = checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) != android.content.pm.PackageManager.PERMISSION_GRANTED
            status = if (noMic) "Off: allow the Microphone for EV AI (Android Settings, Apps, EV AI, Permissions)"
                     else "Off: Android blocked the microphone from the background"
            postOff(this)
            stopSelf(); return START_NOT_STICKY
        }
        OfflineAuto.ensure(this)
        if (!running) {
            running = true
            try {   // keep the CPU awake so listening continues with the screen off
                val pm = getSystemService(POWER_SERVICE) as PowerManager
                keep = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "evai:listen").also { it.setReferenceCounted(false); it.acquire() }
            } catch (_: Exception) {}
            startEngine()
        }
        return START_STICKY
    }

    override fun onDestroy() {
        if (instance === this) instance = null
        running = false
        gen++
        try { rec?.destroy() } catch (_: Exception) {}
        rec = null
        try { wakeLock?.release() } catch (_: Exception) {}
        try { keep?.release() } catch (_: Exception) {}
        try { scope.cancel() } catch (_: Exception) {}
        Quiet.unmute()
        if (!status.startsWith("Off:")) status = "Off"
        super.onDestroy()
    }

    private fun engine(): String = if (Prefs.wakeEngine == "offline" && !offlineBroken && VoskModelStore.ready(this)) "offline" else "phone"

    private fun startEngine() {
        val g = ++gen
        try { rec?.destroy() } catch (_: Exception) {}
        rec = null
        if (engine() == "offline") Thread { offlineLoop(g) }.also { it.name = "evai-offline"; it.isDaemon = true; it.start() }
        else main.post { listen(g) }
    }

    /** Why listening is paused right now, or null when it should listen. */
    private fun block(): String? {
        if (paused) return "Paused while you use the Mic button or add a voice"
        val pm = getSystemService(POWER_SERVICE) as PowerManager
        return when (Prefs.listenWhen) {
            "screen" -> if (pm.isInteractive) null else "Paused: the screen is off (you chose screen on only)"
            "charging" -> if (charging()) null else "Paused: not charging (you chose charging only)"
            else -> null
        }
    }

    private fun charging(): Boolean {
        val i = registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED)) ?: return false
        val s = i.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
        return s == BatteryManager.BATTERY_STATUS_CHARGING || s == BatteryManager.BATTERY_STATUS_FULL
    }

    // ------------------------------------------------------------------ offline engine
    private fun offlineLoop(myGen: Int) {
        var wakeRec: Recognizer? = null
        var cmdRec: Recognizer? = null
        var ar: AudioRecord? = null
        try {
            status = "Loading the offline voice model…"
            val model = VoskModelStore.model(this)
            if (model == null) {
                status = "The offline model could not load (low memory?). Using the phone's speech service."
                offlineBroken = true
                main.post { if (gen == myGen) startEngine() }
                return
            }
            wakeRec = Recognizer(model, 16000f, GRAMMAR)
            val ring = PcmRing(16000 * 2)          // the last 2 seconds: just the Hey EV phrase, not what was said before it
            val cmdPcm = ShortArray(16000 * 12)
            var cmdLen = 0
            var wakePcm = ShortArray(0)
            var state = 0                                   // 0 waiting for Hey EV, 1 taking the command
            var cmdStart = 0L
            var speechSeen = false
            val buf = ShortArray(1600)
            while (running && gen == myGen) {
                val why = block()
                if (why != null) {
                    if (ar != null) { stopAr(ar); ar = null; state = 0 }
                    status = why
                    Thread.sleep(1200); continue
                }
                if (ar == null) {
                    val a = openAr()
                    if (a == null) { status = "Microphone not available (another app may be using it)"; Thread.sleep(2500); continue }
                    ar = a; wakeRec.reset(); state = 0
                    status = "Listening for Hey EV (offline)"
                }
                val n = ar.read(buf, 0, buf.size)
                if (n <= 0) { status = "Microphone stopped (code $n)"; stopAr(ar); ar = null; Thread.sleep(1500); continue }
                val now = SystemClock.elapsedRealtime()
                ring.write(buf, n)
                if (Voice.speaking()) mutedUntil = now + 600     // do not listen to EV's own voice
                if (now < mutedUntil) continue
                if (state == 0) {
                    val hit = if (wakeRec.acceptWaveForm(buf, n)) isWake(text(wakeRec.result)) else isWake(partial(wakeRec.partialResult))
                    if (hit) {
                        wakePcm = ring.snapshot()
                        wakeRec.reset()
                        cmdRec?.close(); cmdRec = Recognizer(model, 16000f)
                        cmdLen = 0; speechSeen = false; cmdStart = now; state = 1
                        status = "Heard Hey EV. Listening for your command…"
                        Quiet.cue(); mutedUntil = SystemClock.elapsedRealtime() + 350
                    }
                } else {
                    val rc = cmdRec!!
                    val room = minOf(n, cmdPcm.size - cmdLen)
                    if (room > 0) { System.arraycopy(buf, 0, cmdPcm, cmdLen, room); cmdLen += room }
                    val endpoint = rc.acceptWaveForm(buf, n)
                    if (!endpoint && partial(rc.partialResult).isNotEmpty()) speechSeen = true
                    val timedOut = now - cmdStart > 10000 || (!speechSeen && now - cmdStart > 6000)
                    if (endpoint || timedOut) {
                        val said = text(if (endpoint) rc.result else rc.finalResult)
                        val audio = wakePcm + cmdPcm.copyOf(cmdLen)
                        state = 0; wakeRec.reset(); rc.close(); cmdRec = null
                        if (said.isBlank()) status = "Heard Hey EV, then nothing. Listening for Hey EV (offline)"
                        else main.post { accept(said, audio) }
                    }
                }
            }
        } catch (t: Throwable) {
            status = "Offline listening stopped: ${t.javaClass.simpleName}. Using the phone's speech service."
            offlineBroken = true
            main.post { if (running && gen == myGen) startEngine() }
        } finally {
            try { ar?.let { stopAr(it) } } catch (_: Exception) {}
            try { wakeRec?.close() } catch (_: Exception) {}
            try { cmdRec?.close() } catch (_: Exception) {}
        }
    }

    @android.annotation.SuppressLint("MissingPermission")
    private fun openAr(): AudioRecord? {
        val min = AudioRecord.getMinBufferSize(16000, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        if (min <= 0) return null
        return try {
            val a = AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, 16000, AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT, maxOf(min, 16000 * 2))
            if (a.state != AudioRecord.STATE_INITIALIZED) { a.release(); null } else { a.startRecording(); a }
        } catch (e: Exception) { null }
    }

    private fun stopAr(a: AudioRecord) { try { a.stop() } catch (_: Exception) {}; try { a.release() } catch (_: Exception) {} }
    private fun text(json: String): String = try { JSONObject(json).optString("text").trim() } catch (e: Exception) { "" }
    private fun partial(json: String): String = try { JSONObject(json).optString("partial").trim() } catch (e: Exception) { "" }
    private fun isWake(t: String) = t in WAKE_PHRASES

    // ------------------------------------------------------------------ phone speech-service engine
    private fun again(g: Int, delay: Long = 400) { if (running && gen == g && engine() == "phone") main.postDelayed({ listen(g) }, delay) }   // the offline engine loops by itself

    private fun listen(g: Int) {
        if (!running || gen != g || engine() != "phone") return
        val why = block()
        if (why != null) { try { rec?.destroy() } catch (_: Exception) {}; rec = null; status = why; again(g, 1500); return }
        if (!SpeechRecognizer.isRecognitionAvailable(this)) { status = "This phone has no speech service"; again(g, 15000); return }
        if (Voice.speaking()) { again(g, 600); return }                   // never listen to EV's own voice
        try { rec?.destroy() } catch (_: Exception) {}
        val r = try {
            if (Build.VERSION.SDK_INT >= 33 && SpeechRecognizer.isOnDeviceRecognitionAvailable(this)) SpeechRecognizer.createOnDeviceSpeechRecognizer(this)
            else SpeechRecognizer.createSpeechRecognizer(this)
        } catch (e: Exception) { SpeechRecognizer.createSpeechRecognizer(this) }
        rec = r
        r.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(p: Bundle?) { status = "Listening for Hey EV"; Quiet.mute(900) }
            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(v: Float) {}
            override fun onBufferReceived(b: ByteArray?) {}
            override fun onEndOfSpeech() { Quiet.mute(1000) }
            override fun onEvent(t: Int, p: Bundle?) {}
            override fun onPartialResults(p: Bundle?) {}
            override fun onResults(res: Bundle?) {
                Quiet.mute(1000)
                val said = res?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty()
                handle(g, said)
            }
            override fun onError(error: Int) {
                Quiet.mute(1000)
                status = "Speech service said error $error (" + when (error) {
                    SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "nothing heard, normal"
                    SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "microphone permission missing"
                    SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> "no internet"
                    SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> "speech service busy"
                    SpeechRecognizer.ERROR_AUDIO -> "microphone blocked by Android"
                    else -> "other"
                } + ")"
                // silence and no-match are normal while waiting; back off a little on real errors (busy, network)
                again(g, if (error == SpeechRecognizer.ERROR_NO_MATCH || error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT) 300 else 3000)
            }
        })
        val i = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, packageName)
            .putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE, Locale.getDefault().toLanguageTag())
        Quiet.mute(1500)                                  // the "ding" that starts listening
        try { r.startListening(i) } catch (e: Exception) { again(g, 3000) }
    }

    private fun handle(g: Int, said: String) {
        val t = said.trim()
        if (wantCommand) {
            wantCommand = false
            if (t.isNotEmpty()) accept(t, null) else again(g)
            return
        }
        status = "Heard: \"" + t.take(40) + "\""
        val m = WAKE.find(t)
        if (m == null) { again(g); return }
        val rest = t.substring(m.range.last + 1).trim(' ', ',', '.')
        if (rest.isNotEmpty()) accept(rest, null) else { wantCommand = true; Voice.speakNow("Yes?"); again(g, 700) }
    }

    // ------------------------------------------------------------------ running a command
    /** A command was heard. [audio] is what was recorded (offline engine only); with Recognise my voice on, it must match an enrolled voice. */
    @Volatile private var checking = false

    private fun accept(cmd: String, audio: ShortArray?) {
        if (Prefs.voiceLock && VoicePrint.profiles().isNotEmpty()) {
            if (audio == null) {
                status = "Recognise my voice needs the offline engine. Ignored: \"${cmd.take(30)}\""
                logUnlock("Heard \"${cmd.take(30)}\" but Recognise my voice needs the offline engine (the phone speech service gives no audio to check).")
                Voice.speakNow("Voice check needs the offline engine. Turn it on in Settings.")
                again(gen); return
            }
            if (checking) return
            checking = true
            // the voice check does a lot of maths: keep it off the main thread so the screen never freezes
            Thread {
                val v = try { VoicePrint.verify(audio) } catch (_: Throwable) { null }
                main.post {
                    checking = false
                    if (v == null) {
                        status = "The voice check failed. Ignored: \"${cmd.take(30)}\""
                        logUnlock("Heard \"%s\" but the voice check could not run.".format(Locale.US, cmd.take(30)))
                        afterReply(2500)
                    } else judge(cmd, v)
                }
            }.start()
            return
        }
        run(cmd, false)
    }

    private fun judge(cmd: String, v: VoicePrint.Verdict) {
        if (!v.enough) {
            status = "Not enough clear speech to check your voice. Ignored: \"${cmd.take(30)}\""
            logUnlock("Heard \"%s\" but there was not enough clear speech to check the voice. Speak louder, closer to the phone.".format(Locale.US, cmd.take(30)))
            Voice.speakNow("I couldn't hear you clearly enough to check your voice. Try again a bit louder.")
            afterReply(2500); return
        }
        if (!v.ok) {
            status = "Voice not recognised (score %.1f, needs %.1f or less). Ignored: \"%s\"".format(Locale.US, v.score, v.limit, cmd.take(30))
            logUnlock("Heard \"%s\": voice NOT recognised (score %.1f, needs %.1f or less). Add your voice again, or choose Relaxed.".format(Locale.US, cmd.take(30), v.score, v.limit))
            Voice.speakNow("Sorry, I only listen to " + VoicePrint.profiles().joinToString(" and ") { it.name } + ".")
            afterReply(2500); return
        }
        status = "Voice recognised: ${v.who}"
        logUnlock("Heard \"%s\": voice recognised as %s (score %.1f, limit %.1f).".format(Locale.US, cmd.take(30), v.who, v.score, v.limit))
        run(cmd, true)
    }

    private fun afterReply(delayMs: Long) {
        mutedUntil = SystemClock.elapsedRealtime() + delayMs
        again(gen, delayMs)
    }

    private fun wake() {
        try {
            val pm = getSystemService(POWER_SERVICE) as PowerManager
            try { wakeLock?.let { if (it.isHeld) it.release() } } catch (_: Exception) {}
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "evai:wake").also { it.acquire(60_000) }
        } catch (_: Exception) {}
    }

    private fun run(cmd: String, voiceOk: Boolean = false) {
        wake()
        val low = cmd.lowercase(Locale.ROOT)
        if (UNLOCK_WORDS.containsMatchIn(low.trim().trimEnd('.', '!', '?'))) { unlock(voiceOk); return }
        scope.launch {
            val reply = try { Ai.chat(cmd) { } } catch (e: Exception) { "Sorry, that didn't work." }
            Ui.messages.add(Ui.Msg(true, cmd)); Ui.messages.add(Ui.Msg(false, reply))
            Voice.speakNow(reply)
            afterReply((reply.length * 55L).coerceIn(1200L, 7000L))
        }
    }

    /** "Hey EV, unlock" / "open phone": wakes the screen, shows the lock screen's own prompt and, only when enabled and the voice matched, types the PIN. */
    private fun unlock(voiceOk: Boolean) {
        val km = getSystemService(KEYGUARD_SERVICE) as KeyguardManager
        val pm = getSystemService(POWER_SERVICE) as PowerManager
        logUnlock("Asked to unlock. Voice matched: ${if (voiceOk) "yes" else "no"}. Phone locked: ${if (km.isKeyguardLocked) "yes" else "no"}. Screen on: ${if (pm.isInteractive) "yes" else "no"}.")
        if (!km.isKeyguardLocked) {
            if (!pm.isInteractive) { UnlockLauncher.wakeScreen(this); logUnlock("The phone was not locked yet, only asleep: woke the screen.") }
            else Voice.speakNow("The phone is already unlocked.")
            afterReply(2000); return
        }
        if (Prefs.voiceUnlock && !voiceOk) logUnlock("The PIN is not typed: this needs Recognise my voice on, and your voice matched.")
        if (Prefs.voiceUnlock && voiceOk && EvAccess.instance == null) logUnlock("The PIN is not typed: EV AI's Accessibility setting is off.")
        val pin = if (Prefs.voiceUnlock && voiceOk && Prefs.voiceLock && EvAccess.instance != null) PinVault.load() else null
        if (Prefs.voiceUnlock && voiceOk && pin == null && EvAccess.instance != null) logUnlock("The saved PIN could not be read. Save it again in Settings.")
        logUnlock("Lock screen prompt: " + UnlockLauncher.show(this))
        if (pin != null) {
            // opt-in voice unlock: only after the voice matched an enrolled voice; the PIN is typed on the lock screen's own pad
            main.postDelayed({
                EvAccess.instance?.typePin(pin) { msg -> logUnlock(msg); status = "Voice unlock: $msg"; if (msg != "Unlocked.") Voice.speakNow(msg) }
            }, 600)
            afterReply(6000)
        } else {
            Voice.speakNow("Unlock with your fingerprint or PIN.")
            afterReply(2500)
        }
    }

    companion object {
        @Volatile private var instance: WakeService? = null
        @Volatile var offlineBroken = false          // the offline engine failed this time: use the phone's speech service until the app restarts

        private val UNLOCK_WORDS = Regex("^(please )?((unlock|wake( up)?)( my| the| this)*( phone| screen| device| mobile| lock screen)?|" +
            "open( up)?( my| the| this)* (phone|screen|device|mobile|lock screen))( please)?$")

        private val ulog = java.util.ArrayDeque<String>()
        fun logUnlock(msg: String) {
            synchronized(ulog) {
                ulog.addLast(java.text.SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(java.util.Date()) + "  " + msg)
                while (ulog.size > 12) ulog.removeFirst()
            }
        }
        /** The last voice-unlock steps, newest first. */
        fun unlockLog(): String = synchronized(ulog) { ulog.toList().reversed().joinToString("\n") }
        @Volatile var status = "Off"
        @Volatile var paused = false
            private set

        val running: Boolean get() = instance != null

        /** The in-app Mic button, or adding a voice, needs the microphone: stop Hey EV's listening until it is done. */
        fun pause(on: Boolean) {
            paused = on
            if (on) instance?.let { w -> w.main.post { try { w.rec?.cancel() } catch (_: Exception) {} } }
            else reload()                          // cancel() sends no callback, so restart listening
        }

        /** The engine, listening rule or voice model changed: restart listening with the new choice. */
        fun reload() { instance?.let { w -> w.main.post { if (w.running) w.startEngine() } } }

        private val WAKE = Regex("\\bhey[, ]+(e\\.? ?v\\.?|evie|eve|ev)\\b", RegexOption.IGNORE_CASE)
        private val WAKE_PHRASES = setOf("hey e v", "hey ev", "hey eve", "hey evie")
        private const val GRAMMAR = "[\"hey e v\", \"hey ev\", \"hey eve\", \"hey evie\", \"[unk]\"]"

        fun start(c: Context) { try { c.startForegroundService(Intent(c, WakeService::class.java)) } catch (_: Exception) {} }
        fun stop(c: Context) { c.stopService(Intent(c, WakeService::class.java)) }

        /** Android will not start a microphone service from the background: ask the user to tap to turn Hey EV back on. */
        fun postOff(c: Context) {
            try {
                val nm = c.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                nm.createNotificationChannel(NotificationChannel("evai_wake_off", "Hey EV needs a tap", NotificationManager.IMPORTANCE_DEFAULT))
                val open = PendingIntent.getActivity(c, 12, Intent(c, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
                nm.notify(903, Notification.Builder(c, "evai_wake_off").setSmallIcon(android.R.drawable.ic_btn_speak_now)
                    .setContentTitle("Hey EV is off")
                    .setContentText("Android stopped it. Tap to turn it back on.")
                    .setAutoCancel(true).setContentIntent(open).build())
            } catch (_: SecurityException) {}
        }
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

/** Turns the screen on and shows the lock screen's own prompt, from the background where Android allows it. */
object UnlockLauncher {
    fun wakeScreen(c: Context) {
        try {
            val pm = c.getSystemService(Context.POWER_SERVICE) as PowerManager
            @Suppress("DEPRECATION")
            pm.newWakeLock(PowerManager.SCREEN_BRIGHT_WAKE_LOCK or PowerManager.ACQUIRE_CAUSES_WAKEUP or PowerManager.ON_AFTER_RELEASE, "evai:screen").acquire(8000)
        } catch (_: Exception) {}
    }

    /** Returns a plain description of how the prompt was started (for the log). */
    fun show(c: Context): String {
        wakeScreen(c)
        val i = Intent(c, UnlockActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_NO_ANIMATION)
        // Android 10+ blocks a background service from opening a screen; the accessibility service is allowed to.
        EvAccess.instance?.let { a ->
            try { a.startActivity(i); return "started through the Accessibility service." } catch (_: Exception) {}
        }
        try { c.startActivity(i) } catch (_: Exception) {}
        return try {
            if (fullScreen(c, i)) "asked with a full-screen notification (Accessibility is off, so Android may have blocked a direct start)."
            else "posted a tap-to-unlock notification only: Accessibility is off and Android 14 needs Full-screen notifications allowed for EV AI."
        } catch (_: Exception) { "tried a direct start only (Android may have blocked it; turn on Accessibility for EV AI)." }
    }

    /** Returns true when Android is allowed to open the screen by itself from this notification. */
    private fun fullScreen(c: Context, i: Intent): Boolean {
        val nm = c.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val allowed = Build.VERSION.SDK_INT < 34 || nm.canUseFullScreenIntent()
        nm.createNotificationChannel(NotificationChannel("evai_unlock", "Unlock prompt", NotificationManager.IMPORTANCE_HIGH).apply {
            setSound(null, null); enableVibration(false)
        })
        val pi = PendingIntent.getActivity(c, 13, i, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val n = Notification.Builder(c, "evai_unlock").setSmallIcon(android.R.drawable.ic_lock_idle_lock)
            .setContentTitle("EV AI").setContentText("Tap to unlock your phone")
            .setFullScreenIntent(pi, true).setContentIntent(pi).setAutoCancel(true).setTimeoutAfter(8000).build()
        try { nm.notify(904, n) } catch (_: SecurityException) { return false }
        return allowed
    }
}
