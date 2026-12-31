/**
 * Il dialogo con la scheda, senza la pagina: riconoscerla, copiarne la memoria, scriverla, rileggerla, ascoltarla.
 * Il protocollo è quello di Espressif, con la loro libreria esptool-js. Non si scrivono mai gli eFuse, che non si possono cancellare.
 */
import { ESPLoader, Transport } from "esptool-js";

export const MEGA = 1024 * 1024;
export const FLASH = 32 * MEGA;
const BAUD = 921600;
/** Quanto si legge o si scrive alla volta: se un pezzo va male si rifà solo quello. */
const PIECE = MEGA / 4;
const TRIES = 3;

/** Un guasto spiegato: [what] che cosa è successo, [todo] che cosa fare. */
export class Trouble extends Error {
    constructor(what, todo) {
        super(what);
        this.todo = todo;
    }
}

const sleep = (ms) => new Promise((r) => setTimeout(r, ms));
const hex = (b) => Array.from(b, (x) => x.toString(16).padStart(2, "0")).join("");

/** Quanti minuti ci vogliono per copiare tutta la memoria: 10 bit per byte, più quelli raddoppiati e le conferme. */
export const backupMinutes = () => Math.ceil((FLASH * 10 * 1.06) / BAUD / 60);

export class Board {
    /** [port] è la porta scelta da chi usa la pagina, [say] scrive una riga nel registro. */
    constructor(port, say) {
        this.port = port;
        this.say = say;
        this.listening = null;
        this.gone = new Promise((_, no) => {
            port.addEventListener?.("disconnect", () => {
                this.lost = true;
                no(new Trouble("Il cavo si è staccato.", "Se stavo scrivendo lo schermo può restare nero, ma non è rovinato: riattacca il cavo, premi Collega lo schermo e ricomincia."));
            });
        });
        this.gone.catch(() => {});
    }

    /** Aspetta [work], ma si ferma subito se il cavo si stacca: la libreria aspetterebbe a lungo. */
    async here(work) {
        try {
            return await Promise.race([work, this.gone]);
        } catch (e) {
            // Il distacco può arrivare un attimo dopo l'errore di lettura che provoca.
            await sleep(50);
            if (this.lost) await this.gone;
            throw e;
        }
    }

    /** Si collega, e dice che scheda è. Non scrive niente nella memoria. */
    async connect() {
        await this.silence();
        this.transport = new Transport(this.port, false);
        const terminal = { clean() {}, writeLine: (s) => this.say(s), write: (s) => s.trim() && this.say(s.trim()) };
        this.loader = new ESPLoader({ transport: this.transport, baudrate: BAUD, romBaudrate: 115200, terminal, debugLogging: false });
        try {
            this.loader.FLASH_READ_TIMEOUT = 10_000;
            await this.here(this.loader.main());
        } catch (e) {
            this.say(`errore: ${e.message}`);
            const name = this.loader?.chip?.CHIP_NAME;
            await this.release();
            if (e instanceof Trouble) throw e;
            if (name && name !== "ESP32-P4") throw this.wrong(name);
            if (/Failed to open|open serial|already open|NetworkError/i.test(`${e.name} ${e.message}`)) {
                throw new Trouble("La porta è occupata da un altro programma.", "Chiudi le altre finestre o programmi che usano lo schermo, stacca e riattacca il cavo e riprova.");
            }
            throw new Trouble("Lo schermo non risponde.", "Tieni premuto il tasto BOOT dello schermo, premi e lascia RESET, poi lascia BOOT. Riprova. Se non basta, prova un altro cavo o un'altra presa del PC.");
        }
        const chip = this.loader.chip;
        if (chip.CHIP_NAME !== "ESP32-P4") {
            await this.release();
            throw this.wrong(chip.CHIP_NAME);
        }
        if (this.loader.secureDownloadMode) {
            await this.release();
            throw new Trouble("Il chip dello schermo è bloccato in modalità protetta.", "Non ho scritto niente. Copia i messaggi e mandali a chi ti aiuta.");
        }
        this.revision = await chip.getChipRevision(this.loader);
        const size = this.loader.DETECTED_FLASH_SIZES[((await this.loader.readFlashId()) >> 16) & 0xff];
        if (size !== "32MB") {
            await this.release();
            throw new Trouble(`La memoria dello schermo non è della misura giusta: ${size ?? "non si legge"} invece di 32MB.`, "Non ho scritto niente. Copia i messaggi e mandali a chi ti aiuta.");
        }
        this.say(`Chip ESP32-P4 revisione ${this.revisionText()}, memoria 32 MB`);
        return this;
    }

