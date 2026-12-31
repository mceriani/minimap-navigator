/**
 * Il dialogo con la scheda, senza la pagina: riconoscerla, copiarne la memoria, scriverla, rileggerla, ascoltarla.
 * Il protocollo è quello di Espressif, con la loro libreria esptool-js. Non si scrivono mai gli eFuse, che non si possono cancellare.
 */
import { ESPLoader, Transport } from "esptool-js";

export const MEGA = 1024 * 1024;
export const FLASH = 32 * MEGA;
/** Un cavo lungo o un driver diverso possono non reggere la più alta: si comincia da quella, e dopo qualche errore si scende. */
const SPEEDS = [921600, 460800, 115200];
/** Dove sta il programma di avvio, e dove finisce il suo posto. */
const BOOT = 0x2000, BOOT_END = 0xf000;
const SECTOR = 4096;
/** Quanto si legge o si scrive alla volta: se un pezzo va male si rifà solo quello. */
const PIECE = MEGA / 4;
const TRIES = 3;
const DRIVER = "Se succede ancora, installa il driver CH343SER dal sito di chi fa il chip, wch-ic.com, e riprova. Se non basta, copia i messaggi e mandali a chi ti aiuta.";
/** Dopo un'interruzione non si salva un'altra copia: sullo schermo c'è già un pezzo del nostro programma. */
export const RESUME = "premi Collega lo schermo, poi Ho già la copia, poi Installa";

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
export const backupMinutes = (speed = SPEEDS[0]) => Math.ceil((FLASH * 10 * 1.06) / speed / 60);

