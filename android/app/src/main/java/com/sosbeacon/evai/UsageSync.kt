package com.sosbeacon.evai

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.security.SecureRandom
import java.text.SimpleDateFormat
import java.util.Base64
import java.util.Date
import java.util.Locale
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/** One day of one device: total ms and the top apps. */
data class DayUsage(val day: String, val totalMs: Long, val apps: List<Pair<String, Long>>, val scrolled: Int = 0, val watched: Int = 0)

/** Shares app names and times (nothing else) with the paired laptop, encrypted with a key from the pairing code. */
object UsageSync {
    private val AAD = "ev-usage".toByteArray()

    private fun id(): String? = DeviceCode.decode(DeviceCode.mine())
    private fun key(id: String) = SecretKeySpec(MessageDigest.getInstance("SHA-256").digest("ev-usage|$id".toByteArray()), "AES")
    private fun topic(id: String, who: String) = "${DeviceCode.topic(id)}-usage-$who"

    fun seal(id: String, text: String): String {
        val nonce = ByteArray(12).also { SecureRandom().nextBytes(it) }
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, key(id), GCMParameterSpec(128, nonce))
        c.updateAAD(AAD)
        return Base64.getEncoder().encodeToString(nonce + c.doFinal(text.toByteArray()))
    }

    fun unseal(id: String, b64: String): String? = try {
        val raw = Base64.getDecoder().decode(b64.trim())
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.DECRYPT_MODE, key(id), GCMParameterSpec(128, raw.copyOfRange(0, 12)))
        c.updateAAD(AAD)
        String(c.doFinal(raw, 12, raw.size - 12))
    } catch (e: Exception) { null }

    /** This phone's last 7 days, oldest first. */
    fun build(c: Context): List<DayUsage> {
        val fmt = SimpleDateFormat("yyyy-MM-dd", Locale.US)
        return (6 downTo 0).map { d ->
            val from = Usage.startOfDay(d)
            val to = if (d > 0) Usage.startOfDay(d - 1) else System.currentTimeMillis()
            val apps = Usage.perApp(c, from, to)
            DayUsage(fmt.format(Date(from)), apps.sumOf { it.second },
                apps.take(5).map { Usage.label(c, it.first).take(24) to it.second },
                ScrollStore.total(d), ScrollStore.totalWatched(d))
        }
    }

    fun push(c: Context, days: List<DayUsage>): Boolean {
        val id = id() ?: return false
        val arr = JSONArray()
        days.forEach { d ->
            arr.put(JSONObject().put("d", d.day).put("t", d.totalMs / 1000).put("s", d.scrolled).put("sw", d.watched)
                .put("a", JSONArray().also { a -> d.apps.forEach { a.put(JSONArray().put(it.first).put(it.second / 1000)) } }))
        }
        val watch = JSONArray().also { w -> WatchReader.items().take(12).forEach { w.put(JSONArray().put(it.first.take(40)).put(it.second.take(40))) } }
        val body = JSONObject().put("v", 1).put("from", "phone").put("ts", System.currentTimeMillis() / 1000).put("days", arr)
            .put("w", watch).put("wt", Prefs.watchTs / 1000).toString()
        return try {
            val u = URL("${Prefs.server.trimEnd('/')}/${topic(id, "phone")}")
            val con = u.openConnection() as HttpURLConnection
            con.requestMethod = "POST"; con.doOutput = true; con.connectTimeout = 8000; con.readTimeout = 8000
            con.setRequestProperty("Content-Type", "text/plain")
            con.outputStream.use { it.write(seal(id, body).toByteArray()) }
            (con.responseCode in 200..299).also { con.disconnect() }
        } catch (e: Exception) { false }
    }

    /** The laptop's latest summary (last 12 hours), oldest day first, plus when it was made (epoch seconds); null if none. */
    fun pull(): Pair<Long, List<DayUsage>>? {
        val id = id() ?: return null
        return try {
            val u = URL("${Prefs.server.trimEnd('/')}/${topic(id, "pc")}/json?poll=1&since=12h")
            val con = u.openConnection() as HttpURLConnection
            con.connectTimeout = 8000; con.readTimeout = 8000
            val lines = con.inputStream.bufferedReader().readLines()
            con.disconnect()
            for (line in lines.asReversed()) {
                val ev = try { JSONObject(line) } catch (e: Exception) { continue }
                if (ev.optString("event") != "message") continue
                val txt = unseal(id, ev.optString("message")) ?: continue
                val o = JSONObject(txt)
                if (o.optString("from") != "pc") continue
                val days = o.getJSONArray("days")
                return o.optLong("ts") to (0 until days.length()).map { i ->
                    val d = days.getJSONObject(i)
                    val a = d.optJSONArray("a") ?: JSONArray()
                    DayUsage(d.optString("d"), d.optLong("t") * 1000,
                        (0 until a.length()).map { j -> a.getJSONArray(j).let { it.getString(0) to it.getLong(1) * 1000 } },
                        d.optInt("s"), d.optInt("sw"))
                }
            }
            null
        } catch (e: Exception) { null }
    }
}
