package com.sosbeacon.evai

import android.content.Context
import android.content.Intent
import android.content.IntentSender
import android.util.Base64
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.AuthorizationResult
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.common.api.Scope
import com.google.android.gms.tasks.Tasks
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.TimeUnit

/**
 * Sign in with Google (the "Choose an account" screen). EV can then send email through Gmail by itself, add and read calendar events
 * and look up Google contacts. Nothing is sent anywhere except to Google; the phone only keeps the account's email address.
 *
 * It uses Google's on-device Authorization API, so there is no password, no client secret and no key inside the app: Google knows the app
 * by its package name and signing key (see GOOGLE_ANDROID_SETUP.md).
 */
object Google {
    private val SCOPES = listOf(
        "https://www.googleapis.com/auth/gmail.send",
        "https://www.googleapis.com/auth/calendar.events",
        "https://www.googleapis.com/auth/contacts.readonly",
        "email",
    )

    fun signedIn() = Prefs.googleEmail.isNotEmpty()

    private fun request(): AuthorizationRequest =
        AuthorizationRequest.builder().setRequestedScopes(SCOPES.map { Scope(it) }).build()

    /** Starts sign-in. Google's account chooser is shown through [launch]; [done] gets a short message when it finishes. */
    fun begin(ctx: Context, launch: (IntentSender) -> Unit, done: (String) -> Unit) {
        Identity.getAuthorizationClient(ctx).authorize(request())
            .addOnSuccessListener { r ->
                val pi = r.pendingIntent
                if (r.hasResolution() && pi != null) launch(pi.intentSender)
                else Thread { finish(r, done) }.start()
            }
            .addOnFailureListener { e -> done("Google sign-in failed: ${e.message ?: e.javaClass.simpleName}") }
    }

    /** The account chooser came back. */
    fun fromIntent(ctx: Context, data: Intent?, done: (String) -> Unit) {
        try {
            val r = Identity.getAuthorizationClient(ctx).getAuthorizationResultFromIntent(data)
            Thread { finish(r, done) }.start()
        } catch (e: Exception) {
            done("Sign-in was cancelled or failed: ${e.message ?: e.javaClass.simpleName}")
        }
    }

    private fun finish(r: AuthorizationResult, done: (String) -> Unit) {
        val token = r.accessToken
        if (token == null) { done("Google did not give access."); return }
        val email = try { JSONObject(get("https://www.googleapis.com/oauth2/v3/userinfo", token).second).optString("email") } catch (e: Exception) { "" }
        Prefs.googleEmail = email.ifBlank { "your Google account" }
        done("Signed in as ${Prefs.googleEmail}.")
    }

    fun signOut() { Prefs.googleEmail = "" }

    /** A fresh access token without any screen (works while the phone is locked), or null when sign-in is needed again. Call off the main thread. */
    fun token(): String? {
        if (!signedIn()) return null
        return try {
            val r = Tasks.await(Identity.getAuthorizationClient(EvApp.ctx).authorize(request()), 25, TimeUnit.SECONDS)
            if (r.hasResolution()) null else r.accessToken
        } catch (e: Exception) { null }
    }

    // ---------------- tiny HTTP helper ----------------
    private fun call(method: String, url: String, token: String, body: String? = null): Pair<Int, String> {
        val c = URL(url).openConnection() as HttpURLConnection
        c.requestMethod = method
        c.connectTimeout = 20000; c.readTimeout = 30000
        c.setRequestProperty("Authorization", "Bearer $token")
        if (body != null) {
            c.doOutput = true
            c.setRequestProperty("Content-Type", "application/json; charset=UTF-8")
            c.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
        }
        val code = c.responseCode
        val text = (if (code in 200..299) c.inputStream else c.errorStream)?.bufferedReader()?.use { it.readText() } ?: ""
        return code to text
    }
    private fun get(url: String, token: String) = call("GET", url, token)
    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")
    private fun b64(s: String) = Base64.encodeToString(s.toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
    private fun oneLine(s: String) = s.replace("\r", " ").replace("\n", " ").trim()
    private const val NEED = "Sign in with Google first: Settings, Google account."
    private const val EXPIRED = "Google needs you to sign in again: Settings, Google account."

    // ---------------- Gmail ----------------
    /** Sends [body] from the signed-in Gmail account. Returns null on success, otherwise a message. */
    fun sendMail(to: String, subject: String, body: String): String? {
        val t = token() ?: return if (signedIn()) EXPIRED else NEED
        val raw = "To: ${oneLine(to)}\r\nSubject: =?UTF-8?B?${b64(oneLine(subject))}?=\r\nMIME-Version: 1.0\r\n" +
            "Content-Type: text/plain; charset=UTF-8\r\nContent-Transfer-Encoding: base64\r\n\r\n" +
            Base64.encodeToString(body.toByteArray(Charsets.UTF_8), Base64.CRLF)
        val payload = JSONObject().put("raw", Base64.encodeToString(raw.toByteArray(Charsets.UTF_8), Base64.URL_SAFE or Base64.NO_WRAP))
        val (code, text) = call("POST", "https://gmail.googleapis.com/gmail/v1/users/me/messages/send", t, payload.toString())
        return if (code in 200..299) null else "Gmail refused it ($code): ${text.take(160)}"
    }

    // ---------------- Calendar ----------------
    private val localIso get() = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ssXXX", Locale.US)
    private fun utcIso(ms: Long) = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }.format(Date(ms))

