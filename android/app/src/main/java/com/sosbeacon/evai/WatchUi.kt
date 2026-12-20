package com.sosbeacon.evai

import androidx.compose.foundation.layout.Arrangement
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
    Section("Watch (from the NoiseFit app)") {
        if (Prefs.watchTs > 0) Text("Last read " + SimpleDateFormat("d MMM HH:mm", Locale.getDefault()).format(Date(Prefs.watchTs)), color = ink.copy(alpha = 0.6f))
        if (items.isEmpty()) Text("No watch numbers yet. Press Read my watch.", color = ink)
        items.forEach { (k, v) ->
            Row(Modifier.fillMaxWidth().padding(vertical = 2.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(k, color = ink, modifier = Modifier.weight(1f)); Text(v, color = ink)
            }
        }
        Button(enabled = !busy, modifier = Modifier.padding(top = 8.dp), onClick = {
            busy = true; msg = "Opening NoiseFit and reading it…"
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
