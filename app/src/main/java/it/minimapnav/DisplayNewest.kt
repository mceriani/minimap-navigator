package it.minimapnav

import java.util.concurrent.atomic.AtomicReference

/**
 * Una cosa da passare da un thread a un altro, dove conta solo la più recente. Mettere e prendere sono un colpo solo: guardando prima se c'è già qualcosa e
 * scrivendo dopo, chi prende potrebbe passare in mezzo, e quello che resta scritto non lo prenderebbe più nessuno.
 */
class DisplayNewest<T : Any> {
    private val held = AtomicReference<T?>()

    /** true se non c'era niente: allora chi prende va avvisato. */
    fun put(v: T): Boolean = held.getAndSet(v) == null

    fun take(): T? = held.getAndSet(null)
}
