package com.sosbeacon.evai

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.TextButton
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Insights, Watch: the numbers EV last read from the NoiseFit app. */
@Composable
fun WatchSection() {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val ink = MaterialTheme.colorScheme.onBackground
    var items by remember { mutableStateOf(WatchReader.items()) }
    var msg by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var showRaw by remember { mutableStateOf(false) }
    Section("Watch (from your watch app)") {
        if (Prefs.watchTs > 0) Text("Last read " + SimpleDateFormat("d MMM HH:mm", Locale.getDefault()).format(Date(Prefs.watchTs)), color = ink.copy(alpha = 0.6f))
        if (items.isEmpty()) Text("No watch numbers yet. Press Read my watch.", color = ink)
        items.forEach { (k, v) ->
            Row(Modifier.fillMaxWidth().padding(vertical = 2.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(k, color = ink, modifier = Modifier.weight(1f)); Text(v, color = ink)
            }
        }
        Button(enabled = !busy, modifier = Modifier.padding(top = 8.dp), onClick = {
            busy = true; msg = "Opening your watch app and reading it…"
            scope.launch { msg = WatchReader.refresh(ctx); items = WatchReader.items(); busy = false }
        }) { Text("Read my watch") }
        if (msg.isNotEmpty()) Text(msg, Modifier.padding(top = 6.dp), color = MaterialTheme.colorScheme.primary)
        if (Prefs.watchRaw.isNotEmpty()) {
            OutlinedButton(onClick = { showRaw = !showRaw }, modifier = Modifier.padding(top = 6.dp)) { Text(if (showRaw) "Hide raw text" else "Show raw text") }
            if (showRaw) Text(Prefs.watchRaw.take(2500), fontSize = androidx.compose.ui.unit.TextUnit(11f, androidx.compose.ui.unit.TextUnitType.Sp), color = ink.copy(alpha = 0.6f))
        }
        Text("EV opens NoiseFit, reads the numbers it shows, and comes back. It uses the Accessibility permission, needs no account, and nothing leaves the phone except what you ask EV to send.",
            Modifier.padding(top = 8.dp), color = ink.copy(alpha = 0.6f))
    }
}

/** The "which app?" list: every app with a launcher icon, searchable. The chosen one is remembered. */
@Composable
fun WatchAppPicker(onPick: (String, String) -> Unit, onClose: () -> Unit) {
    val ctx = LocalContext.current
    var q by remember { mutableStateOf("") }
    val apps = remember { WatchReader.apps(ctx) }
    val shown = apps.filter { q.isBlank() || it.first.contains(q, ignoreCase = true) }
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text("Which app shows your watch data?") },
        text = {
            Column {
                OutlinedTextField(q, { q = it }, singleLine = true, label = { Text("Search apps") })
                LazyColumn(Modifier.heightIn(max = 320.dp).padding(top = 8.dp)) {
                    items(shown) { a ->
                        TextButton(onClick = { onPick(a.first, a.second) }, modifier = Modifier.fillMaxWidth()) { Text(a.first, modifier = Modifier.fillMaxWidth()) }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onClose) { Text("Cancel") } },
    )
}

/** Baymax's care panel: pick the watch app, let EV open and read it, and have Baymax study the numbers. */
@Composable
fun BaymaxWatch(accent: androidx.compose.ui.graphics.Color) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val ink = androidx.compose.ui.graphics.Color(0xFFD8ECF4)
    val small = androidx.compose.ui.unit.TextUnit(11f, androidx.compose.ui.unit.TextUnitType.Sp)
    var items by remember { mutableStateOf(WatchReader.items()) }
    var msg by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var picking by remember { mutableStateOf(false) }
    var appName by remember { mutableStateOf(WatchReader.chosen(ctx)?.first ?: "") }
    var study by remember { mutableStateOf(Prefs.watchStudy) }

    suspend fun readAndStudy() {
        busy = true; msg = "Opening $appName and reading it…"
        msg = WatchReader.refresh(ctx); items = WatchReader.items()
        if (Prefs.watchRaw.isNotBlank() && Prefs.watchTs > 0 && System.currentTimeMillis() - Prefs.watchTs < 120_000) {
            msg += " Studying the data…"
            study = WatchReader.study(ctx)
            msg = "Done."
        }
        busy = false
    }

    PanelTitle("MY WATCH")
    androidx.compose.material3.Text(
        if (appName.isBlank()) "Watch app: not chosen yet" else "Watch app: $appName",
        fontSize = androidx.compose.ui.unit.TextUnit(12f, androidx.compose.ui.unit.TextUnitType.Sp), color = ink)
    if (Prefs.watchTs > 0) androidx.compose.material3.Text(
        "Last read " + SimpleDateFormat("d MMM HH:mm", Locale.getDefault()).format(Date(Prefs.watchTs)),
        fontSize = androidx.compose.ui.unit.TextUnit(10f, androidx.compose.ui.unit.TextUnitType.Sp), color = ink.copy(alpha = 0.6f))
    items.forEach { (k, v) ->
        Row(Modifier.fillMaxWidth().padding(vertical = 2.dp), horizontalArrangement = Arrangement.SpaceBetween) {
            androidx.compose.material3.Text(k, color = ink, fontSize = androidx.compose.ui.unit.TextUnit(12f, androidx.compose.ui.unit.TextUnitType.Sp), modifier = Modifier.weight(1f))
            androidx.compose.material3.Text(v, color = accent, fontSize = androidx.compose.ui.unit.TextUnit(12f, androidx.compose.ui.unit.TextUnitType.Sp))
        }
    }
    EvButton(if (appName.isBlank()) "Choose watch app" else "Change watch app", accent = accent) { picking = true }
    EvButton(if (busy) "Working…" else "Read and study my watch data", accent = accent) {
        if (busy) return@EvButton
        if (appName.isBlank()) picking = true          // no app yet: ask which one first
        else scope.launch { readAndStudy() }
    }
    if (Prefs.watchRaw.isNotBlank() && !busy) EvButton("Study my data again", accent = accent) {
        busy = true; msg = "Studying the data…"
        scope.launch { study = WatchReader.study(ctx); msg = ""; busy = false }
    }
    if (msg.isNotEmpty()) androidx.compose.material3.Text(msg, color = ink.copy(alpha = 0.8f), fontSize = small)
    if (study.isNotBlank()) {
        PanelTitle("BAYMAX STUDIED YOUR DATA")
        androidx.compose.material3.Text(study, color = ink, fontSize = androidx.compose.ui.unit.TextUnit(12f, androidx.compose.ui.unit.TextUnitType.Sp))
        if (Prefs.watchStudyTs > 0) androidx.compose.material3.Text(
            SimpleDateFormat("d MMM HH:mm", Locale.getDefault()).format(Date(Prefs.watchStudyTs)) + ". General tips only, not a diagnosis.",
            fontSize = androidx.compose.ui.unit.TextUnit(10f, androidx.compose.ui.unit.TextUnitType.Sp), color = ink.copy(alpha = 0.6f))
    }
    if (items.isNotEmpty()) EvButton("Ask Baymax about my numbers", accent = accent) {
        Ui.input = "Here are my watch numbers: ${WatchReader.summary()}. Give me general care tips from them, no diagnosis: "
    }
    if (picking) WatchAppPicker(
        onPick = { label, pkg ->
            Prefs.watchPkg = pkg; appName = label; picking = false
            msg = "Watch app set to $label. Press Read and study my watch data."
        },
        onClose = { picking = false })
}
