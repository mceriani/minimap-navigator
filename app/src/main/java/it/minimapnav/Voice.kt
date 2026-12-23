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

/** Le voci tra cui scegliere. [folder] è la cartella delle sue registrazioni dentro l'app. */
enum class Speaker(val label: String, val folder: String, val google: String) {
    FIRST("Voce 1", "voce/1", "it-IT-Chirp3-HD-Callirrhoe"),
    SECOND("Voce 2", "voce/2", "it-IT-Chirp3-HD-Despina"),
}

/**
 * La voce delle indicazioni, tutta insieme: [trip] va attaccato al [Navigator] e chiamato dopo ogni suo tick, il resto va da solo. Le
 * frasi senza nomi stanno nell'app; quelle con i nomi delle vie si creano in rete se c'è la chiave di Google.
 * Voce, chiave e acceso o spento si possono cambiare anche durante il viaggio: valgono dalla frase dopo.
 */
class Voice(context: Context, private val key: GoogleKey) {
    private val app = context.applicationContext
    private val prefs = app.getSharedPreferences("voce", Context.MODE_PRIVATE)
    private val recorded = Speaker.entries.associateWith { app.assets.list(it.folder).orEmpty().toSet() }
    private val names = VoiceNames(File(app.filesDir, "voce"), { speaker.google }, ::make, SystemClock::elapsedRealtime, ::spent, ::spend, ::rise, ::start, ::length) { Log.w("Voce", "Frase con il nome: ${it.javaClass.simpleName}") }
    private val player = VoicePlayer(app)
    private val queue = VoiceQueue(::find, player::play, SystemClock::elapsedRealtime) { Log.w("Voce", "Frase non detta: ${it.javaClass.simpleName}") }

    var on = prefs.getBoolean("accesa", true)
        set(v) {
            field = v
            prefs.edit().putBoolean("accesa", v).apply()
            if (!v) queue.hush()
        }

    /** Zitta per ora, senza cambiare la scelta di chi guida: durante una simulazione veloce. */
    var silent = false
        set(v) {
            field = v
            if (v) queue.hush()
        }

    @Volatile var speaker = Speaker.entries.firstOrNull { it.name == prefs.getString("quale", null) } ?: Speaker.FIRST
        set(v) {
            field = v
            prefs.edit().putString("quale", v.name).apply()
        }

    val trip = VoiceTrip({ if (on && !silent) queue.say(it) }, { names.prepare(if (on && key.get() != null) it else emptyList()) })

    /**
     * Fa sentire la voce e il volume, anche se è spenta. In viaggio ([traveling]) solo se non sta già parlando: un'indicazione vera viene
     * prima. La frase non è un'indicazione, perché chi guida potrebbe crederci.
     */
    fun sample(traveling: Boolean) {
        val p = Phrase(Words(VoicePhrases.SAMPLE), !traveling, SystemClock.elapsedRealtime() + 3_000)
        if (traveling) queue.sayIfFree(p) else queue.say(p)
    }

    /** Il viaggio è stato annullato. */
    fun stop() {
        trip.stop()
        queue.hush()
    }

    /** È tornata la rete, o c'è una chiave nuova. */
    fun online() = names.retry()

    fun close() {
        names.close()
        queue.close()
    }

    private fun find(w: Words): Sound? {
        names.find(w)?.let { return Sound(it) }
        val name = VoicePhrases.file(w.plain)
        val who = speaker
        if (name in recorded.getValue(who)) return Sound("${who.folder}/$name")
        Log.w("Voce", "Manca la registrazione: ${w.plain}")
        return null
    }

    private fun spent(): Int = if (prefs.getString("mese", "") == "${YearMonth.now()}") prefs.getInt("caratteri", 0) else 0

    private fun spend(n: Int) {
        val total = spent() + n
        prefs.edit().putString("mese", "${YearMonth.now()}").putInt("caratteri", total).apply()
    }

    private fun rise(f: File): Double = SoundReader.read(f).let { (x, rate) -> ToneCheck.rise(x, rate) }

    private fun start(f: File): Double = SoundReader.read(f).let { (x, rate) -> ToneCheck.start(x, rate) }

    private fun length(f: File): Double = SoundReader.read(f).let { (x, rate) -> x.size.toDouble() / rate }

    /**
     * Chiede a Google una parola con la chiave [k]: null se funziona, altrimenti cosa non va, con parole da mostrare. Aspetta la rete, quindi
     * non va chiamata dal thread principale.
     */
    fun problem(k: String): String? = try {
        spend(TRIAL.length)
        request(k, speaker.google, TRIAL)
        null
    } catch (e: Refused) {
        when {
            e.reason == "API_KEY_INVALID" -> "Google non riconosce questa chiave. Controlla di averla copiata tutta."
            e.reason == "SERVICE_DISABLED" -> "La chiave è giusta, ma il servizio Text-to-Speech non è attivo nel tuo progetto Google."
            e.reason.startsWith("BILLING") -> "La chiave è giusta, ma nel progetto Google manca la carta."
            e.reason.startsWith("API_KEY_") -> "La chiave è giusta, ma le sue limitazioni non ammettono questa app o questo servizio."
            e.code == 429 -> "Google dice che le richieste sono troppe. Riprova più tardi."
            else -> "Google ha risposto con l'errore ${e.code}. Riprova più tardi."
        }
    } catch (e: IOException) {
        "Non riesco a contattare Google. Controlla la rete e riprova."
    }

    private fun make(who: String, text: String): ByteArray = request(key.get() ?: throw IOException("Manca la chiave"), who, text)

    /** Google ha detto di no. [reason] è il motivo in codice, vuoto se non lo dice; il suo testo non si usa, perché può ripetere la chiave. */
    private class Refused(val code: Int, val reason: String) : IOException("Google ha risposto $code $reason")

    private fun request(k: String, who: String, text: String): ByteArray {
        val ask = JSONObject()
            .put("input", JSONObject().put("text", text))
            .put("voice", JSONObject().put("languageCode", "it-IT").put("name", who))
            .put("audioConfig", JSONObject().put("audioEncoding", "OGG_OPUS").put("sampleRateHertz", 24_000))
        val c = URL("https://texttospeech.googleapis.com/v1/text:synthesize").openConnection() as HttpURLConnection
        try {
            c.connectTimeout = 8_000
            c.readTimeout = 20_000
            c.requestMethod = "POST"
            c.doOutput = true
            c.setRequestProperty("Content-Type", "application/json")
            key.sign(c, k)
            c.outputStream.use { it.write(ask.toString().toByteArray()) }
            if (c.responseCode != 200) throw Refused(c.responseCode, reason(c.errorStream?.bufferedReader()?.use { it.readText() }.orEmpty()))
            return Base64.decode(JSONObject(c.inputStream.bufferedReader().use { it.readText() }).getString("audioContent"), Base64.DEFAULT)
        } catch (e: JSONException) {
            throw IOException("Risposta incomprensibile")
        } catch (e: IllegalArgumentException) {
            // Anche una chiave con dentro un a capo o un simbolo strano finisce qui, e il messaggio di Android la ripeterebbe.
            throw IOException("Richiesta o risposta non valida")
        } finally {
            c.disconnect()
        }
    }

    private fun reason(body: String): String = try {
        val details = JSONObject(body).getJSONObject("error").optJSONArray("details")
        (0 until (details?.length() ?: 0)).firstNotNullOfOrNull { details!!.getJSONObject(it).optString("reason").ifEmpty { null } }.orEmpty()
    } catch (e: JSONException) {
        ""
    }

    private companion object {
        const val TRIAL = "Ciao."
    }
}