export class Board {
    /** [port] è la porta scelta da chi usa la pagina, [say] scrive una riga nel registro. */
    constructor(port, say) {
        this.port = port;
        this.say = say;
        this.listening = null;
        this.speed = SPEEDS[0];
        this.errors = 0;
        /** Che cosa fare se il lavoro si interrompe dopo aver cominciato a scrivere; null se non si è scritto niente. */
        this.resume = null;
        this.gone = new Promise((_, no) => {
            port.addEventListener?.("disconnect", () => {
                this.lost = true;
                no(new Trouble("Il cavo si è staccato.", this.resume !== null ? `Lo schermo può restare nero, ma non è rovinato: riattacca il cavo, ${this.resume}.`
                    : "Non ho scritto niente. Riattacca il cavo, premi Collega lo schermo e riprova."));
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
        this.loader = new ESPLoader({ transport: this.transport, baudrate: this.speed, romBaudrate: 115200, terminal, debugLogging: false });
        try {
            this.loader.FLASH_READ_TIMEOUT = 10_000;
            await this.here(this.loader.main());
            // Se la velocità chiesta non regge la libreria torna da sola a 115200, che è lentissima: prima si prova quella di mezzo.
            if (this.loader.baudrate !== this.speed) throw new Error(`${this.speed} non regge`);
            if (this.loader.chip.CHIP_NAME === "ESP32-P4" && !this.loader.secureDownloadMode) {
                // Le prime domande alla velocità alta: se non la regge si vede qui.
                this.revision = await this.here(this.loader.chip.getChipRevision(this.loader));
                this.flashId = await this.here(this.loader.readFlashId());
            }
        } catch (e) {
            this.say(`errore: ${e.message}`);
            const name = this.loader?.chip?.CHIP_NAME;
            await this.release();
            if (e instanceof Trouble) throw e;
            if (name && name !== "ESP32-P4") throw this.wrong(name);
            // Il chip aveva risposto, poi non più: è il passaggio alla velocità alta che non regge.
            if (name && this.slower()) {
                await sleep(300);
                return this.connect();
            }
            if (/Failed to open|open serial|already open|NetworkError/i.test(`${e.name} ${e.message}`)) {
                throw new Trouble("La porta è occupata da un altro programma.", "Chiudi le altre finestre o programmi che usano lo schermo, stacca e riattacca il cavo e riprova.");
            }
            const mute = new Trouble("Lo schermo non risponde.", "Tieni premuto il tasto BOOT dello schermo, premi e lascia RESET, poi lascia BOOT. Riprova. Se non basta, prova un altro cavo o un'altra presa del PC.");
            mute.mute = true;
            throw mute;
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
        const size = this.loader.DETECTED_FLASH_SIZES[(this.flashId >> 16) & 0xff];
        if (size !== "32MB") {
            await this.release();
            throw new Trouble(`La memoria dello schermo non è della misura giusta: ${size ?? "non si legge"} invece di 32MB.`, "Non ho scritto niente. Copia i messaggi e mandali a chi ti aiuta.");
        }
        this.say(`Chip ESP32-P4 revisione ${this.revisionText()}, memoria 32 MB, velocità ${this.speed}`);
        return this;
    }

    wrong(chip) {
        return new Trouble(`Questo apparecchio non è lo schermo: ha un chip ${chip}.`, "Non ho scritto niente. Controlla di aver scelto la porta giusta.");
    }

    revisionText() {
        return `${Math.floor(this.revision / 100)}.${this.revision % 100}`;
    }

    /** Passa alla velocità più bassa che segue, e ci resta. false se è già la più bassa. */
    slower() {
        const next = SPEEDS[SPEEDS.indexOf(this.speed) + 1];
        if (next === undefined) return false;
        this.speed = next;
        this.errors = 0;
        this.say(`troppi errori: scendo a ${next}`);
        return true;
    }

    /**
     * Fa [job] finché riesce, ricollegandosi dopo ogni errore. Al terzo errore si va più piano, anche se erano in punti diversi. Alla velocità più bassa, dopo tre
     * errori di fila ci si arrende con [failed].
     */
    async insist(what, job, failed) {
        for (let k = 1, last = 0; ; k++) {
            try {
                if (this.loader === null) await this.connect();
                return await job();
            } catch (e) {
                // Un cavo staccato o un altro chip non si aggiustano riprovando.
                if (e instanceof Trouble && !e.mute) throw e;
                this.say(`${what}, tentativo ${k}: ${e.message}`);
                this.errors++;
                if (this.speed === SPEEDS.at(-1)) {
                    if (++last >= TRIES) throw failed();
                } else if (this.errors >= TRIES) this.slower();
                await this.release();
                await sleep(300);
            }
        }
    }

    /** Legge un pezzo. La libreria confronta l'impronta calcolata dal chip con quella dei byte arrivati. */
    read(at, size) {
        return this.insist(`lettura a 0x${at.toString(16)}`, () => this.here(this.loader.readFlash(at, size)),
            () => new Trouble("La lettura della memoria si è interrotta, anche andando piano.", `Non ho scritto niente. Stacca e riattacca il cavo e riprova, meglio con un altro cavo. ${DRIVER}`));
    }

    /**
     * Prima di copiare: un guasto se sullo schermo non c'è più il programma di fabbrica intero. [ours] sono i file che scriviamo noi: ne basta un settore, perché una
     * scrittura può essersi interrotta in qualunque punto. Le impronte le calcola il chip: meno di un minuto. [returning]: si sa che si stava tornando a quello di fabbrica.
     */
    async factory(ours, returning) {
        const boot = await this.read(BOOT, BOOT_END - BOOT);
        const mine = await this.insist("controllo di che cosa c'è sullo schermo", async () => {
            for (const s of sectors(ours)) if ((await this.md5(s.address, s.data.length)) === hex(md5(s.data))) return s;
            return null;
        }, () => new Trouble("Non riesco a leggere che cosa c'è sullo schermo.", `Non ho scritto niente. ${DRIVER}`));
        if (mine !== null) this.say(`a 0x${mine.address.toString(16)} c'è già il nostro programma (${mine.name})`);
        const back = "scegli di nuovo il file in «Rimettere il programma di fabbrica», in fondo";
        const todo = returning ? `Il ritorno al programma di fabbrica non è finito, e una copia fatta adesso non servirebbe: ${back}.`
            : `Non serve un'altra copia. Se stai installando, premi Ho già la copia, poi Installa. Se invece stavi rimettendo il programma di fabbrica, ${back}: va bene quello salvato la prima volta, o l'immagine ufficiale di Waveshare.`;
        if (mine !== null) throw new Trouble("Sullo schermo c'è già il nostro programma.", todo);
        if (!wholeProgram(boot)) throw new Trouble("Sullo schermo il programma di fabbrica non è intero: una scrittura si è interrotta.", todo);
    }

    /** Tutta la memoria, pezzo per pezzo: [each] riceve i byte in ordine. */
    async backup(each, progress) {
        for (let at = 0; at < FLASH; at += PIECE) {
            await each(await this.read(at, PIECE));
            progress((at + PIECE) / FLASH);
        }
    }

    /** Quel file è già sullo schermo, uguale? In un attimo: l'impronta la calcola il chip. */
    has(f) {
        return this.insist(`controllo ${f.name}`, async () => (await this.md5(f.address, f.data.length)) === hex(md5(f.data)),
            () => new Trouble("Non riesco a leggere che cosa c'è sullo schermo.", `Non ho scritto niente. ${DRIVER}`));
    }

    async md5(at, size) {
        return (await this.here(this.loader.flashMd5sum(at, size))).toLowerCase();
    }

    /**
     * Scrive [files], ognuno {name, address, data}, nell'ordine in cui sono. Quello che c'è già uguale non si riscrive. Poi fa calcolare al chip l'impronta di quello
     * che c'è in memoria e la confronta con quella del file: solo se coincidono tutte è andata bene. [resume]: che cosa premere se si interrompe.
     */
    async write(files, progress, resume) {
        this.resume = resume;
        const pieces = files.flatMap((f) => {
            const out = [];
            for (let k = 0; k < f.data.length; k += MEGA) out.push({ name: f.name, address: f.address + k, data: f.data.subarray(k, k + MEGA) });
            return out;
        });
        const total = pieces.reduce((n, p) => n + p.data.length, 0);
        const failed = () => new Trouble("La scrittura si è interrotta, anche andando piano.", `Lo schermo non è rovinato: stacca e riattacca il cavo, ricarica la pagina, ${resume}. ${DRIVER}`);
        let done = 0;
        for (const p of pieces) {
            await this.insist(`scrittura a 0x${p.address.toString(16)}`, () => this.writePiece(p, (n) => progress(((done + n) / total) * 0.95)), failed);
            done += p.data.length;
        }
        let checked = 0;
        for (const f of files) {
            const wanted = hex(md5(f.data)), got = await this.insist(`controllo ${f.name}`, () => this.md5(f.address, f.data.length), failed);
            this.say(`controllo ${f.name}: ${got === wanted ? "uguale" : `DIVERSO, ${got} invece di ${wanted}`}`);
            if (got !== wanted) throw new Trouble("Quello che c'è sullo schermo non è uguale al file.", `Ricarica la pagina, ${resume}. Se succede ancora, copia i messaggi e mandali a chi ti aiuta.`);
            progress(0.95 + (++checked / files.length) * 0.05);
        }
        this.resume = null;
    }

    async writePiece(p, progress) {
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

/** I nostri file divisi in settori, senza quelli tutti uguali: vuoti lo sono anche in fabbrica. */
function* sectors(files) {
    for (const f of files) {
        for (let k = 0; k < f.data.length; k += SECTOR) {
            const data = f.data.subarray(k, k + SECTOR);
            if (data.some((b) => b !== data[0])) yield { name: f.name, address: f.address + k, data };
        }
    }
}

/** true se in [b] c'è un programma di avvio per ESP32-P4 intero: 0xE9, il numero del chip (18), e in fondo il byte di controllo che guarda anche il chip. */
/**
 * Gli appunti che lo schermo tiene anche spento (NVS di ESP-IDF) sono suoi, interi, e non vuoti? Ogni pagina da 4096 byte è vuota, oppure comincia con uno stato
 * conosciuto, la versione e un'impronta. Se la prima installazione si è interrotta lì c'è ancora un pezzo del programma di fabbrica, che così si riconosce.
 */
export function wholeNotes(b) {
    let full = 0;
    for (let at = 0; at < b.length; at += 4096) {
        const p = b.subarray(at, at + 4096);
        if (p.every((x) => x === 0xff)) continue;
        const v = new DataView(p.buffer, p.byteOffset, 32);
        if (![0xfffffffe, 0xfffffffc, 0xfffffff8].includes(v.getUint32(0, true)) || p[8] !== 0xfe || v.getUint32(28, true) !== crc32(p.subarray(4, 28))) return false;
        full++;
    }
    return full > 0;
}

/** La stessa di zlib, ma cominciando da 0xffffffff: così la fa ESP-IDF. */
export function crc32(b) {
    let c = 0;
    for (const x of b) {
        c ^= x;
        for (let k = 0; k < 8; k++) c = (c >>> 1) ^ (c & 1 ? 0xedb88320 : 0);
    }
    return ~c >>> 0;
}

function wholeProgram(b) {
    if (b[0] !== 0xe9 || (b[12] | (b[13] << 8)) !== 18) return false;
    const v = new DataView(b.buffer, b.byteOffset, b.length);
    let at = 24, sum = 0xef;
    for (let i = 0; i < b[1]; i++) {
        if (at + 8 > b.length) return false;
        const size = v.getUint32(at + 4, true);
        at += 8;
        if (at + size >= b.length) return false;
        for (const end = at + size; at < end; at++) sum ^= b[at];
    }
    return b[at | 15] === sum;
}

/**
 * Controlla il file di una copia e lo prepara: {data, min, max}, con le revisioni ammesse dal programma. Va bene la copia salvata da qui, da 32 MB, o l'immagine
 * ufficiale di Waveshare, da 16: il resto della memoria allora si riempie di FF, come se fosse cancellata. [ours]: i nostri file, che lì dentro non ci devono essere.
 */
export function inspectBackup(file, ours) {
    const todo = "Non ho scritto niente. Scegli il file salvato da questa pagina prima di installare, o l'immagine ufficiale di Waveshare.";
    const bad = (why) => new Trouble(`Questo file non è una copia dello schermo: ${why}.`, todo);
    if (file.length !== FLASH && file.length !== FLASH / 2) throw bad(`è lungo ${(file.length / MEGA).toFixed(1)} MB invece di 32 o 16`);
    for (const s of sectors(ours)) {
        if (s.address + s.data.length <= file.length && s.data.every((b, i) => file[s.address + i] === b)) throw new Trouble("Questo file contiene il nostro programma, non quello di fabbrica.", todo);
    }
    if (!wholeProgram(file.subarray(BOOT, BOOT_END))) throw bad("non comincia con un programma intero per il suo chip");
    let data = file;
    if (file.length !== FLASH) {
        data = new Uint8Array(FLASH).fill(0xff);
        data.set(file);
    }
    const word = (at) => data[BOOT + at] | (data[BOOT + at + 1] << 8);
    return { data, min: word(15), max: word(17) };
}

/**
 * Una copia divisa in file da scrivere. Il programma di avvio va per ultimo: finché non c'è, chi guarda sa che manca qualcosa. Scritto per primo, una copia rimessa a
 * metà sembrerebbe intera.
 */
export const backupFiles = (data) => [[0, BOOT, "copia, inizio"], [BOOT_END, FLASH, "copia"], [BOOT, BOOT_END, "copia, avvio"]]
    .map(([from, to, name]) => ({ name, address: from, data: data.subarray(from, to) }));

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
