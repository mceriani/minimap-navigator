package it.minimapnav

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaPlayer
import android.os.Handler
import android.os.Looper
import java.io.File
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Un suono pronto: dentro l'app ([asset]) oppure creato in rete e tenuto sul telefono ([file]). */
class Sound private constructor(val asset: String?, val file: File?) {
    constructor(asset: String) : this(asset, null)
    constructor(file: File) : this(null, file)
}

/**
 * Fa sentire una frase dove si sente la musica: in auto, dall'autoradio via Bluetooth. La musica si abbassa finché la voce parla. Durante
 * una telefonata Android non concede l'audio, e allora si tace.
 *
 * Con lo schermo spento o un'altra app davanti, da Android 15 l'audio è concesso solo se è attivo un servizio in primo piano.
 */
class VoicePlayer(private val context: Context) {
    private val audio = context.getSystemService(AudioManager::class.java)
    private val main = Handler(Looper.getMainLooper())
    private val attributes = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
        .build()

    /** Ritorna quando la frase è finita, o appena [stopped] diventa vera. Non va chiamata dal thread principale. */
    fun play(sound: Sound, stopped: () -> Boolean) {
        // Se non suona niente, il collegamento con l'autoradio dorme e si mangerebbe la prima parola: lo sveglia un attimo di silenzio.
        val asleep = !audio.isMusicActive
        val taken = CountDownLatch(1)
        val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
            .setAudioAttributes(attributes)
            .setOnAudioFocusChangeListener({
                if (it == AudioManager.AUDIOFOCUS_LOSS || it == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) taken.countDown()
            }, main)
            .build()
        if (audio.requestAudioFocus(focus) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) return
        val players = ArrayList<MediaPlayer>()
        try {
            val done = CountDownLatch(1)
            var broken = 0
            val phrase = player(sound, players)
            phrase.setOnCompletionListener { done.countDown() }
            for (first in listOfNotNull(if (asleep) player(Sound(SILENCE), players) else null, phrase)) {
                first.setOnErrorListener { _, what, _ -> broken = what; done.countDown(); true }
            }
            val limit = players.sumOf { if (it.duration > 0) it.duration else UNKNOWN_MS } + SPARE_MS
            if (asleep) players.last().setNextMediaPlayer(phrase)
            players.last().start()
            val start = System.nanoTime()
            while (!done.await(STEP_MS, TimeUnit.MILLISECONDS)) {
                if (stopped() || taken.count == 0L) return
                if ((System.nanoTime() - start) / 1_000_000 > limit) throw IOException("La frase non finisce")
            }
            if (broken != 0) throw IOException("Errore audio $broken")
            // L'autoradio è un po' in ritardo: se la musica torna su subito, copre l'ultima sillaba.
            var left = TAIL_MS
            while (left > 0 && !stopped()) {
                Thread.sleep(STEP_MS)
                left -= STEP_MS
            }
        } finally {
            players.forEach { it.release() }
            audio.abandonAudioFocusRequest(focus)
        }
    }

    private fun player(sound: Sound, all: MutableList<MediaPlayer>): MediaPlayer {
        // I suoi avvisi arrivano sul thread principale, perché quello della voce non ha una coda di messaggi.
        val p = MediaPlayer()
        all.add(p)
        p.setAudioAttributes(attributes)
        if (sound.file != null) p.setDataSource(sound.file.path)
        else context.assets.openFd(sound.asset!!).use { p.setDataSource(it) }
        p.prepare()
        return p
    }

    companion object {
        const val SILENCE = "voce/silenzio.ogg"
        private const val STEP_MS = 30L
        private const val TAIL_MS = 240L
        private const val SPARE_MS = 3_000L
        /** La durata di un suono che non la dice. */
        private const val UNKNOWN_MS = 12_000
    }
}