    fun addEvent(title: String, startMs: Long, minutes: Int): String {
        val t = token() ?: return if (signedIn()) EXPIRED else NEED
        val tz = TimeZone.getDefault().id
        val ev = JSONObject().put("summary", title)
            .put("start", JSONObject().put("dateTime", localIso.format(Date(startMs))).put("timeZone", tz))
            .put("end", JSONObject().put("dateTime", localIso.format(Date(startMs + minutes * 60_000L))).put("timeZone", tz))
        val (code, text) = call("POST", "https://www.googleapis.com/calendar/v3/calendars/primary/events", t, ev.toString())
        return if (code in 200..299) "Added \"$title\" to your Google Calendar for " +
            SimpleDateFormat("EEE d MMM, HH:mm", Locale.getDefault()).format(Date(startMs)) + "."
        else "Calendar refused it ($code): ${text.take(160)}"
    }

    /** Events from now until [days] days ahead, one per line. */
    fun events(days: Int): String {
        val t = token() ?: return if (signedIn()) EXPIRED else NEED
        val now = System.currentTimeMillis()
        val url = "https://www.googleapis.com/calendar/v3/calendars/primary/events?singleEvents=true&orderBy=startTime&maxResults=25" +
            "&timeMin=${enc(utcIso(now))}&timeMax=${enc(utcIso(now + days * 86_400_000L))}"
        val (code, text) = get(url, t)
        if (code !in 200..299) return "Calendar refused it ($code): ${text.take(160)}"
        val items = JSONObject(text).optJSONArray("items") ?: JSONArray()
        if (items.length() == 0) return "Nothing on your calendar for the next ${if (days == 1) "day" else "$days days"}."
        val out = StringBuilder()
        for (i in 0 until items.length()) {
            val e = items.getJSONObject(i); val s = e.optJSONObject("start") ?: continue
            val dt = s.optString("dateTime")
            val whenText = if (dt.isNotEmpty()) {
                try { SimpleDateFormat("EEE d MMM HH:mm", Locale.getDefault()).format(localIso.parse(dt)!!) } catch (ex: Exception) { dt }
            } else s.optString("date") + " (all day)"
            out.append(whenText).append("  ").append(e.optString("summary", "(no title)")).append('\n')
        }
        return out.toString().trim()
    }

    // ---------------- Contacts ----------------
    data class Person(val name: String, val email: String, val phone: String)

    fun people(query: String): List<Person>? {
        val t = token() ?: return null
        val (code, text) = get("https://people.googleapis.com/v1/people/me/connections?personFields=names,emailAddresses,phoneNumbers&pageSize=1000", t)
        if (code !in 200..299) return null
        val arr = JSONObject(text).optJSONArray("connections") ?: return emptyList()
        val q = query.trim().lowercase()
        val out = mutableListOf<Person>()
        for (i in 0 until arr.length()) {
            val p = arr.getJSONObject(i)
            val name = p.optJSONArray("names")?.optJSONObject(0)?.optString("displayName").orEmpty()
            val mail = p.optJSONArray("emailAddresses")?.optJSONObject(0)?.optString("value").orEmpty()
            val tel = p.optJSONArray("phoneNumbers")?.optJSONObject(0)?.optString("value").orEmpty()
            if (name.isEmpty() && mail.isEmpty()) continue
            if (q.isEmpty() || name.lowercase().contains(q) || mail.lowercase().contains(q)) out.add(Person(name.ifEmpty { mail }, mail, tel))
        }
        return out.sortedBy { it.name.lowercase() }
    }

    /** "Priya" -> priya@example.com (first match with an email), or null. */
    fun emailFor(name: String): String? = try { people(name)?.firstOrNull { it.email.isNotEmpty() }?.email } catch (e: Exception) { null }
}
