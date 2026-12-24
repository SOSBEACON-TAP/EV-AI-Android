package com.sosbeacon.evai

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.view.accessibility.AccessibilityNodeInfo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/**
 * Smartwatch numbers without any account or cloud link: EV opens the watch's own app (NoiseFit) on this phone, reads the text on its screens
 * with the accessibility service the user already allows, and has the AI pick out the health numbers. Everything stays on the phone.
 */
object WatchReader {
    /** The watch app's package, found by its name in the launcher. */
    fun findApp(c: Context): Pair<String, String>? {
        val pm = c.packageManager
        val apps = pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
            .map { it.loadLabel(pm).toString() to it.activityInfo.packageName }
        return apps.firstOrNull { it.first.lowercase().replace(" ", "") == "noisefit" }
            ?: apps.firstOrNull { it.first.lowercase().contains("noisefit") || it.second.lowercase().contains("noisefit") }
            ?: apps.firstOrNull { it.first.lowercase().startsWith("noise") }
    }

    /** Every app with a launcher icon (label, package), A to Z, for the "which app?" picker. */
    fun apps(c: Context): List<Pair<String, String>> {
        val pm = c.packageManager
        return pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
            .map { it.loadLabel(pm).toString() to it.activityInfo.packageName }
            .filter { it.second != c.packageName }
            .distinctBy { it.second }
            .sortedBy { it.first.lowercase() }
    }

    /** The app to read: the one the user chose (if it is still installed), otherwise NoiseFit. */
    fun chosen(c: Context): Pair<String, String>? {
        val pkg = Prefs.watchPkg
        if (pkg.isNotBlank()) {
            val pm = c.packageManager
            if (pm.getLaunchIntentForPackage(pkg) != null) {
                val label = try { pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString() } catch (_: Exception) { pkg }
                return label to pkg
            }
        }
        return findApp(c)
    }

    fun items(): List<Pair<String, String>> = try {
        val a = JSONArray(Prefs.watchJson)
        (0 until a.length()).map { a.getJSONObject(it).let { o -> o.optString("label") to o.optString("value") } }
    } catch (e: Exception) { emptyList() }

    /** One line for the AI or for speech. */
    fun summary(): String = items().joinToString("; ") { "${it.first}: ${it.second}" }

    /** Opens the watch app, reads it, and saves the numbers. Returns a plain-words result. */
    suspend fun refresh(c: Context): String = withContext(Dispatchers.Default) {
        val svc = EvAccess.instance
        if (svc == null || !EvAccess.enabled(c)) return@withContext "Turn on EV AI in the phone's Accessibility settings first (Settings, Permissions)."
        val app = chosen(c) ?: return@withContext "Choose your watch app first (Choose watch app)."
        val launch = c.packageManager.getLaunchIntentForPackage(app.second) ?: return@withContext "I can't open ${app.first}."
        c.startActivity(launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        var waited = 0
        while (waited < 12000 && !svc.inPackage(app.second)) { delay(400); waited += 400 }
        if (!svc.inPackage(app.second)) return@withContext "${app.first} didn't open in time. Try again."
        delay(2500)                                         // let the numbers load
        val seen = LinkedHashSet<String>()
        for (page in 0 until 5) {
            val before = seen.size
            seen.addAll(svc.screenTexts(app.second))
            if (page > 0 && seen.size == before) break
            if (!svc.scrollForward(app.second)) break
            delay(1300)
        }
        c.startActivity(Intent(c, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT))
        if (seen.isEmpty()) return@withContext "${app.first} opened but showed me no readable text. (If you send me a screenshot of its home screen I can adapt.)"
        val raw = seen.joinToString("\n").take(6000)
        Prefs.watchRaw = raw
        Prefs.watchTs = System.currentTimeMillis()
        if (Prefs.apiKey.isBlank()) { Prefs.watchJson = "[]"; return@withContext "Read ${app.first}, but I need an AI key (Settings) to pick out the numbers. The raw text is saved." }
        val found = try { Ai.oneShot(
            "You read text copied from a smartwatch companion app. Pick out the health numbers only (steps, distance, calories, heart rate, resting heart rate, SpO2, sleep duration and stages, stress, blood pressure, temperature, workouts). " +
                "Ignore menus, ads and settings text. Reply with ONLY JSON: {\"items\":[{\"label\":\"Steps\",\"value\":\"5,234\"}]}. Use the app's own wording for values and keep units. If a number is for a different day than today, put the day in the label.",
            raw) } catch (e: Exception) { return@withContext "Read ${app.first}, but the AI couldn't sort the numbers (${e.message}). The raw text is saved." }
        val arr = try {
            val t = found.substringAfter('{', "").let { "{$it" }.substringBeforeLast('}', "") + "}"
            JSONObject(t).optJSONArray("items") ?: JSONArray()
        } catch (e: Exception) { JSONArray() }
        Prefs.watchJson = arr.toString()
        if (arr.length() == 0) "Read ${app.first} but found no health numbers on the screens I could see." else "Updated from ${app.first}."
    }

    /** Baymax studies the text the watch app showed: key numbers, what stands out, gentle care tips. General tips only, never a diagnosis. */
    suspend fun study(c: Context): String = withContext(Dispatchers.Default) {
        val raw = Prefs.watchRaw
        if (raw.isBlank()) return@withContext "Read your watch data first, then I can study it."
        if (Prefs.apiKey.isBlank()) return@withContext "I need an AI key (Settings) to study the data."
        val appName = chosen(c)?.first ?: "the watch app"
        try {
            val text = Ai.oneShot(
                "You are Baymax, a gentle personal health companion. Below is text copied from the screens of the smartwatch app \"$appName\". " +
                    "Study it. 1) List the key numbers you can see, with units and the day they are for. 2) Say what stands out compared with common healthy ranges for adults, and say these are general ranges. " +
                    "3) Give three short, kind care tips. 4) Say what was missing or unclear. Never diagnose and never claim certainty; if something looks worrying, suggest seeing a doctor. " +
                    "Plain words, no tables, under 170 words.",
                raw).trim()
            Prefs.watchStudy = text
            Prefs.watchStudyTs = System.currentTimeMillis()
            text
        } catch (e: Exception) { "I couldn't study the data right now (${e.message ?: e.javaClass.simpleName})." }
    }
}
