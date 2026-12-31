/** La pagina: che cosa si può premere, che cosa si legge. Il lavoro sulla scheda sta in scheda.js. */
import { radioTrouble, reason, shorten, starts } from "./messaggi.js";
import { backupFiles, backupMinutes, Board, FLASH, inspectBackup, RESUME, Trouble, wholeNotes } from "./scheda.js";

const $ = (id) => document.getElementById(id);
/** I programmi stanno dentro la pagina: {version, sets: [{name, min, max, files: [{name, address, data}]}]}. */
const programs = JSON.parse($("programmi").textContent);
/** Cambia quando cambia la pagina, anche se i programmi restano gli stessi: si legge nei messaggi. */
const EDITION = 5;
const bytes = (text) => Uint8Array.from(atob(text), (c) => c.charCodeAt(0));

/**
 * Un ritorno al programma di fabbrica cominciato e non finito: allora non si manda a premere Installa. Vale anche ricaricando la pagina, se il browser lo permette.
 */
const RETURN = "premi Collega lo schermo e scegli di nuovo il file in «Rimettere il programma di fabbrica», in fondo";
let returning = false;
try {
    returning = localStorage.getItem("ritorno") !== null;
} catch {}
function setReturning(on) {
    returning = on;
    try {
        if (on) localStorage.setItem("ritorno", "1");
        else localStorage.removeItem("ritorno");
    } catch {}
}

let board = null, copied = false, busy = false, awake = null, heard = null;
let log = [];
/** Quante righe si tengono. */
const MOST = 5000;

function say(line) {
    const at = new Date().toTimeString().slice(0, 8);
    log.push(`${at} ${line}`);
    if (log.length > MOST) {
        log = shorten(log);
        // L'inizio serve sempre: se no di uno schermo che riparte da ore resterebbero solo gli ultimi minuti.
        if (log.length > MOST / 2) log.splice(500, log.length - MOST / 2, "(qui ho tolto delle righe)");
    }
    const box = $("registro");
    const low = box.scrollTop + box.clientHeight > box.scrollHeight - 30;
    box.textContent = log.slice(-600).join("\n");
    if (low) box.scrollTop = box.scrollHeight;
}

function tell(kind, title, text) {
    $("esito").hidden = false;
    $("esito").className = kind;
    $("titolo").textContent = title;
    $("spiega").textContent = text;
    $("barra").hidden = true;
    say(`** ${title} ${text}`);
}

function progress(part) {
    $("barra").hidden = false;
    $("barra").value = part;
}

function refresh() {
    const on = board !== null && !busy;
    $("collega").disabled = $("tutte").disabled = busy;
    $("copia").disabled = $("salta").disabled = $("rimetti").disabled = $("ascolta").disabled = !on;
    $("installa").disabled = !on || !copied;
    $("passo2").classList.toggle("spenta", board === null);
    $("passo3").classList.toggle("spenta", board === null || !copied);
}

/** Un lavoro alla volta; ogni guasto finisce scritto in chiaro. */
async function work(job) {
    if (busy) return;
    busy = true;
    refresh();
    try {
        // Se il PC si addormenta il lavoro si interrompe.
        awake = await navigator.wakeLock?.request("screen").catch(() => null);
        await job();
    } catch (e) {
        say(`errore: ${e.stack ?? e}`);
        if (e instanceof Trouble) tell("male", e.message, e.todo);
        else {
            // Senza una copia salvata non si manda nessuno a premere "Ho già la copia".
            const next = board?.resume ?? (returning ? RETURN : copied ? RESUME : "premi Collega lo schermo e riprova");
            tell("male", "Qualcosa è andato storto.", `Stacca e riattacca il cavo, ricarica la pagina, ${next}. Se succede ancora, copia i messaggi e mandali a chi ti aiuta.`);
        }
        await board?.release();
        if (board?.lost || !board?.known) board = null;
    } finally {
        awake?.release().catch(() => {});
        busy = false;
        refresh();
    }
}

/** I programmi per la revisione di questo chip: ne esistono due e non si possono scambiare. */
function programsFor(revision) {
    const set = programs.sets.find((s) => revision >= s.min && revision <= s.max);
    if (set === undefined) throw new Trouble(`Non ho il programma per questa versione del chip (${Math.floor(revision / 100)}.${revision % 100}).`, "Non ho scritto niente. Copia i messaggi e mandali a chi ti aiuta.");
    return set;
}