    wrong(chip) {
        return new Trouble(`Questo apparecchio non è lo schermo: ha un chip ${chip}.`, "Non ho scritto niente. Controlla di aver scelto la porta giusta.");
    }

    revisionText() {
        return `${Math.floor(this.revision / 100)}.${this.revision % 100}`;
    }

    /** Legge un pezzo; se arriva rovinato si ricollega e riprova. La libreria confronta l'impronta calcolata dal chip con quella dei byte arrivati. */
    async read(at, size) {
        for (let k = 1; ; k++) {
            try {
                return await this.here(this.loader.readFlash(at, size));
            } catch (e) {
                if (e instanceof Trouble) throw e;
                this.say(`lettura a 0x${at.toString(16)}, tentativo ${k}: ${e.message}`);
                if (k >= TRIES) throw new Trouble("La lettura della memoria si è interrotta.", "Non ho scritto niente. Stacca e riattacca il cavo e riprova.");
                await this.again();
            }
        }
    }

    async again() {
        await this.release();
        await sleep(300);
        await this.connect();
    }

    /** Tutta la memoria, pezzo per pezzo: [each] riceve i byte in ordine. */
    async backup(each, progress) {
        for (let at = 0; at < FLASH; at += PIECE) {
            await each(await this.read(at, PIECE));
            progress((at + PIECE) / FLASH);
        }
    }

    async md5(at, size) {
        return (await this.here(this.loader.flashMd5sum(at, size))).toLowerCase();
    }

    /**
     * Scrive [files], ognuno {name, address, data}. Quello che c'è già uguale non si riscrive. Poi fa calcolare al chip l'impronta di quello che c'è in memoria
     * e la confronta con quella del file: solo se coincidono tutte è andata bene.
     */
    async write(files, progress) {
        const pieces = files.flatMap((f) => {
            const out = [];
            for (let k = 0; k < f.data.length; k += MEGA) out.push({ name: f.name, address: f.address + k, data: f.data.subarray(k, k + MEGA) });
            return out;
        });
        const total = pieces.reduce((n, p) => n + p.data.length, 0);
        let done = 0;
        for (const p of pieces) {
            await this.writePiece(p, (n) => progress(((done + n) / total) * 0.95));
            done += p.data.length;
        }
        let checked = 0;
        for (const f of files) {
            const wanted = hex(md5(f.data)), got = await this.md5(f.address, f.data.length);
            this.say(`controllo ${f.name}: ${got === wanted ? "uguale" : `DIVERSO, ${got} invece di ${wanted}`}`);
            if (got !== wanted) throw new Trouble("Quello che c'è sullo schermo non è uguale al file.", "Premi di nuovo Installa. Se succede ancora, copia i messaggi e mandali a chi ti aiuta.");
            progress(0.95 + (++checked / files.length) * 0.05);
        }
    }

    async writePiece(p, progress) {
        for (let k = 1; ; k++) {
            try {
                if ((await this.md5(p.address, p.data.length)) === hex(md5(p.data))) return progress(p.data.length);
                // Le tre opzioni "keep" lasciano il file com'è: quello che si scrive è esattamente quello che si controlla.
                await this.here(this.loader.writeFlash({
                    fileArray: [{ data: p.data, address: p.address }],
                    flashSize: "keep",
                    flashMode: "keep",
                    flashFreq: "keep",
                    eraseAll: false,
                    compress: true,
                    reportProgress: (_, n) => progress(n),
                }));
                return;
            } catch (e) {
                if (e instanceof Trouble) throw e;
                this.say(`scrittura a 0x${p.address.toString(16)}, tentativo ${k}: ${e.message}`);
                if (k >= TRIES) throw new Trouble("La scrittura si è interrotta.", "Lo schermo non è rovinato: stacca e riattacca il cavo, ricarica la pagina e premi di nuovo Installa.");
                await this.again();
            }
        }
    }

    /** Lascia la porta, senza riavviare. */
    async release() {
        try {
            await this.transport?.disconnect();
        } catch (e) {
            this.say(`chiusura della porta: ${e.message}`);
        }
        this.transport = null;
        this.loader = null;
    }

