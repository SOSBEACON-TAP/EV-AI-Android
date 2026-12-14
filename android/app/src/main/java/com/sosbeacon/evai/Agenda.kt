package com.sosbeacon.evai

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** TOOLS > Agenda: what is coming up on your Google Calendar, and a small form to add an event (same as AGENDA on the computer). */
@Composable
fun AgendaScreen() {
    val scope = rememberCoroutineScope()
    val fmt = remember { SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()) }
    var days by remember { mutableIntStateOf(7) }
    var tick by remember { mutableIntStateOf(0) }
    var text by remember { mutableStateOf("Reading your calendar...") }
    var title by remember { mutableStateOf("") }
    var whenText by remember { mutableStateOf(fmt.format(Date(System.currentTimeMillis() + 3_600_000L))) }
    var minutes by remember { mutableStateOf("60") }
    var note by remember { mutableStateOf("") }
    LaunchedEffect(days, tick) {
        if (!Google.signedIn()) { text = "Sign in with Google first: Settings, Google account."; return@LaunchedEffect }
        text = "Reading your calendar..."
        text = withContext(Dispatchers.IO) { try { Google.events(days) } catch (e: Exception) { "Could not read it: ${e.message}" } }
    }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp)) {
        Section("Coming up") {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for ((d, label) in listOf(1 to "24 h", 3 to "3 days", 7 to "7 days", 30 to "30 days")) {
                    if (d == days) Button(onClick = { days = d }) { Text(label, fontSize = 12.sp) }
                    else OutlinedButton(onClick = { days = d }) { Text(label, fontSize = 12.sp) }
                }
            }
            Text(text, Modifier.padding(top = 10.dp))
            OutlinedButton(onClick = { tick++ }, modifier = Modifier.padding(top = 6.dp)) { Text("Refresh") }
        }
        Section("Add an event") {
            OutlinedTextField(title, { title = it }, Modifier.fillMaxWidth(), singleLine = true, label = { Text("What is it? e.g. Dentist") })
            OutlinedTextField(whenText, { whenText = it }, Modifier.fillMaxWidth().padding(top = 6.dp), singleLine = true, label = { Text("When (yyyy-MM-dd HH:mm)") })
            OutlinedTextField(minutes, { minutes = it.filter { c -> c.isDigit() }.take(4) }, Modifier.fillMaxWidth().padding(top = 6.dp), singleLine = true, label = { Text("Minutes") })
            Button(onClick = {
                val start = try { fmt.parse(whenText.trim())?.time } catch (e: Exception) { null }
                if (title.isBlank()) note = "Type what the event is first."
                else if (start == null) note = "I need the time like 2026-12-20 18:30."
                else {
                    note = "Adding..."
                    scope.launch {
                        val r = withContext(Dispatchers.IO) { Google.addEvent(title.trim(), start, (minutes.toIntOrNull() ?: 60).coerceIn(5, 1440)) }
                        note = r
                        if (r.startsWith("Added")) { title = ""; tick++ }
                    }
                }
            }, modifier = Modifier.padding(top = 8.dp)) { Text("Add to my calendar") }
            if (note.isNotEmpty()) Text(note, Modifier.padding(top = 6.dp))
        }
        Text("Uses the Google account in Settings. EV only reads and adds events; it never deletes or changes your existing ones.",
            color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.6f))
    }
}

/** TOOLS > Scheduled: messages waiting to be sent later, with a Cancel button (same as SCHEDULED on the computer). */
@Composable
fun ScheduledScreen() {
    val ctx = LocalContext.current
    var tick by remember { mutableIntStateOf(0) }
    val list = remember(tick) { Store.sends().sortedBy { it.at } }
    val whenFmt = remember { SimpleDateFormat("EEE d MMM, HH:mm", Locale.getDefault()) }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp)) {
        Section("Waiting to be sent") {
            if (list.isEmpty()) Text("Nothing is scheduled. Say \"WhatsApp Mom tomorrow at 9 am: good morning\", or use Send later in Email or WhatsApp.")
            for (x in list) {
                Column(Modifier.padding(bottom = 12.dp)) {
                    Text("${x.kind.uppercase()} to ${x.to}", fontSize = 13.sp)
                    Text(whenFmt.format(Date(x.at)) + (if (x.subject.isNotBlank()) "  -  ${x.subject}" else ""), fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.primary)
                    Text(x.body.take(140), fontSize = 12.sp)
                    OutlinedButton(onClick = { SendLater.cancel(ctx, x.id); tick++ }, modifier = Modifier.padding(top = 4.dp)) { Text("Cancel this") }
                }
            }
            OutlinedButton(onClick = { tick++ }) { Text("Refresh") }
        }
        Text(if (Google.signedIn()) "Emails go out by themselves at their time (sent through your Google account). SMS goes out by itself; WhatsApp opens with a notification."
             else "SMS goes out by itself. WhatsApp and email open with a notification when it is time (sign in with Google in Settings and email goes out by itself too).",
            color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.6f))
    }
}