/**
 * Sullo schermo c'è già il nostro programma con i suoi appunti: il telefono abbinato e il verso dell'immagine. Allora si tengono, anche dopo un'installazione
 * interrotta: gli appunti si scrivono solo quando non ci sono.
 */
async function hasNotes() {
    if (returning || !(await hasOurs())) return false;
    const f = ours().find((f) => f.name === "nvs");
    return wholeNotes(await board.read(f.address, f.data.length));
}
/** La tabella è nostra, e in fabbrica è diversa. */
const hasOurs = () => board.has(ours().find((f) => f.name === "tabella"));

async function connect(filters) {
    let port;
    try {
        port = await navigator.serial.requestPort({ filters });
    } catch (e) {
        if (e.name !== "NotFoundError") throw e;
        return tell("", "Non hai scelto nessuna porta.", "Se l'elenco era vuoto, apri «L'elenco è vuoto» qui sotto.");
    }
    // La presa di fianco arriva direttamente al chip: ha il numero di chi fa il chip.
    if (port.getInfo().usbVendorId === 0x303a) throw new Trouble("Il cavo è nella presa sbagliata.", "Spostalo in quella di fianco, con scritto USB TO UART, e premi di nuovo Collega lo schermo.");
    await work(async () => {
        tell("", "Mi collego...", "Lo schermo diventa nero: è normale.");
        await board?.silence();
        await board?.release();
        board = new Board(port, say);
        await board.connect();
        programsFor(board.revision);
        board.known = true;
        // Se c'è già il nostro programma la copia di fabbrica non si può più fare, e non serve.
        const mine = !returning && (await hasOurs());
        const notes = await hasNotes();
        if (mine) copied = true;
        tell("bene", "Schermo trovato.", mine ? `C'è già il nostro programma: la copia di quello di fabbrica si fa solo la prima volta, quindi salta il punto 2 e premi Installa.${notes ? " Il telefono abbinato e il verso dell'immagine restano come sono." : ""}` : returning ? "Il ritorno al programma di fabbrica non è finito: scegli di nuovo il file in «Rimettere il programma di fabbrica», in fondo." : copied ? "Premi Installa." : "Adesso salva la copia del programma di fabbrica. Se l'hai già salvata, premi Ho già la copia.");
    });
}

const filesOf = (set) => set.files.map((f) => ({ ...f, data: bytes(f.data) }));
/** Tutto quello che scriviamo noi, per i due chip: serve a riconoscerlo. */
const ours = () => programs.sets.flatMap(filesOf);

/** Mostra quanto manca. Se la velocità cambia ricomincia a misurare, se no i minuti sarebbero quelli di prima. */
function countdown() {
    let speed = board.speed, from = Date.now(), first = 0;
    return (part) => {
        progress(part);
        const slow = speed !== board.speed;
        if (slow) (speed = board.speed), (from = Date.now()), (first = part);
        // All'inizio, e appena cambiata, vale il conto fatto dalla velocità: per scrivere è il caso peggiore.
        const left = part - first > 0.01 ? ((Date.now() - from) / (part - first)) * (1 - part) / 60000 : backupMinutes(speed) * (1 - part);
        const minutes = Math.max(1, Math.ceil(left));
        $("spiega").textContent = `Non staccare il cavo. ${minutes === 1 ? "Manca circa un minuto" : `Mancano circa ${minutes} minuti`}.${speed < 921600 ? " Vado più piano perché si perdevano dei dati." : ""}`;
    };
}

async function backup() {
    await ready();
    tell("", "Guardo che cosa c'è sullo schermo...", "Ci vuole meno di un minuto.");
    await board.factory(ours(), returning);
    const all = new Uint8Array(FLASH);
    let at = 0;
    tell("", "Salvo la copia...", "Non staccare il cavo.");
    await board.backup(
        (part) => {
            all.set(part, at);
            at += part.length;
        },
        countdown(),
    );
    inspectBackup(all, ours());
    const link = document.createElement("a");
    link.href = URL.createObjectURL(new Blob([all], { type: "application/octet-stream" }));
    link.download = `schermo-copia-di-fabbrica-${new Date().toISOString().slice(0, 10)}.bin`;
    link.click();
    setTimeout(() => URL.revokeObjectURL(link.href), 60000);
    copied = true;
    tell("bene", "Copia finita.", `Controlla che nella cartella Download ci sia ${link.download}, da 32 MB. Se Chrome chiede se tenerlo, premi «Conserva». Poi premi Installa.`);
}

