package com.sosbeacon.evai

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import org.json.JSONArray
import org.json.JSONObject
import org.vosk.LibVosk
import org.vosk.LogLevel
import org.vosk.Model
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.zip.ZipInputStream
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/** The small offline speech model used by the offline "Hey EV" engine. Downloaded once (about 36 MB) and kept on the phone. */
object VoskModelStore {
    private const val URL_ZIP = "https://alphacephei.com/vosk/models/vosk-model-small-en-in-0.4.zip"
    @Volatile private var loaded: Model? = null

    fun dir(c: Context) = File(c.filesDir, "vosk-model")
    fun ready(c: Context) = File(dir(c), "am/final.mdl").exists()

    /** Returns null on success, or a plain-words error. [onProgress] gets 0..100. */
    private val dlLock = Any()
    fun download(c: Context, onProgress: (Int) -> Unit): String? = synchronized(dlLock) {
        if (ready(c)) { onProgress(100); null } else downloadNow(c, onProgress)      // a second caller waits, then finds it already there
    }

    private fun downloadNow(c: Context, onProgress: (Int) -> Unit): String? {
        val tmpZip = File(c.cacheDir, "vosk-model.zip")
        val tmpDir = File(c.filesDir, "vosk-model.tmp")
        try {
            tmpDir.deleteRecursively()
            val con = URL(URL_ZIP).openConnection() as HttpURLConnection
            con.connectTimeout = 15000; con.readTimeout = 30000
            if (con.responseCode !in 200..299) return "The model download failed (HTTP ${con.responseCode})."
            val total = con.contentLengthLong
            var got = 0L
            con.inputStream.use { ins -> tmpZip.outputStream().use { out ->
                val buf = ByteArray(64 * 1024)
                while (true) {
                    val n = ins.read(buf); if (n < 0) break
                    out.write(buf, 0, n); got += n
                    if (total > 0) onProgress((got * 90 / total).toInt())
                }
            } }
            con.disconnect()
            onProgress(92)
            val root = tmpDir.canonicalFile
            ZipInputStream(tmpZip.inputStream().buffered()).use { zin ->
                while (true) {
                    val e = zin.nextEntry ?: break
                    val rel = e.name.substringAfter('/', "")          // drop the single top folder in the zip
                    if (rel.isEmpty()) continue
                    val target = File(root, rel).canonicalFile
                    if (!target.path.startsWith(root.path + File.separator)) continue   // never write outside the model folder
                    if (e.isDirectory) target.mkdirs() else {
                        target.parentFile?.mkdirs()
                        target.outputStream().use { zin.copyTo(it) }
                    }
                }
            }
            if (!File(tmpDir, "am/final.mdl").exists()) return "The downloaded model looks incomplete. Try again."
            synchronized(this) { loaded?.close(); loaded = null }
            dir(c).deleteRecursively()
            if (!tmpDir.renameTo(dir(c))) return "Could not save the model on the phone (is the storage full?)."
            onProgress(100)
            return null
        } catch (e: Exception) {
            return "The model download failed: ${e.message ?: e.javaClass.simpleName}."
        } finally {
            tmpZip.delete()
            if (tmpDir.exists()) tmpDir.deleteRecursively()
        }
    }

    fun delete(c: Context) { synchronized(this) { loaded?.close(); loaded = null }; dir(c).deleteRecursively() }

    /** The loaded model (loads on first use). Null if it is missing or the phone ran out of memory. */
    fun model(c: Context): Model? = synchronized(this) {
        loaded?.let { return it }
        if (!ready(c)) return null
        try {
            LibVosk.setLogLevel(LogLevel.WARNINGS)
            Model(dir(c).absolutePath).also { loaded = it }
        } catch (t: Throwable) { null }
    }
}

/** A short snapshot of the most recent audio. */
class PcmRing(private val cap: Int) {
    private val a = ShortArray(cap)
    private var pos = 0
    private var filled = 0
    fun write(src: ShortArray, n: Int) {
        for (i in 0 until n) { a[pos] = src[i]; pos = (pos + 1) % cap }
        filled = minOf(cap, filled + n)
    }
    fun snapshot(): ShortArray {
        val out = ShortArray(filled)
        val start = (pos - filled + cap) % cap
        for (i in 0 until filled) out[i] = a[(start + i) % cap]
        return out
    }
}

