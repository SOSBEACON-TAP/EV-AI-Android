package com.sosbeacon.evai

import android.content.Context
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Handler
import android.os.Looper
import android.os.VibrationEffect
import android.os.Vibrator

/**
 * The phone's speech service plays its own "ding" each time it starts or stops listening, and Android gives apps no switch to turn that off.
 * [mute] silences the streams it can use for a moment around those events (never during a call or ringing, never a stream you muted yourself,
 * and music only when none is playing). The offline engine makes no sound at all, so it never needs this.
 */
object Quiet {
    private val h = Handler(Looper.getMainLooper())
    private val muted = HashSet<Int>()
    private val release = Runnable { unmute() }

    private fun am() = EvApp.ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager

    fun mute(ms: Long = 1100) {
        if (Looper.myLooper() != Looper.getMainLooper()) { h.post { mute(ms) }; return }
        try {
            val a = am()
            if (a.mode == AudioManager.MODE_NORMAL) {
                val streams = mutableListOf(AudioManager.STREAM_NOTIFICATION, AudioManager.STREAM_SYSTEM)
                if (!a.isMusicActive) streams += AudioManager.STREAM_MUSIC
                for (s in streams) {
                    if (s in muted || a.isStreamMute(s)) continue
                    try { a.adjustStreamVolume(s, AudioManager.ADJUST_MUTE, 0); muted += s } catch (_: Exception) {}
                }
                save()
            }
        } catch (_: Exception) {}
        h.removeCallbacks(release)
        if (muted.isNotEmpty()) h.postDelayed(release, ms)
    }

    fun unmute() {
        h.removeCallbacks(release)
        try {
            val a = am()
            for (s in muted.toList()) try { a.adjustStreamVolume(s, AudioManager.ADJUST_UNMUTE, 0) } catch (_: Exception) {}
        } catch (_: Exception) {}
        muted.clear()
        save()
    }

    private fun sp() = EvApp.ctx.getSharedPreferences("evai_quiet", Context.MODE_PRIVATE)
    private fun save() { try { sp().edit().putString("muted", muted.joinToString(",")).apply() } catch (_: Exception) {} }

    /** If the app was killed while it had streams muted, give those streams back (called once at app start). */
    fun recover() {
        try {
            val left = sp().getString("muted", "").orEmpty().split(",").mapNotNull { it.toIntOrNull() }
            val a = am()
            for (s in left) try { a.adjustStreamVolume(s, AudioManager.ADJUST_UNMUTE, 0) } catch (_: Exception) {}
            if (left.isNotEmpty()) sp().edit().putString("muted", "").apply()
        } catch (_: Exception) {}
    }

    /** What EV does when it hears "Hey EV" (Settings, Voice). Nothing by default: no sound. */
    fun cue() {
        when (Prefs.cue) {
            "vibrate" -> try {
                (EvApp.ctx.getSystemService(Context.VIBRATOR_SERVICE) as Vibrator)
                    .vibrate(VibrationEffect.createOneShot(45, VibrationEffect.DEFAULT_AMPLITUDE))
            } catch (_: Exception) {}
            "beep" -> try { ToneGenerator(AudioManager.STREAM_MUSIC, 60).startTone(ToneGenerator.TONE_PROP_BEEP, 120) } catch (_: Exception) {}
        }
    }
}