/** Dopo aver ascoltato lo schermo bisogna ricollegarsi. */
async function ready() {
    if (!board.loader) await board.connect();
}

async function install() {
    await ready();
    const set = programsFor(board.revision);
    tell("", "Installo...", "Non staccare il cavo.");
    const kept = !$("daCapo").checked && (await hasNotes());
    say(`installo ${programs.version}, ${set.name}, ${kept ? "tenendo gli appunti" : "con gli appunti vuoti"}`);
    setReturning(false);
    await board.write(filesOf(set).filter((f) => !(kept && f.name === "nvs")), countdown(), RESUME);
    // Se la pagina resta aperta, la volta dopo si riparte dalla scelta più prudente.
    $("daCapo").checked = false;
    tell("bene", "Installato, ed è uguale al file.", `Lo schermo riparte. ${kept ? "Se un telefono era già abbinato, compare che lo schermo lo aspetta" : "Tra qualche secondo deve comparire «Prova dello schermo»"}. Aspetto che dica com'è andata: può volerci un minuto.`);
    await listen(true, kept);
}

async function restore(file) {
    const { data, min, max } = inspectBackup(new Uint8Array(await file.arrayBuffer()), ours());
    await ready();
    if (board.revision < min || board.revision > max) {
        const text = (n) => `${Math.floor(n / 100)}.${n % 100}`;
        throw new Trouble("Questo file è per uno schermo con un altro chip.", `Non ho scritto niente. Il file va bene per i chip da ${text(min)} a ${text(max)}, il tuo è ${text(board.revision)}: scegli la copia salvata da questo schermo, o un'altra immagine ufficiale.`);
    }
    tell("", "Rimetto il programma di fabbrica...", "Non staccare il cavo.");
    setReturning(true);
    await board.write(backupFiles(data), countdown(), RETURN);
    setReturning(false);
    tell("bene", "Rimesso, ed è uguale al file.", "Lo schermo riparte con il programma di fabbrica.");
    await listen(false);
}

/** Lo schermo dice da solo com'è andata: la riga comincia con PROVA. */
async function listen(ours, kept = false) {
    heard = null;
    clearTimeout(listen.timer);
    if (ours) {
        listen.timer = setTimeout(() => {
            if (heard === null) tell("male", "Lo schermo non dice com'è andata.", "Guarda che cosa si vede, copia i messaggi e mandali a chi ti aiuta.");
        }, 150000);
    }
    let run = [], runs = 0;
    await board.listen((line) => {
        say(line);
        if (starts(line)) {
            // La prima partenza l'abbiamo chiesta noi. Quello che aveva detto prima di ripartire non vale più.
            runs++;
            const after = "Se fra due minuti qui c'è ancora questa scritta, stacca il cavo, aspetta dieci secondi, riattaccalo, premi Collega lo schermo e poi Riavvia lo schermo e ascolta. Se torna uguale, copia i messaggi e mandali a chi ti aiuta.";
            if (runs > 1 && radioTrouble(run)) {
                heard = null;
                tell("", "La radio non risponde ancora, lo schermo ci riprova.", `Per riprovare si spegne e si riaccende da solo, al massimo quattro volte: è normale. Lascialo fare per un minuto. Poi resta acceso, anche senza radio, e qui compare com'è andata. ${after}`);
            } else if (runs === 3 || (runs > 3 && heard !== null)) {
                heard = null;
                const why = reason(run);
                tell("male", "Lo schermo si ferma e ci riprova.", `Non è rovinato, e puoi sempre installare di nuovo. ${why ? `Ogni volta si ferma con questo messaggio: ${why}. ` : ""}Lascialo fare per un minuto: dopo tre prove smette da solo, e qui compare che cosa non va. ${after}`);
            }
            run = [];
        }
        if (run.length < 500) run.push(line);
        const m = line.match(/PROVA tocco=(\S+) radio=(\S+) versione=(\S*) bluetooth=(\S+)(?: pannello=(\S+)(?: avvio=(\S+))? causa=(.*))?/);
        if (m === null || m[0] === heard) return;
        heard = m[0];
        if (m[6] === "minimo") {
            return tell("male", "Lo schermo non è riuscito a partire del tutto.", `Ha provato tre volte e si è fermato ogni volta (${m[7].trim() || "causa non detta"}). Adesso aspetta, ${m[5] === "si" ? "con un avviso sullo schermo" : "con lo schermo nero"}: non è rovinato. Copia i messaggi e mandali a chi ti aiuta.`);
        }
        const bad = [];
        // I programmi prima della 0.1.2 del pannello non dicono niente.
        const dark = m[5] === "no";
        if (dark) bad.push(`il pannello non si accende (${m[7].trim() || "causa non detta"})`);
        if (m[1] !== "si") bad.push("il tocco non risponde");
        if (m[2] !== "si") bad.push("la radio non risponde");
        else if (m[4] !== "si") bad.push("il Bluetooth non parte");
        // Finite le prove della radio lo schermo dice che cosa l'aveva fermata.
        const why = !dark && m[4] !== "si" && m[7] ? ` (${m[7].trim()})` : "";
        if (bad.length > 0) tell("male", `Lo schermo è partito, ma ${bad.length > 1 ? `${bad.slice(0, -1).join(", ")} e ` : ""}${bad.at(-1)}.`, dark ? "Resta nero, ma non è rovinato: ha provato tre volte e adesso è fermo ad aspettare. Stacca il cavo, aspetta dieci secondi, riattaccalo, premi Collega lo schermo e poi Riavvia lo schermo e ascolta. Se dice ancora così, copia i messaggi e mandali a chi ti aiuta." : m[4] !== "si" ? `Non toccare altro sullo schermo. Resta acceso, ma il telefono non lo può trovare${why}. Stacca il cavo, aspetta dieci secondi, riattaccalo, premi Collega lo schermo e poi Riavvia lo schermo e ascolta. Se dice ancora così, copia i messaggi e mandali a chi ti aiuta.` : "Non toccare altro sullo schermo: copia i messaggi e mandali a chi ti aiuta.");
        else tell("bene", "Lo schermo è partito e il Bluetooth è acceso.", (kept ? "Se lo schermo aspetta il telefono già abbinato, per vedere la prova dello schermo spegni il Bluetooth del telefono e tieni premuto «Prova dello schermo» in basso. " : "") + "Adesso guarda lo schermo: la scritta ALTO deve essere in alto e dritta, con PRESE USB QUI dalla parte delle prese (se non è dritta tieni premuto il tasto in basso: ogni volta fa un quarto di giro), i colori devono corrispondere al loro nome, e toccandolo deve comparire un cerchio sotto il dito. Se è nero o non è così, copia i messaggi e mandali a chi ti aiuta.");
    });
}