/** One enrolled voice. */
class VoiceProfile(val name: String, val mean: DoubleArray, val scale: DoubleArray, val base: Double, val v: Int = 2)   // v 1: long sentences only; v 2: also the short Hey EV phrases

/**
 * A basic voice match: the average vocal-tract shape (MFCC) and pitch of a few seconds of speech, compared with what was recorded when a voice
 * was added. It tells very different voices apart (different people in a household), it is NOT a security lock: a similar voice or a recording can
 * pass. It only decides whether EV obeys a spoken command; the phone's own lock still needs your fingerprint or PIN. Everything stays on the phone.
 */
object VoicePrint {
    const val RATE = 16000
    private const val FRAME = 400
    private const val HOP = 160
    private const val NFFT = 512
    private const val MELS = 40
    private const val NCEP = 19
    val MULT = doubleArrayOf(1.8, 2.2, 2.8)                    // strict, balanced, relaxed
    // The short phrases come first and twice: the voice is checked on "Hey EV, unlock" / "Hey EV, open phone", which are short,
    // so the voice must be learned from short phrases too (a few long sentences alone make a short command look like a stranger).
    val PROMPTS = listOf(
        "Hey EV, open phone.",
        "Hey EV, unlock.",
        "Hey EV, what's the weather like today?",
        "Hey EV, open my messages and read the latest one.",
        "Hey EV, open phone.",
        "Hey EV, unlock.")

    private val window = DoubleArray(FRAME) { 0.54 - 0.46 * cos(2 * PI * it / (FRAME - 1)) }
    private fun hz2mel(h: Double) = 2595.0 * log10(1.0 + h / 700.0)
    private fun mel2hz(m: Double) = 700.0 * (10.0.pow(m / 2595.0) - 1.0)
    private val mel: Array<DoubleArray> by lazy {
        val lo = hz2mel(100.0); val hi = hz2mel(7600.0)
        val pts = DoubleArray(MELS + 2) { mel2hz(lo + (hi - lo) * it / (MELS + 1)) }
        val bins = IntArray(MELS + 2) { floor((NFFT + 1) * pts[it] / RATE).toInt() }
        val fb = Array(MELS) { DoubleArray(NFFT / 2 + 1) }
        for (m in 1..MELS) {
            for (k in bins[m - 1] until bins[m]) fb[m - 1][k] = (k - bins[m - 1]).toDouble() / max(1, bins[m] - bins[m - 1])
            for (k in bins[m] until bins[m + 1]) fb[m - 1][k] = (bins[m + 1] - k).toDouble() / max(1, bins[m + 1] - bins[m])
        }
        fb
    }
    private val dct: Array<DoubleArray> by lazy { Array(NCEP) { c -> DoubleArray(MELS) { m -> cos(PI * (c + 1) * (m + 0.5) / MELS) } } }

    private fun fft(re: DoubleArray, im: DoubleArray) {
        val n = re.size
        var j = 0
        for (i in 1 until n) {
            var bit = n shr 1
            while ((j and bit) != 0) { j = j xor bit; bit = bit shr 1 }
            j = j xor bit
            if (i < j) { val tr = re[i]; re[i] = re[j]; re[j] = tr; val ti = im[i]; im[i] = im[j]; im[j] = ti }
        }
        var len = 2
        while (len <= n) {
            val ang = -2.0 * PI / len
            val wr = cos(ang); val wi = sin(ang)
            var i = 0
            while (i < n) {
                var cr = 1.0; var ci = 0.0
                for (k in 0 until len / 2) {
                    val a = i + k; val b = i + k + len / 2
                    val vr = re[b] * cr - im[b] * ci
                    val vi = re[b] * ci + im[b] * cr
                    re[b] = re[a] - vr; im[b] = im[a] - vi
                    re[a] = re[a] + vr; im[a] = im[a] + vi
                    val ncr = cr * wr - ci * wi; ci = cr * wi + ci * wr; cr = ncr
                }
                i += len
            }
            len = len shl 1
        }
    }

    /** Pitch of one frame by autocorrelation (70-400 Hz), or null when the frame is not clearly voiced. */
    private fun pitch(pcm: ShortArray, off: Int): Double? {
        var mean = 0.0
        for (i in 0 until FRAME) mean += pcm[off + i]
        mean /= FRAME
        val x = DoubleArray(FRAME) { pcm[off + it] - mean }
        var e0 = 0.0
        for (v in x) e0 += v * v
        if (e0 <= 0.0) return null
        var bestK = 0; var best = 0.0
        for (k in RATE / 400..RATE / 70) {
            var s = 0.0
            for (i in 0 until FRAME - k) s += x[i] * x[i + k]
            if (s > best) { best = s; bestK = k }
        }
        return if (bestK > 0 && best / e0 > 0.35) RATE.toDouble() / bestK else null
    }

