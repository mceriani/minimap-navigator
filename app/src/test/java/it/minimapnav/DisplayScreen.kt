package it.minimapnav

import java.io.File

/** Lo schermo simulato: il firmware vero, compilato per il computer con "make -C firmware/prove schermo". Un comando alla volta. */
internal class DisplayScreen(path: String) {
    private val process = ProcessBuilder(path).redirectError(ProcessBuilder.Redirect.INHERIT).start()
    private val to = process.outputStream.bufferedWriter()
    private val from = process.inputStream.bufferedReader()

    /** REGISTRA=file: tiene da parte quello che arriva allo schermo. Così si rifà firmware/prove/viaggio.tsv.gz quando cambia il protocollo. */
    private val record = System.getenv("REGISTRA")?.let { File(it).bufferedWriter() }

    fun ask(command: String): List<String> {
        if (command[0] in "CDPTF") record?.write(command + "\n")
        to.write(command + "\n")
        to.flush()
        return generateSequence { checkNotNull(from.readLine()) { "lo schermo si è chiuso dopo: ${command.take(100)}" } }.takeWhile { it != "." }.toList()
    }
    fun state() = ask("S").last { it.startsWith("s ") }.substring(2).split(" ").associate { it.substringBefore("=") to it.substringAfter("=") }
    fun close() {
        record?.close()
        process.destroy()
    }

    companion object {
        /** Dove "make" mette il programma, o dove dice SCHERMO. Se non c'è, le prove che lo usano si saltano. */
        val program = listOfNotNull(System.getenv("SCHERMO"), "/tmp/minimap-prove/schermo").firstOrNull { File(it).canExecute() }

        fun hex(b: ByteArray): String {
            val s = StringBuilder(b.size * 2)
            for (x in b) s.append("0123456789abcdef"[x.toInt() shr 4 and 15]).append("0123456789abcdef"[x.toInt() and 15])
            return s.toString()
        }
        fun bytes(h: String) = ByteArray(h.length / 2) { (Character.digit(h[2 * it], 16) * 16 + Character.digit(h[2 * it + 1], 16)).toByte() }
        /** I pacchetti per il telefono, tra le righe di una risposta. */
        fun packets(lines: List<String>) = lines.filter { it.startsWith("p ") }.map { bytes(it.substring(2)) }
    }
}