$("versione").textContent = programs.version;
$("minuti").textContent = backupMinutes();
$("minuti2").textContent = backupMinutes();
if (!("serial" in navigator)) {
    $("inadatto").hidden = false;
    for (const id of ["passo1", "passo2", "passo3"]) $(id).hidden = true;
} else {
    navigator.serial.addEventListener("disconnect", (e) => {
        if (board === null || e.target !== board.port || busy) return;
        board = null;
        clearTimeout(listen.timer);
        tell("", "Lo schermo si è scollegato.", "Se hai staccato il cavo va bene così. Per ricominciare riattaccalo e premi Collega lo schermo.");
        refresh();
    });
}
const start = (filters) => connect(filters).catch((e) => work(() => Promise.reject(e)));
$("collega").onclick = () => start([{ usbVendorId: 0x1a86 }, { usbVendorId: 0x303a }]);
$("tutte").onclick = () => start([]);
$("copia").onclick = () => work(backup);
$("salta").onclick = () => {
    copied = true;
    tell("", "Va bene.", "Adesso premi Installa.");
    refresh();
};
$("installa").onclick = () => work(install);
$("ascolta").onclick = () => work(() => listen(false));
$("rimetti").onclick = () => $("file").click();
$("file").onchange = (e) => {
    const file = e.target.files[0];
    e.target.value = "";
    if (file) work(() => restore(file));
};
$("copiaMessaggi").onclick = async () => {
    const text = `Pagina ${programs.version}, edizione ${EDITION}, ${navigator.userAgent}\n${shorten(log).join("\n")}`;
    try {
        await navigator.clipboard.writeText(text);
    } catch {
        const box = document.createElement("textarea");
        box.value = text;
        document.body.append(box);
        box.select();
        document.execCommand("copy");
        box.remove();
    }
    $("copiaMessaggi").textContent = "Copiati";
    setTimeout(() => ($("copiaMessaggi").textContent = "Copia i messaggi"), 2000);
};
addEventListener("beforeunload", (e) => busy && e.preventDefault());
refresh();