    /** 25 numbers describing the voice, or null when there is not enough clear speech (needs about half a second of voiced sound). */
    fun features(pcm: ShortArray): DoubleArray? {
        if (pcm.size < FRAME * 10) return null
        val nF = (pcm.size - FRAME) / HOP + 1
        val energy = DoubleArray(nF)
        val ceps = Array(nF) { DoubleArray(NCEP) }
        val re = DoubleArray(NFFT); val im = DoubleArray(NFFT)
        for (t in 0 until nF) {
            val o = t * HOP
            java.util.Arrays.fill(re, 0.0); java.util.Arrays.fill(im, 0.0)
            var e = 0.0
            for (i in 0 until FRAME) {
                val x = pcm[o + i].toDouble() - (if (i > 0) 0.97 * pcm[o + i - 1].toDouble() else 0.0)
                e += x * x
                re[i] = x * window[i]
            }
            energy[t] = ln(e + 1.0)
            fft(re, im)
            val pw = DoubleArray(NFFT / 2 + 1) { re[it] * re[it] + im[it] * im[it] }
            val lm = DoubleArray(MELS) { m ->
                var s = 0.0
                val f = mel[m]
                for (k in f.indices) if (f[k] != 0.0) s += f[k] * pw[k]
                ln(s + 1e-3)
            }
            for (c in 0 until NCEP) { var s = 0.0; for (m in 0 until MELS) s += lm[m] * dct[c][m]; ceps[t][c] = s }
        }
        var mx = 0.0
        for (v in energy) if (v > mx) mx = v
        if (mx < 15.5) return null                                   // far too quiet to be speech
        val keep = (0 until nF).filter { energy[it] >= mx - 4.0 }
        if (keep.size < 35) return null
        val mean = DoubleArray(NCEP) { c -> keep.sumOf { ceps[it][c] } / keep.size }
        val lf = keep.mapNotNull { pitch(pcm, it * HOP) }.map { ln(it) }.sorted()
        if (lf.size < 10) return null
        val med = lf[lf.size / 2]
        val avg = lf.average()
        val sd = sqrt(lf.sumOf { (it - avg) * (it - avg) } / lf.size)
        return DoubleArray(NCEP + 6) { if (it < NCEP) mean[it] else if ((it - NCEP) % 2 == 0) med else sd }
    }

    fun enrol(name: String, samples: List<DoubleArray>): VoiceProfile {
        val n = samples.size; val d = samples[0].size
        val mean = DoubleArray(d) { k -> samples.sumOf { it[k] } / n }
        val sd = DoubleArray(d) { k -> sqrt(samples.sumOf { (it[k] - mean[k]).pow(2) } / (n - 1)) }
        val g = sd.average()
        val scale = DoubleArray(d) { max(max(sd[it], 0.5 * g), 1e-3) }
        val loo = samples.indices.map { i ->
            var s = 0.0
            for (k in 0 until d) {
                val m = (samples.sumOf { it[k] } - samples[i][k]) / (n - 1)
                val z = (samples[i][k] - m) / scale[k]; s += z * z
            }
            sqrt(s / d)
        }
        return VoiceProfile(name, mean, scale, max(loo.average(), 0.6))
    }

    fun distance(f: DoubleArray, p: VoiceProfile): Double {
        var s = 0.0
        for (k in f.indices) { val z = (f[k] - p.mean[k]) / p.scale[k]; s += z * z }
        return sqrt(s / f.size)
    }

    // ---- storage (private to the app, never sent anywhere)
    fun profiles(): List<VoiceProfile> = try {
        val a = JSONArray(Prefs.voiceprints)
        (0 until a.length()).map { i ->
            val o = a.getJSONObject(i)
            fun arr(k: String) = o.getJSONArray(k).let { j -> DoubleArray(j.length()) { j.getDouble(it) } }
            VoiceProfile(o.getString("n"), arr("m"), arr("s"), o.getDouble("b"), o.optInt("v", 1))
        }
    } catch (e: Exception) { emptyList() }

