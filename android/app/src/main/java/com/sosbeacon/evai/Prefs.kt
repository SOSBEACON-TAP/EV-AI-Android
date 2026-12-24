package com.sosbeacon.evai

import android.content.Context
import android.content.SharedPreferences
import kotlin.reflect.KProperty

class StrPref(private val k: String, private val d: String) {
    operator fun getValue(t: Any?, p: KProperty<*>): String = Prefs.sp.getString(k, d) ?: d
    operator fun setValue(t: Any?, p: KProperty<*>, v: String) { Prefs.sp.edit().putString(k, v).apply() }
}

class BoolPref(private val k: String, private val d: Boolean) {
    operator fun getValue(t: Any?, p: KProperty<*>): Boolean = Prefs.sp.getBoolean(k, d)
    operator fun setValue(t: Any?, p: KProperty<*>, v: Boolean) { Prefs.sp.edit().putBoolean(k, v).apply() }
}

class IntPref(private val k: String, private val d: Int) {
    operator fun getValue(t: Any?, p: KProperty<*>): Int = Prefs.sp.getInt(k, d)
    operator fun setValue(t: Any?, p: KProperty<*>, v: Int) { Prefs.sp.edit().putInt(k, v).apply() }
}

class LongPref(private val k: String, private val d: Long) {
    operator fun getValue(t: Any?, p: KProperty<*>): Long = Prefs.sp.getLong(k, d)
    operator fun setValue(t: Any?, p: KProperty<*>, v: Long) { Prefs.sp.edit().putLong(k, v).apply() }
}

object Prefs {
    lateinit var sp: SharedPreferences
    fun init(c: Context) { sp = c.getSharedPreferences("evai", Context.MODE_PRIVATE) }

    var provider by StrPref("provider", "groq")
    var apiKey by StrPref("api_key", "")
    var model by StrPref("model", "")
    var baseUrl by StrPref("base_url", "")
    var personality by StrPref("personality", "default")
    var orientation by StrPref("orientation", "landscape")
    var theme by StrPref("theme", "dark")
    var accent by StrPref("accent", "#00E5FF")
    var fontScale by IntPref("font_scale", 100)
    var speak by BoolPref("speak", true)
    var confirmSend by BoolPref("confirm_send", false)
    var focusBlocked by StrPref("focus_blocked", "youtube, scratch, discord")
    var focusChain by StrPref("focus_chain", "focus mode")
    var focusActive by BoolPref("focus_active", false)
    var userName by StrPref("user_name", "")
    var introDone by BoolPref("intro_done", false)
    var deviceCode by StrPref("device_code", "")
    var server by StrPref("alert_server", "https://ntfy.sh")
    var computeKey by StrPref("compute_key", "")
    var listen by BoolPref("listen", true)
    var wake by BoolPref("wake_word", false)
    var wakeEngine by StrPref("wake_engine", "offline")        // offline = on-phone model (silent, default); phone = the phone's speech service (beeps)
    var engineChosen by BoolPref("engine_chosen", false)       // the user picked an engine themselves, so EV never switches it
    var micEngine by StrPref("mic_engine", "offline")          // the in-app Mic button: offline (silent) or phone (more accurate, may beep)
    var cue by StrPref("wake_cue", "none")                     // what EV does when it hears "Hey EV": none | vibrate | beep
    var autoDlTried by LongPref("auto_dl_tried", 0L)
    var listenWhen by StrPref("listen_when", "always")         // always | screen | charging
    var voiceLock by BoolPref("voice_lock", false)             // only obey enrolled voices
    var voiceSens by IntPref("voice_sens", 1)                  // 0 strict, 1 balanced, 2 relaxed
    var voiceUnlock by BoolPref("voice_unlock", false)         // opt in: type the saved PIN for a recognised voice
    var pinEnc by StrPref("pin_enc", "")                       // the PIN, encrypted with a key-store key
    var watchJson by StrPref("watch_json", "[]")                // the watch numbers EV last read from NoiseFit
    var watchRaw by StrPref("watch_raw", "")
    var watchTs by LongPref("watch_ts", 0L)
    var watchPkg by StrPref("watch_pkg", "")                   // the app the user chose to read their watch data from ("" = look for NoiseFit)
    var watchStudy by StrPref("watch_study", "")               // Baymax's last study of that data
    var watchStudyTs by LongPref("watch_study_ts", 0L)
    var voiceprints by StrPref("voiceprints", "[]")            // enrolled voices, stored on this phone only
    var lastSeen by LongPref("last_seen", 0L)
    var jarvis by BoolPref("jarvis", false)
    var askSaveChat by BoolPref("ask_save_chat", true)
    var autoUpdate by BoolPref("auto_update", true)
    var lastUpdateCheck by LongPref("last_update_check", 0L)
    var updateNote by StrPref("update_note", "")
    var googleEmail by StrPref("google_email", "")
}
