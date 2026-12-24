package com.sosbeacon.evai

import android.content.Context
import android.content.Intent
import android.provider.Settings
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/** Counts short videos you swipe through in YouTube Shorts, Instagram Reels and TikTok. Counts stay on this phone. */
object ScrollStore {
    private val sp get() = EvApp.ctx.getSharedPreferences("scrolls", Context.MODE_PRIVATE)
    private fun day(daysAgo: Int = 0): String {
        val cal = Calendar.getInstance(); cal.add(Calendar.DAY_OF_YEAR, -daysAgo)
        return SimpleDateFormat("yyyy-MM-dd", Locale.US).format(cal.time)
    }

    var enabled: Boolean
        get() = sp.getBoolean("enabled", true)
        set(v) { sp.edit().putBoolean("enabled", v).apply() }

    fun count(app: String, daysAgo: Int = 0): Int = sp.getInt("${day(daysAgo)}|$app", 0)
    val APPS = listOf("YouTube Shorts", "Instagram Reels", "TikTok")
    fun total(daysAgo: Int = 0): Int = APPS.sumOf { count(it, daysAgo) }

    /** Scrolled = every short that came on screen. Watched = it was still on screen WATCH_SECONDS later. */
    const val WATCH_SECONDS = 10
    fun watched(app: String, daysAgo: Int = 0): Int = sp.getInt("${day(daysAgo)}|$app|w", 0)
    fun totalWatched(daysAgo: Int = 0): Int = APPS.sumOf { watched(it, daysAgo) }
    fun addWatched(app: String) {
        val k = "${day()}|$app|w"
        sp.edit().putInt(k, sp.getInt(k, 0) + 1).apply()
    }

    /** Adds one swipe and returns today's total. Old days are cleaned up. */
    fun add(app: String): Int {
        val k = "${day()}|$app"
        val e = sp.edit().putInt(k, sp.getInt(k, 0) + 1)
        val keep = (0..13).map { day(it) }.toSet()
        for (key in sp.all.keys) if (key != "enabled" && key.substringBefore('|') !in keep) e.remove(key)
        e.apply()
        return total()
    }

    fun summary(): String {
        val t = total()
        if (t == 0) return "No short videos counted yet today."
        val w = totalWatched()
        return "Today you scrolled $t short videos: " + APPS.filter { count(it) > 0 }.joinToString(", ") { "${count(it)} on $it" } +
            (if (w > 0) ". You watched $w of them for $WATCH_SECONDS seconds or more." else ".")
    }
}

object ShortsCounter {
    private var last = 0L
    private val handler = Handler(Looper.getMainLooper())

    private fun appFor(pkg: String): String? = when (pkg) {
        "com.google.android.youtube" -> "YouTube Shorts"
        "com.instagram.android" -> "Instagram Reels"
        "com.zhiliaoapp.musically", "com.ss.android.ugc.trill" -> "TikTok"
        else -> null
    }

    @Volatile var debug = "No scroll seen yet from YouTube, Instagram or TikTok."

    private val PAGER = Regex("reel|short|clip|pager|video_feed|feed_viewpager", RegexOption.IGNORE_CASE)

    /** True when the open screen is a short-video feed (the scroll event itself often carries no useful id). */
    private fun inShortFeed(root: AccessibilityNodeInfo?, depth: Int = 0, budget: IntArray = intArrayOf(300)): Boolean {
        if (root == null || depth > 12 || budget[0]-- <= 0) return false
        if (PAGER.containsMatchIn(root.viewIdResourceName ?: "")) return true
        for (i in 0 until root.childCount) if (inShortFeed(root.getChild(i), depth + 1, budget)) return true
        return false
    }

    /** Called for every accessibility event. A swipe is a vertical scroll or page change inside the short-video pager. */
    fun onEvent(c: Context, e: AccessibilityEvent) {
        if (!ScrollStore.enabled) return
        if (e.eventType == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED) { onContent(c, e); return }
        if (e.eventType != AccessibilityEvent.TYPE_VIEW_SCROLLED) return
        val app = appFor(e.packageName?.toString() ?: return) ?: return
        val pageChange = e.fromIndex >= 0 && e.toIndex >= 0 && e.fromIndex != e.toIndex
        val vertical = e.scrollDeltaY != 0 || (e.scrollDeltaX == 0 && e.scrollY != 0) || pageChange
        val idText = (e.source?.viewIdResourceName ?: "") + " " + (e.className ?: "")
        debug = "$app: scroll dy=${e.scrollDeltaY} dx=${e.scrollDeltaX} y=${e.scrollY} from=${e.fromIndex} to=${e.toIndex} id=$idText"
        if (!vertical) return                                                 // sideways scroll or nothing moved
        if (app != "TikTok" && !PAGER.containsMatchIn(idText)) {              // other apps also scroll normal feeds
            val root = try { e.source?.window?.root } catch (x: Exception) { null }
            if (!inShortFeed(root ?: (EvAccess.instance?.rootInActiveWindow))) return
        }
        val now = System.currentTimeMillis()
        if (now - last < 600) return                                          // one swipe makes several events
        last = now
        count(c, app, "")
    }

    private var watchApp = ""
    private val watchCheck = Runnable { checkWatched() }

    /** 10 seconds after a short came on screen: if no newer short has come and the same feed is still open, that short was watched. */
    private fun checkWatched() {
        val app = watchApp
        if (app.isEmpty() || !ScrollStore.enabled) return
        if (System.currentTimeMillis() - counted < (ScrollStore.WATCH_SECONDS * 1000L - 500L)) return
        val root = try { EvAccess.instance?.rootInActiveWindow } catch (_: Exception) { null } ?: return
        if (appFor(root.packageName?.toString() ?: "") != app) return
        if (!inShortFeed(root)) return
        watchApp = ""                                                         // once per short
        ScrollStore.addWatched(app)
    }