    private fun save(list: List<VoiceProfile>) {
        val a = JSONArray()
        list.forEach { p ->
            a.put(JSONObject().put("n", p.name).put("b", p.base).put("v", p.v)
                .put("m", JSONArray().also { j -> p.mean.forEach { j.put(it) } })
                .put("s", JSONArray().also { j -> p.scale.forEach { j.put(it) } }))
        }
        Prefs.voiceprints = a.toString()
    }

    fun add(p: VoiceProfile) = save(profiles().filter { !it.name.equals(p.name, true) } + p)
    fun remove(name: String) = save(profiles().filter { it.name != name })

    class Verdict(val ok: Boolean, val who: String, val score: Double, val limit: Double, val enough: Boolean)

    /** Does this speech sound like one of the enrolled voices? Score is the distance; a lower score is closer. */
    fun verify(pcm: ShortArray): Verdict {
        val list = profiles()
        val f = features(pcm) ?: return Verdict(false, "", 0.0, 0.0, false)
        val mult = MULT[Prefs.voiceSens.coerceIn(0, 2)]
        var best: Verdict? = null
        for (p in list) {
            val d = distance(f, p); val lim = p.base * mult
            val v = Verdict(d <= lim, p.name, d, lim, true)
            if (best == null || (v.ok && !best.ok) || (v.ok == best.ok && d / lim < best.score / best.limit)) best = v
        }
        return best ?: Verdict(false, "", 0.0, 0.0, true)
    }
}

/** Records from the microphone (used to add a voice and to test it). */
object MicRec {
    @SuppressLint("MissingPermission")
    fun record(ms: Int): ShortArray? {
        val want = VoicePrint.RATE * ms / 1000
        val min = AudioRecord.getMinBufferSize(VoicePrint.RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        if (min <= 0) return null
        val ar = try {
            AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, VoicePrint.RATE, AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT, max(min, VoicePrint.RATE))
        } catch (e: Exception) { return null }
        if (ar.state != AudioRecord.STATE_INITIALIZED) { ar.release(); return null }
        val out = ShortArray(want)
        var got = 0
        try {
            ar.startRecording()
            while (got < want) {
                val n = ar.read(out, got, minOf(1600, want - got))
                if (n <= 0) break
                got += n
            }
        } finally {
            try { ar.stop() } catch (_: Exception) {}
            ar.release()
        }
        return if (got >= want / 2) out.copyOf(got) else null
    }
}

/** Opens the microphone for 16 kHz speech (null when it is busy or not allowed). The caller stops and releases it. */
object Mic {
    @SuppressLint("MissingPermission")
    fun open(): AudioRecord? {
        val min = AudioRecord.getMinBufferSize(VoicePrint.RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        if (min <= 0) return null
        return try {
            val a = AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, VoicePrint.RATE, AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT, max(min, VoicePrint.RATE * 2))
            if (a.state != AudioRecord.STATE_INITIALIZED) { a.release(); null } else { a.startRecording(); a }
        } catch (e: Exception) { null }
    }
}

/**
 * The offline engine makes no sound and can check whose voice it is, so EV downloads it by itself (about 36 MB) when Hey EV is on and the
 * phone is on Wi-Fi or another unmetered connection. It tries at most every 6 hours, and never switches an engine you chose yourself.
 */
object OfflineAuto {
    @Volatile var progress = -1          // -1 when not downloading, else 0..100
    @Volatile private var running = false

    fun ensure(c: Context) {
        val app = c.applicationContext
        if (!Prefs.wake || running || VoskModelStore.ready(app)) return
        if (System.currentTimeMillis() - Prefs.autoDlTried < 6 * 3600_000L) return
        if (!unmetered(app)) return
        running = true
        Prefs.autoDlTried = System.currentTimeMillis()
        Thread {
            progress = 0
            val err = try { VoskModelStore.download(app) { progress = it } } catch (e: Exception) { e.message ?: "failed" }
            progress = -1; running = false
            if (err == null) {
                if (!Prefs.engineChosen) Prefs.wakeEngine = "offline"
                WakeService.offlineBroken = false
                WakeService.reload()
            }
        }.also { it.name = "evai-model"; it.isDaemon = true; it.start() }
    }

    private fun unmetered(c: Context): Boolean = try {
        val cm = c.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val caps = cm.activeNetwork?.let { cm.getNetworkCapabilities(it) }
        caps != null && caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
    } catch (e: Exception) { false }
}
