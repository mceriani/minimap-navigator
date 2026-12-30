package it.minimapnav

import java.io.Closeable
import java.io.File
import java.lang.reflect.InvocationTargetException

/**
 * Valhalla compilato per Android (valhalla-mobile), aperto con il file di impostazioni [config].
 *
 * La classe della libreria che passa richieste e risposte come testo, uguali a quelle del server in rete, per Kotlin è riservata alla libreria
 * stessa: quella pubblica le trasforma in oggetti che qui non servono. Perciò la si chiama per nome. La versione della libreria è fissa in
 * build.gradle.kts: quando si cambia, PhoneMapTest dice se i nomi sono rimasti quelli.
 */
class NativeValhalla(config: File) : Valhalla {
    private val actor: Closeable = unwrapped {
        val http = Class.forName("com.valhalla.valhalla.http.ValhallaHttpClient")
        Class.forName("com.valhalla.valhalla.ValhallaActor").getConstructor(String::class.java, http)
            .newInstance(config.path, http.getConstructor().newInstance()) as Closeable
    }
    private val ask = actor.javaClass.getMethod("route", String::class.java)

    override fun route(request: String): String = unwrapped { ask.invoke(actor, request) as String }

    override fun close() = actor.close()

    /** L'errore vero, non quello di chi chiama per nome. */
    private fun <T> unwrapped(f: () -> T): T = try { f() } catch (e: InvocationTargetException) { throw e.cause ?: e }
}