    private fun count(c: Context, app: String, how: String) {
        val total = ScrollStore.add(app)
        counted = System.currentTimeMillis()
        watchApp = app
        handler.removeCallbacks(watchCheck)
        handler.postDelayed(watchCheck, ScrollStore.WATCH_SECONDS * 1000L)
        debug += "  -> counted ($total)$how"
        if (total % 25 == 0) {
            val msg = "You have scrolled $total short videos today."
            handler.post { Toast.makeText(c, msg, Toast.LENGTH_LONG).show(); if (Prefs.speak) Voice.speak(msg) }
        }
    }

    // ---- second way to count: YouTube (and Reels) often send no scroll numbers, so also notice the short itself changing
    @Volatile private var counted = 0L
    private var sig = ""
    private var sigApp = ""
    private var lastScan = 0L
    private val NOISE = Regex("like|comment|share|count|time|progress|seek|subscribe|remix|more|mute|volume", RegexOption.IGNORE_CASE)

    private fun texts(n: AccessibilityNodeInfo?, out: MutableList<String>, depth: Int = 0, budget: IntArray = intArrayOf(400)) {
        if (n == null || depth > 14 || budget[0]-- <= 0) return
        val id = n.viewIdResourceName ?: ""
        val t = (n.text?.toString() ?: "").trim()
        if (t.length in 3..140 && !NOISE.containsMatchIn(id) && t.any { it.isLetter() }) out.add(t)
        for (i in 0 until n.childCount) texts(n.getChild(i), out, depth + 1, budget)
    }

    /** The screen changed. In a short-video feed, a new channel/title on screen means a new short. */
    private fun onContent(c: Context, e: AccessibilityEvent) {
        val app = appFor(e.packageName?.toString() ?: return) ?: return
        if (app == "TikTok") return                                          // TikTok already counts well from scrolls
        val now = System.currentTimeMillis()
        if (now - lastScan < 500) return
        lastScan = now
        val root = EvAccess.instance?.rootInActiveWindow ?: return
        if (root.packageName?.toString() != e.packageName?.toString()) return
        if (!inShortFeed(root)) { sig = ""; return }
        val list = ArrayList<String>(); texts(root, list)
        val handle = list.firstOrNull { it.startsWith("@") } ?: ""
        val title = list.filter { !it.startsWith("@") }.maxByOrNull { it.length } ?: ""
        val now2 = "$handle|$title"
        if (handle.isEmpty() && title.isEmpty()) return
        val old = sig; val oldApp = sigApp
        sig = now2; sigApp = app
        debug = "$app: in short feed, now showing [${now2.take(70)}]"
        if (old.isEmpty() || oldApp != app || old == now2) return           // first look, or the same short
        if (now - counted < 1500 || now - last < 1500) return                // the scroll event already counted this swipe
        last = now
        count(c, app, " (new short seen)")
    }
}

@Composable
fun ScrollsScreen() {
    val ctx = LocalContext.current
    var tick by remember { mutableIntStateOf(0) }
    var on by remember { mutableStateOf(ScrollStore.enabled) }
    val access = remember(tick) { EvAccess.enabled(ctx) }
    LaunchedEffect(Unit) { while (true) { kotlinx.coroutines.delay(2000); tick++ } }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp)) {
        Section("Short-video scroll counter") {
            Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                Switch(on, { on = it; ScrollStore.enabled = it })
                Spacer(Modifier.width(10.dp))
                Text(if (on) "Counting" else "Off")
            }
            key(tick) {
                Text("${ScrollStore.total()}", fontSize = 48.sp, color = MaterialTheme.colorScheme.primary)
                Text("short videos scrolled today")
                ScrollStore.APPS.forEach { Text("$it: ${ScrollStore.count(it)} scrolled, ${ScrollStore.watched(it)} watched", Modifier.padding(top = 4.dp)) }
                Text("${ScrollStore.totalWatched()} watched (on screen ${ScrollStore.WATCH_SECONDS} seconds or more)", Modifier.padding(top = 6.dp))
            }
            if (!access) {
                Text("Turn on the EV AI Accessibility setting so EV can see swipes.", Modifier.padding(top = 10.dp), color = MaterialTheme.colorScheme.error)
                Button(onClick = { ctx.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }, modifier = Modifier.padding(top = 6.dp)) { Text("Open Accessibility settings") }
            }
            OutlinedButton(onClick = { tick++ }, modifier = Modifier.padding(top = 6.dp)) { Text("Refresh") }
        }
        Section("What EV last saw") {
            key(tick) { Text(ShortsCounter.debug, fontSize = 11.sp, color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.6f)) }
        }
        Section("Last 7 days") {
            key(tick) { for (d in 0..6) {
                val cal = Calendar.getInstance(); cal.add(Calendar.DAY_OF_YEAR, -d)
                Text(SimpleDateFormat("EEE d MMM", Locale.getDefault()).format(Date(cal.timeInMillis)) + ":  ${ScrollStore.total(d)} scrolled, ${ScrollStore.totalWatched(d)} watched")
            } }
        }
        Text("EV counts a swipe when the short-video feed scrolls. It does not read what you watch. Apps change their screens, so the count can be a little off. EV says a number every 25 videos.",
            color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.6f))
    }
}
