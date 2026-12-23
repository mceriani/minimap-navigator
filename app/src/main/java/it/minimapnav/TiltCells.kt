package it.minimapnav

import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * I quadrati della vista inclinata ([Blocks]), calcolati sul telefono dai riquadri di zoom 14 man mano che servono, dal più vicino.
 *
 * [land] legge un riquadro (null se non c'è ancora); [settled] dice se un riquadro è arrivato o non si riesce ad avere: finché può ancora
 * arrivare si aspetta, sennò il quadrato si dovrebbe rifare. [done] riceve i tempi di ogni quadrato, in millisecondi: quello passato e quello
 * speso davvero a fare conti, preso da [cpuMs]. [failed] riceve gli errori: uno sbaglio qui non deve chiudere l'app.
 */
class TiltCells(private val land: (TileId) -> LandTile?, private val settled: (TileId) -> Boolean,
                private val done: (CellId, Long, Long) -> Unit = { _, _, _ -> }, private val cpuMs: () -> Long = { 0 },
                private val failed: (CellId, Throwable) -> Unit = { _, _ -> }) {
    private class Made(val blocks: Blocks, val tiles: Set<TileId>)

    private val made: MutableMap<CellId, Made> = ConcurrentHashMap()
    /** Quadrati che hanno dato errore, con i riquadri usati: si riprova solo se i riquadri cambiano. */
    private val broken: MutableMap<CellId, Set<TileId>> = ConcurrentHashMap()
    private val busy: MutableSet<CellId> = ConcurrentHashMap.newKeySet()
    @Volatile private var wanted: List<CellId> = emptyList()
    private val lands = object : LinkedHashMap<TileId, LandTile>(16, .75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<TileId, LandTile>) = size > LANDS
    }
    // Un po' meno urgente del disegno: quando l'auto gira non deve rubargli tempo.
    private val workers = ThreadPoolExecutor(WORKERS, WORKERS, 0, TimeUnit.SECONDS, LinkedBlockingQueue(), { r -> Thread(r, "isolati").apply { priority = Thread.NORM_PRIORITY - 1; isDaemon = true } },
        ThreadPoolExecutor.DiscardPolicy())
    /** Cresce a ogni quadrato nuovo. */
    @Volatile var version = 0
        private set
    /** Tempi, per le prove: quanti quadrati e quanti millisecondi in tutto. */
    @Volatile var count = 0; private set
    @Volatile var totalMs = 0L; private set
    @Volatile var worstMs = 0L; private set

    /** Dice quali quadrati servono, i più urgenti per primi, e lascia andare quelli lontani da tutti questi. */
    fun want(cells: List<CellId>) {
        wanted = cells
        if (made.size > KEEP) {
            val near = cells.toHashSet()
            made.keys.filter { it !in near }.take(made.size - KEEP).forEach(made::remove)
        }
        repeat(WORKERS) { if (running.incrementAndGet() <= WORKERS) workers.execute(::run) else running.decrementAndGet() }
    }

    private val running = AtomicInteger()
    /** Quanti quadrati si stanno facendo adesso. */
    val working get() = busy.size

    /** Fa quadrati finché ce ne sono da fare. Anche la scelta sta qui: legge i riquadri, e chi disegna non deve aspettarla. */
    private fun run() {
        try {
            while (true) { val (c, tiles) = next() ?: break; make(c, tiles) }
        } catch (e: Exception) {
            failed(CellId(0, 0), e)
        } finally {
            running.decrementAndGet()
        }
    }

    private fun make(c: CellId, tiles: Set<TileId>) {
        val t0 = System.nanoTime()
        val c0 = cpuMs()
        try {
            val lands = c.tiles.map { t -> if (t in tiles) landOf(t) else null }
            // Un riquadro può essere stato buttato nel frattempo: allora non conta come usato.
            val used = c.tiles.zip(lands).filter { it.second != null }.map { it.first }.toSet()
            made[c] = Made(BlockMaker.make(c, lands.filterNotNull()), used)
            broken.remove(c)
        } catch (e: Exception) {
            broken[c] = tiles
            failed(c, e)
        } catch (e: StackOverflowError) {
            broken[c] = tiles
            failed(c, e)
        } finally {
            val ms = (System.nanoTime() - t0) / 1_000_000
            synchronized(this) { count++; totalMs += ms; worstMs = maxOf(worstMs, ms); version++ }
            busy.remove(c)
            done(c, ms, cpuMs() - c0)
        }
    }

    /** Il prossimo quadrato da fare, con i riquadri che ci sono. */
    @Synchronized
    private fun next(): Pair<CellId, Set<TileId>>? {
        for (c in wanted) {
            if (c in busy) continue
            val here = c.tiles.filter(::has).toSet()
            // Senza il suo riquadro non c'è niente da disegnare.
            if (c.tiles[0] !in here || c.tiles.any { it !in here && !settled(it) }) continue
            val old = made[c]?.tiles ?: broken[c]
            if (old != null && old.containsAll(here)) continue
            busy.add(c)
            return c to here
        }
        return null
    }

    private val seen: MutableSet<TileId> = ConcurrentHashMap.newKeySet()
    private fun has(t: TileId): Boolean = t in seen || settled(t) && landOf(t) != null

    private fun landOf(t: TileId): LandTile? {
        synchronized(lands) { lands[t]?.let { return it } }
        val l = try { land(t) } catch (e: Exception) {
            // Un riquadro rovinato conta come vuoto: riprovare all'infinito fermerebbe anche gli altri.
            failed(CellId(t.first * 2, t.second * 2), e)
            LandTile.EMPTY
        }
        if (l == null) { seen.remove(t); return null }
        synchronized(lands) { lands[t] = l }
        seen.add(t)
        return l
    }

    /** I quadrati pronti. */
    fun ready(): Map<CellId, Blocks> = made.mapValues { it.value.blocks }
    fun ready(c: CellId) = made[c]?.blocks
    /** true se il quadrato non c'è ma è stato chiesto e può ancora arrivare. */
    fun coming(c: CellId) = c !in made && c !in broken && c in wanted

    /** Dopo la chiusura non si comincia più niente. */
    fun close() {
        wanted = emptyList()
        workers.shutdownNow()
    }

    companion object {
        /** Quanti quadrati insieme. Con tre, nelle prove, non si guadagnava in modo chiaro, e il disegno ha meno spazio. */
        const val WORKERS = 2
        /** Quanti quadrati tenere in memoria, e quanti riquadri letti. */
        private const val KEEP = 48
        private const val LANDS = 9
    }
}
