package it.minimapnav

import android.content.Context
import android.os.SystemClock
import android.util.Base64
import android.util.Log
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.time.YearMonth
import org.json.JSONException
import org.json.JSONObject

/**
 * La voce delle indicazioni, tutta insieme: [trip] va attaccato al [Navigator] e chiamato dopo ogni suo tick, il resto va da solo. Le
 * frasi senza nomi stanno nell'app; quelle con i nomi delle vie si creano in rete se [key] dà una chiave di Google.
 */
class Voice(context: Context, private val key: () -> String?) {
    private val app = context.applicationContext
    private val prefs = app.getSharedPreferences("voce", Context.MODE_PRIVATE)
    private val recorded = app.assets.list("voce").orEmpty().toSet()
    private val names = VoiceNames(File(app.filesDir, "voce"), VOICE, ::make, SystemClock::elapsedRealtime, ::spent, ::spend)
    private val player = VoicePlayer(app)
    private val queue = VoiceQueue(::find, player::play, SystemClock::elapsedRealtime) { Log.w("Voce", "Frase non detta", it) }

    var on = prefs.getBoolean("accesa", true)
        set(v) {
            field = v
            prefs.edit().putBoolean("accesa", v).apply()
            if (!v) queue.hush()
        }

    val trip = VoiceTrip({ if (on) queue.say(it) }, { names.prepare(if (on && !key().isNullOrEmpty()) it else emptyList()) })

    /** Una frase qualunque, per sentire com'è il volume. */
    fun sample() = queue.say(Phrase(Words("Tra trecento metri, gira a destra."), true, SystemClock.elapsedRealtime() + 3_000))

    /** Il viaggio è stato annullato. */
    fun stop() {
        trip.stop()
        queue.hush()
    }

    /** È tornata la rete. */
    fun online() = names.retry()

    fun close() {
        names.close()
        queue.close()
    }

    private fun find(w: Words): Sound? {
        names.find(w)?.let { return Sound(it) }
        val name = VoicePhrases.file(w.plain)
        if (name in recorded) return Sound("voce/$name")
        Log.w("Voce", "Manca la registrazione: ${w.plain}")
        return null
    }

    private fun spent(): Int = if (prefs.getString("mese", "") == "${YearMonth.now()}") prefs.getInt("caratteri", 0) else 0

    private fun spend(n: Int) {
        val total = spent() + n
        prefs.edit().putString("mese", "${YearMonth.now()}").putInt("caratteri", total).apply()
    }

    private fun make(text: String): ByteArray {
        val k = key()
        if (k.isNullOrEmpty()) throw IOException("Manca la chiave")
        val ask = JSONObject()
            .put("input", JSONObject().put("text", text))
            .put("voice", JSONObject().put("languageCode", "it-IT").put("name", VOICE))
            .put("audioConfig", JSONObject().put("audioEncoding", "OGG_OPUS").put("sampleRateHertz", 24_000))
        val c = URL("https://texttospeech.googleapis.com/v1/text:synthesize").openConnection() as HttpURLConnection
        try {
            c.connectTimeout = 8_000
            c.readTimeout = 20_000
            c.requestMethod = "POST"
            c.doOutput = true
            c.setRequestProperty("Content-Type", "application/json")
            // Nell'intestazione e non nell'indirizzo, che può finire nei registri.
            c.setRequestProperty("X-Goog-Api-Key", k)
            c.outputStream.use { it.write(ask.toString().toByteArray()) }
            if (c.responseCode != 200) throw IOException("Google ha risposto ${c.responseCode}")
            return Base64.decode(JSONObject(c.inputStream.bufferedReader().use { it.readText() }).getString("audioContent"), Base64.DEFAULT)
        } catch (e: JSONException) {
            throw IOException("Risposta incomprensibile", e)
        } catch (e: IllegalArgumentException) {
            throw IOException("Risposta incomprensibile", e)
        } finally {
            c.disconnect()
        }
    }

    companion object {
        /** Da decidere con Marco: le frasi dentro l'app devono essere registrate con la stessa. */
        const val VOICE = "it-IT-Chirp3-HD-Callirrhoe"
    }
}
