package com.sosbeacon.evai

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale

/** Settings, Voice: Hey EV, when it listens, and whose voice it obeys. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun VoiceSettingsSection() {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val ink = MaterialTheme.colorScheme.onBackground
    val dim = ink.copy(alpha = 0.65f)
    var wake by remember { mutableStateOf(Prefs.wake) }
    var engine by remember { mutableStateOf(Prefs.wakeEngine) }
    var listenWhen by remember { mutableStateOf(Prefs.listenWhen) }
    var lock by remember { mutableStateOf(Prefs.voiceLock) }
    var sens by remember { mutableStateOf(Prefs.voiceSens) }
    var voices by remember { mutableStateOf(VoicePrint.profiles()) }
    var modelReady by remember { mutableStateOf(VoskModelStore.ready(ctx)) }
    var dl by remember { mutableStateOf(-1) }            // -1 not downloading, else 0..100
    var status by remember { mutableStateOf(WakeService.status) }
    var autoDl by remember { mutableStateOf(OfflineAuto.progress) }
    var micEngine by remember { mutableStateOf(Prefs.micEngine) }
    var cue by remember { mutableStateOf(Prefs.cue) }
    var note by remember { mutableStateOf("") }
    var newName by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }       // adding or testing a voice
    var step by remember { mutableStateOf("") }

    LaunchedEffect(Unit) { while (true) { delay(1000); status = WakeService.status; modelReady = VoskModelStore.ready(ctx); autoDl = OfflineAuto.progress } }

    fun hasMic() = ContextCompat.checkSelfPermission(ctx, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
    fun turnOn() { Prefs.wake = true; wake = true; WakeService.start(ctx) }

    val askMic = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        if (ok) turnOn() else note = "Hey EV needs the microphone permission."
    }

    fun download() {
        if (dl >= 0) return
        dl = 0; note = ""
        scope.launch {
            val err = withContext(Dispatchers.IO) { VoskModelStore.download(ctx) { dl = it } }
            dl = -1
            modelReady = VoskModelStore.ready(ctx)
            if (err == null) { Prefs.wakeEngine = "offline"; engine = "offline"; WakeService.offlineBroken = false; WakeService.reload(); note = "Offline engine ready and switched on." }
            else note = err
        }
    }

    // Records the 5 sentences, builds the voice and saves it. Runs with Hey EV paused so the microphone is free.
    fun addVoice(name: String) {
        if (busy) return
        busy = true; note = ""
        scope.launch {
            WakeService.pause(true)
            try {
                delay(900)
                val feats = ArrayList<DoubleArray>()
                for ((i, line) in VoicePrint.PROMPTS.withIndex()) {
                    step = "Sentence ${i + 1} of ${VoicePrint.PROMPTS.size}. Say: \"$line\""
                    delay(1200)
                    val pcm = withContext(Dispatchers.IO) { MicRec.record(4500) }
                    val f = pcm?.let { VoicePrint.features(it) }
                    if (f == null) { note = "I couldn't hear you clearly on sentence ${i + 1}. Speak a little louder, closer to the phone, and try again."; return@launch }
                    feats += f
                }
                VoicePrint.add(VoicePrint.enrol(name, feats))
                voices = VoicePrint.profiles()
                note = "Saved $name's voice. Use Test my voice to check it."
            } finally { step = ""; busy = false; WakeService.pause(false) }
        }
    }

    fun testVoice() {
        if (busy) return
        busy = true; note = ""
        scope.launch {
            WakeService.pause(true)
            try {
                delay(900)
                step = "Say anything for 4 seconds…"
                val pcm = withContext(Dispatchers.IO) { MicRec.record(4000) }
                step = ""
                note = if (pcm == null) "I couldn't use the microphone."
                else {
                    val v = VoicePrint.verify(pcm)
                    when {
                        !v.enough -> "Not enough clear speech. Speak louder and for the full 4 seconds."
                        v.ok -> "Matched ${v.who}  (score %.1f, limit %.1f)".format(Locale.US, v.score, v.limit)
                        else -> "No match  (score %.1f, limit %.1f). Closest: ${v.who}. If this is your own voice, choose Relaxed or add your voice again."
                            .format(Locale.US, v.score, v.limit)
                    }
                }
            } finally { step = ""; busy = false; WakeService.pause(false) }
        }
    }

    Section("Hey EV (hands-free)") {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Switch(wake, {
                if (it) { if (hasMic()) turnOn() else askMic.launch(Manifest.permission.RECORD_AUDIO) }
                else { Prefs.wake = false; wake = false; WakeService.stop(ctx) }
            })
            Spacer(Modifier.width(8.dp))
            Text("Listen for \"Hey EV\", even when the phone is locked", color = ink)
        }
        if (wake) Text("Status: $status", Modifier.padding(top = 6.dp), color = MaterialTheme.colorScheme.primary)

        Text("Listening engine", Modifier.padding(top = 12.dp), color = ink)
        val effective = if (engine == "offline" && modelReady) "offline" else "phone"
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(selected = effective == "offline", enabled = modelReady, onClick = { Prefs.wakeEngine = "offline"; Prefs.engineChosen = true; engine = "offline"; WakeService.reload() },
                label = { Text("Offline: silent, on this phone") })
            FilterChip(selected = effective == "phone", onClick = { Prefs.wakeEngine = "phone"; Prefs.engineChosen = true; engine = "phone"; WakeService.reload() },
                label = { Text("Phone speech service: beeps") })
        }
        if (!modelReady) {
            Text("The phone's speech service plays a \"ding\" each time it starts listening and cannot check whose voice it is, so voice unlock cannot work with it. " +
                "The offline engine makes no sound. EV downloads it by itself (about 36 MB) when Hey EV is on and you are on Wi-Fi, or you can tap below.",
                Modifier.padding(top = 6.dp), color = MaterialTheme.colorScheme.error)
            if (autoDl >= 0 && dl < 0) Text("Downloading the offline voice engine by itself… $autoDl%", color = dim)
            if (dl >= 0) {
                LinearProgressIndicator(progress = { dl / 100f }, modifier = Modifier.fillMaxWidth().padding(top = 8.dp))
                Text("Downloading the offline voice model… $dl%", color = dim)
            } else {
                Button(onClick = { download() }, modifier = Modifier.padding(top = 8.dp)) { Text("Download offline engine (about 36 MB, once)") }
            }
        } else {
            Text("Offline engine installed.", Modifier.padding(top = 6.dp), color = dim)
            OutlinedButton(onClick = { VoskModelStore.delete(ctx); modelReady = false; Prefs.wakeEngine = "phone"; Prefs.engineChosen = true; engine = "phone"; WakeService.reload() },
                modifier = Modifier.padding(top = 4.dp)) { Text("Remove offline engine") }
        }

        Text("Listen when", Modifier.padding(top = 12.dp), color = ink)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf("always" to "Always", "screen" to "Screen on only", "charging" to "Charging only").forEach { (k, n) ->
                FilterChip(selected = listenWhen == k, onClick = { Prefs.listenWhen = k; listenWhen = k; WakeService.reload() }, label = { Text(n) })
            }
        }
        Text("When EV hears \"Hey EV\"", Modifier.padding(top = 12.dp), color = ink)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf("none" to "Nothing (silent)", "vibrate" to "Short vibration", "beep" to "Beep").forEach { (k, n) ->
                FilterChip(selected = cue == k, onClick = { Prefs.cue = k; cue = k }, label = { Text(n) })
            }
        }
        Text("The Mic button in the chat", Modifier.padding(top = 12.dp), color = ink)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(selected = micEngine == "offline", enabled = modelReady, onClick = { Prefs.micEngine = "offline"; micEngine = "offline" },
                label = { Text("Offline: silent") })
            FilterChip(selected = micEngine == "phone" || !modelReady, onClick = { Prefs.micEngine = "phone"; micEngine = "phone" },
                label = { Text("Phone speech service: more accurate, may beep") })
        }
        Text("Android does not let an app keep the microphone off and still hear \"Hey EV\"; Google's assistant uses special chip hardware for that. " +
            "With the offline engine EV listens only on this phone: nothing is recorded, saved or sent anywhere until it hears \"Hey EV\". " +
            "Android still shows its microphone dot while EV waits. To have the microphone fully off most of the time, choose Screen on only or Charging only.",
            Modifier.padding(top = 8.dp), color = dim)
        Text("Say \"Hey EV, <command>\". \"Hey EV, open phone\" shows the lock screen's own fingerprint or PIN prompt; the phone is never unlocked by voice alone. " +
            "If it stops when the screen is off, set EV AI's battery use to Unrestricted in the phone's settings. After a restart, tap the \"Hey EV is off\" notification to turn it back on (Android blocks starting a microphone service by itself).",
            Modifier.padding(top = 8.dp), color = dim)
    }

    Section("Recognise my voice (beta)") {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Switch(lock, {
                if (it && voices.isEmpty()) note = "Add a voice first (below), then switch this on."
                else {
                    Prefs.voiceLock = it; lock = it
                    if (it && Prefs.wakeEngine != "offline") note = "Download and choose the offline engine above: the phone's speech service gives EV no audio to check."
                }
            })
            Spacer(Modifier.width(8.dp))
            Text("Only obey these voices", color = ink)
        }
        Text("Whose voice should EV obey", Modifier.padding(top = 10.dp), color = ink)
        if (voices.isEmpty()) Text("No voices added yet.", color = dim)
        voices.forEach { v ->
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                Text(v.name + if (v.v < 2) "  (add again for unlock)" else "", color = ink)
                OutlinedButton(onClick = {
                    VoicePrint.remove(v.name); voices = VoicePrint.profiles()
                    if (voices.isEmpty()) { Prefs.voiceLock = false; lock = false }
                }) { Text("Forget") }
            }
        }
        OutlinedTextField(newName, { newName = it.take(20) }, Modifier.fillMaxWidth().padding(top = 8.dp),
            label = { Text("Name for the new voice (for example Me)") }, singleLine = true)
        Button(enabled = !busy && newName.isNotBlank(), modifier = Modifier.padding(top = 8.dp), onClick = {
            if (!hasMic()) askMic.launch(Manifest.permission.RECORD_AUDIO) else { addVoice(newName.trim()); newName = "" }
        }) { Text("Add voice: read 5 sentences aloud") }
        OutlinedButton(enabled = !busy && voices.isNotEmpty(), modifier = Modifier.padding(top = 8.dp), onClick = { testVoice() }) { Text("Test my voice") }
        if (step.isNotEmpty()) Text(step, Modifier.padding(top = 8.dp), color = MaterialTheme.colorScheme.primary)

        Text("How strict", Modifier.padding(top = 12.dp), color = ink)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf("Strict", "Balanced", "Relaxed").forEachIndexed { i, n ->
                FilterChip(selected = sens == i, onClick = { Prefs.voiceSens = i; sens = i }, label = { Text(n) })
            }
        }
        Text("This is a basic voice match, not a security lock. It tells apart quite different voices (you, a partner, a child); a similar voice or a recording can fool it, " +
            "and your own voice can be turned away on a noisy day (choose Relaxed, or use Test my voice to tune it). It only decides whether EV obeys a spoken command. " +
            "The phone's own lock still needs your fingerprint or PIN, and nothing is ever unlocked by voice. Voice data stays on this phone and is never sent anywhere. " +
            "It works with the offline engine.",
            Modifier.padding(top = 8.dp), color = dim)
    }

    Section("Unlock by voice (experimental, off by default)") {
        var pinText by remember { mutableStateOf("") }
        var pinSaved by remember { mutableStateOf(PinVault.has()) }
        var unlock by remember { mutableStateOf(Prefs.voiceUnlock) }
        var access by remember { mutableStateOf(EvAccess.enabled(ctx)) }
        LaunchedEffect(Unit) { while (true) { delay(1500); access = EvAccess.enabled(ctx) } }
        Text("Say \"Hey EV, unlock\" and EV types your phone's PIN on the lock screen for you.", color = ink)
        Text("This means EV keeps your PIN on the phone (encrypted with Android's key store). Anyone whose voice is close to yours, or a recording of you, " +
            "could unlock the phone and everything on it, including banking apps. That is far weaker than your fingerprint, and Android's Smart Lock is safer. " +
            "It only works with a PIN (not a pattern), with Recognise my voice switched on, and it may not work on phones that hide the PIN pad from accessibility. " +
            "Use it only if you accept that.", Modifier.padding(top = 6.dp), color = dim)
        OutlinedTextField(pinText, { pinText = it.filter(Char::isDigit).take(16) }, Modifier.fillMaxWidth().padding(top = 8.dp),
            label = { Text(if (pinSaved) "PIN saved. Type a new one to replace it" else "Your phone's PIN") }, singleLine = true,
            visualTransformation = androidx.compose.ui.text.input.PasswordVisualTransformation(),
            keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(keyboardType = androidx.compose.ui.text.input.KeyboardType.NumberPassword))
        Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(enabled = pinText.length >= 4, onClick = {
                try { PinVault.save(pinText); pinSaved = true; pinText = ""; note = "PIN saved on this phone." } catch (e: Exception) { note = "Could not save the PIN safely on this phone." }
            }) { Text("Save PIN") }
            OutlinedButton(enabled = pinSaved, onClick = { PinVault.clear(); pinSaved = false; unlock = false; note = "PIN forgotten." }) { Text("Forget PIN") }
        }
        Row(Modifier.padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Switch(unlock, {
                if (!it) { Prefs.voiceUnlock = false; unlock = false }
                else if (!pinSaved) note = "Save your PIN first."
                else if (!(Prefs.voiceLock && voices.isNotEmpty())) note = "Switch on Recognise my voice (with a voice added) first, so only your voice works."
                else if (!access) note = "Turn on EV AI in the phone's Accessibility settings first (button below)."
                else { Prefs.voiceUnlock = true; unlock = true }
            })
            Spacer(Modifier.width(8.dp))
            Text("Allow \"Hey EV, unlock\" to type my PIN", color = ink)
        }
        val oldVoices = voices.any { it.v < 2 }
        val ready = listOf(
            "PIN saved on this phone" to pinSaved,
            "Recognise my voice is on, with a voice added" to (lock && voices.isNotEmpty()),
            "Voices added with the short Hey EV phrases" to (voices.isNotEmpty() && !oldVoices),
            "Offline engine in use (the phone speech service cannot check a voice)" to (engine == "offline" && modelReady),
            "EV AI is switched on in Accessibility" to access,
            "Hey EV is listening" to wake)
        Text("Checklist", Modifier.padding(top = 8.dp), color = ink)
        ready.forEach { (n, ok) -> Text((if (ok) "✓  " else "✗  ") + n, color = if (ok) dim else MaterialTheme.colorScheme.error, fontSize = 12.sp) }
        var ulog by remember { mutableStateOf(WakeService.unlockLog()) }
        LaunchedEffect(Unit) { while (true) { delay(1000); ulog = WakeService.unlockLog() } }
        Text("Last attempts (newest first)", Modifier.padding(top = 8.dp), color = ink)
        Text(if (ulog.isEmpty()) "Nothing yet. Lock the phone and say \"Hey EV, unlock\"." else ulog, color = dim, fontSize = 11.sp)
        Text("Accessibility: " + if (access) "on" else "off", Modifier.padding(top = 6.dp), color = dim)
        if (!access) OutlinedButton(onClick = {
            ctx.startActivity(android.content.Intent(android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
        }, modifier = Modifier.padding(top = 4.dp)) { Text("Open Accessibility settings") }
        if (!access) Text("If the EV AI switch is greyed out: Android Settings, Apps, EV AI, the three dots at the top right, Allow restricted settings. Then turn it on.",
            Modifier.padding(top = 4.dp), color = dim, fontSize = 11.sp)
    }

    if (note.isNotEmpty()) Text(note, Modifier.padding(bottom = 12.dp), color = MaterialTheme.colorScheme.primary)
}