    /** Riavvia lo schermo e scrive nel registro quello che dice. Continua finché non si chiama [silence]. */
    async listen(line) {
        await this.release();
        await this.silence();
        await this.port.open({ baudRate: 115200, bufferSize: 65536 });
        const reader = this.port.readable.getReader();
        const loop = (async () => {
            const words = new TextDecoder();
            let rest = "";
            try {
                while (true) {
                    const { value, done } = await reader.read();
                    if (done) break;
                    const lines = (rest + words.decode(value, { stream: true })).split(/\r?\n/);
                    rest = lines.pop();
                    // Via i colori del registro di Espressif.
                    for (const l of lines) line(l.replace(/\u001b\[[0-9;]*m/g, ""));
                }
            } catch (e) {
                line(`(la scheda si è scollegata: ${e.message})`);
            } finally {
                reader.releaseLock();
                await this.port.close().catch(() => {});
            }
        })();
        this.listening = { reader, loop };
        // DTR basso: BOOT non premuto. RTS alto e poi basso: RESET premuto e lasciato.
        await this.port.setSignals({ dataTerminalReady: false, requestToSend: true });
        await sleep(150);
        await this.port.setSignals({ dataTerminalReady: false, requestToSend: false });
    }

    async silence() {
        const l = this.listening;
        this.listening = null;
        if (l === null) return;
        await l.reader.cancel().catch(() => {});
        await l.loop;
    }
}

/** Che cosa c'è nel file di una copia: [revision] minima e massima del programma, o un guasto se non è una copia di questo schermo. */
export function inspectBackup(data) {
    const bad = (why) => new Trouble(`Questo file non è una copia dello schermo: ${why}.`, "Non ho scritto niente. Scegli il file salvato da questa pagina.");
    if (data.length !== FLASH) throw bad(`è lungo ${(data.length / MEGA).toFixed(1)} MB invece di 32`);
    // Il programma di avvio di un ESP32-P4 sta qui: 0xE9, e il numero del chip, 18.
    if (data[0x2000] !== 0xe9 || (data[0x200c] | (data[0x200d] << 8)) !== 18) throw bad("non comincia come un programma per il suo chip");
    return { min: data[0x200f] | (data[0x2010] << 8), max: data[0x2011] | (data[0x2012] << 8) };
}

/** MD5, per confrontarsi con quello che calcola il chip: il browser non lo ha. */
export function md5(data) {
    const s = [7, 12, 17, 22, 5, 9, 14, 20, 4, 11, 16, 23, 6, 10, 15, 21];
    const k = md5.table ?? (md5.table = Int32Array.from({ length: 64 }, (_, i) => Math.floor(Math.abs(Math.sin(i + 1)) * 2 ** 32) | 0));
    const h = Int32Array.of(0x67452301, 0xefcdab89, 0x98badcfe, 0x10325476);
    const whole = data.length & ~63, rest = data.length - whole;
    const tail = new Uint8Array(rest < 56 ? 64 : 128);
    tail.set(data.subarray(whole));
    tail[rest] = 0x80;
    const end = new DataView(tail.buffer);
    end.setUint32(tail.length - 8, (data.length * 8) >>> 0, true);
    end.setUint32(tail.length - 4, Math.floor(data.length / 2 ** 29), true);
    const w = new Int32Array(16);
    const block = (b, at) => {
        for (let i = 0; i < 16; i++, at += 4) w[i] = b[at] | (b[at + 1] << 8) | (b[at + 2] << 16) | (b[at + 3] << 24);
        let [a, x, c, d] = h;
        for (let i = 0; i < 64; i++) {
            const r = i >> 4;
            const f = r === 0 ? (x & c) | (~x & d) : r === 1 ? (d & x) | (~d & c) : r === 2 ? x ^ c ^ d : c ^ (x | ~d);
            const g = r === 0 ? i : r === 1 ? (5 * i + 1) & 15 : r === 2 ? (3 * i + 5) & 15 : (7 * i) & 15;
            const t = (a + f + k[i] + w[g]) | 0, n = s[r * 4 + (i & 3)];
            a = d;
            d = c;
            c = x;
            x = (x + ((t << n) | (t >>> (32 - n)))) | 0;
        }
        h[0] += a;
        h[1] += x;
        h[2] += c;
        h[3] += d;
    };
    for (let at = 0; at < whole; at += 64) block(data, at);
    for (let at = 0; at < tail.length; at += 64) block(tail, at);
    return new Uint8Array(h.buffer);
}
