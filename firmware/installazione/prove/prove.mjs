/**
 * Prova la pagina vera, creata/installa-schermo.html, aperta da file dentro Chromium con la scheda finta.
 *   CHROME=/percorso/chrome node prove/prove.mjs [cartella per le schermate] [solo i gruppi con questo nome]
 * PAGINA=file.html ne prova un'altra, per esempio la prossima edizione prima di metterla in creata/.
 */
import { build } from "esbuild";
import { chromium } from "playwright-core";
import { mkdtempSync, readFileSync, statSync, writeFileSync, truncateSync, copyFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { dirname, join } from "node:path";
import { fileURLToPath, pathToFileURL } from "node:url";
import { crc32 } from "node:zlib";

const here = dirname(fileURLToPath(import.meta.url));
const page = process.env.PAGINA ?? join(here, "../creata/installa-schermo.html");
const shots = process.argv[2];
const fake = (await build({ entryPoints: [join(here, "finta.js")], bundle: true, format: "iife", write: false, logLevel: "error" })).outputFiles[0].text;
const programs = JSON.parse(readFileSync(page, "utf8").match(/<script id="programmi" type="application\/json">(.*?)<\/script>/s)[1]);
const browser = await chromium.launch({ executablePath: process.env.CHROME });
let bad = 0;
/** Le prove vanno a due a due: ogni gruppo tiene le sue righe e le scrive alla fine, se no si mescolerebbero. */
const groups = [];
const group = (name, run) => groups.push({ name, run });

/** Apre la pagina con una scheda finta fatta come dice [o]. */
async function open(check, o) {
    const context = await browser.newContext({ acceptDownloads: true, viewport: { width: 900, height: 1100 } });
    await context.grantPermissions(["clipboard-read", "clipboard-write"]).catch(() => {});
    const tab = await context.newPage();
    tab.on("pageerror", (e) => check(false, `errore nella pagina: ${e}`));
    if (o !== null) await tab.addInitScript(`${fake}; finta(${JSON.stringify(o)});`);
    await tab.goto(pathToFileURL(page).href);
    // Le scritte che durano poco: guardando ogni tanto si perderebbero.
    await tab.evaluate(() => {
        window.lette = [];
        new MutationObserver(() => lette.push(`${document.querySelector("#titolo").textContent} ${document.querySelector("#spiega").textContent}`)).observe(document.querySelector("#esito"), { subtree: true, childList: true, characterData: true });
    });
    return {
        tab,
        text: () => tab.textContent("#spiega"),
        until: (text, ms = 60000) => tab.waitForFunction((t) => document.querySelector("#titolo").textContent.includes(t), text, { timeout: ms }).then(() => true, async () => (check(false, `invece: ${await tab.textContent("#titolo")} ${await tab.textContent("#spiega")}`), false)),
        state: () => tab.evaluate(() => ({ writes: scheda.state.writes, resets: scheda.state.resets, efuse: scheda.state.efuse, bauds: scheda.state.bauds })),
        shot: async (name) => shots && tab.screenshot({ path: join(shots, `${name}.png`), fullPage: true }),
        close: () => context.close(),
    };
}
const same = (p, set) => p.tab.evaluate((files) => files.every((f) => { const b = atob(f.data); for (let i = 0; i < b.length; i++) if (scheda.state.flash[f.address + i] !== b.charCodeAt(i)) return false; return true; }), set.files);

const sum = (p) => p.tab.evaluate(() => new Uint32Array(scheda.state.flash.buffer).reduce((a, b) => (a * 31 + b) >>> 0, 0));
const sumOf = (path) => new Uint32Array(new Uint8Array(readFileSync(path)).buffer).reduce((a, b) => (a * 31 + b) >>> 0, 0);
const folder = mkdtempSync(join(tmpdir(), "copia-"));
/** Si collega; [change] prima mette qualcosa nella memoria della scheda. */
async function connected(check, o, change, arg) {
    const p = await open(check, o);
    if (change) await p.tab.evaluate(change, arg);
    await p.tab.click("#collega");
    await p.until("Schermo trovato");
    return p;
}
async function install(check, o, then) {
    const p = await connected(check, o);
    await p.tab.click("#salta");
    await p.tab.click("#installa");
    await then(p);
    await p.close();
}
async function save(p, name) {
    const path = join(folder, name), down = p.tab.waitForEvent("download", { timeout: 600000 });
    await p.tab.click("#copia");
    const d = await down;
    await d.saveAs(path);
    return { path, name: d.suggestedFilename() };
}
/** Le basta la memoria di fabbrica della scheda finta, che è sempre la stessa: così non si aspetta la copia di un altro gruppo. */
async function factoryFile(p, name) {
    const path = join(folder, name);
    const down = p.tab.waitForEvent("download");
    await p.tab.evaluate(() => { const a = document.createElement("a"); a.href = URL.createObjectURL(new Blob([scheda.state.flash])); a.download = "x"; a.click(); });
    await (await down).saveAs(path);
    return path;
}

group("giro completo", async (check) => {
    const o = await open(check, null);
    check(await o.tab.evaluate(() => isSecureContext && "serial" in navigator && typeof navigator.serial.requestPort === "function"), "aperta da file, il browser vero ha la porta seriale");
    await o.shot("0-aperta");
    await o.close();
    const p = await open(check, { revision: 301 });
    check(await p.tab.isDisabled("#copia") && await p.tab.isDisabled("#installa"), "prima di collegarsi non si può fare altro");
    await p.tab.click("#collega");
    check(await p.until("Schermo trovato"), "scheda 3.1 riconosciuta");
    check(await p.tab.isDisabled("#installa"), "non si installa senza la copia, se non lo si dice");
    check((await p.state()).writes.length === 0, "collegarsi non scrive niente");
    await p.shot("1-trovato");
    const before = await sum(p);
    const from = Date.now(), { path: copy, name } = await save(p, "copia.bin");
    check(statSync(copy).size === 32 * 1024 * 1024 && sumOf(copy) === before, `copia uguale alla memoria, ${name}, ${((Date.now() - from) / 1000).toFixed(0)} s di solo calcolo`);
    check(await p.until("Copia finita") && (await p.state()).writes.length === 0, "la copia non scrive niente");
    await p.tab.click("#installa");
    check(await p.until("Lo schermo è partito e il Bluetooth"), "installa, riavvia e legge che va");
    check((await p.text()).includes("Se è nero o non è così, copia i messaggi e mandali"), "dice che cosa fare se lo schermo è nero");
    await p.shot("3-installato");
    check(await same(p, programs.sets[0]), "in memoria c'è il programma per il chip 3.x");
    const s = await p.state();
    check(s.resets.at(-1) === "app", "alla fine lo schermo è acceso, non fermo in attesa");
    check(s.efuse === 0, "nessuna scrittura negli eFuse");
    await p.tab.click("#copiaMessaggi");
    const text = await p.tab.evaluate(() => navigator.clipboard.readText());
    check(text.includes("PROVA tocco=si") && text.includes("controllo ota_0: uguale") && text.includes("edizione 5") && !text.includes("\u001b"), "il tasto copia tutti i messaggi, senza codici di colore");
    // Dopo l'installazione una copia sarebbe del nostro programma.
    const reads = await p.tab.evaluate(() => scheda.state.reads);
    await p.tab.click("#copia");
    check(await p.until("c'è già il nostro programma") && await p.tab.evaluate(() => scheda.state.reads) - reads < 100, "dopo aver installato non salva una copia falsa, e lo dice subito senza leggere tutto");
    check((await p.text()).includes("premi Ho già la copia"), "  e dice che cosa premere");
    await p.shot("5-copia-falsa");
    // E torna indietro.
    await p.tab.setInputFiles("#file", copy);
    check(await p.until("Rimesso, ed è uguale", 300000), "rimette il programma di fabbrica");
    check(before === await sum(p), "la memoria è tornata identica");
    const last = (await p.state()).writes.at(-1);
    check(last[0] === 0x2000 && last[1] === 0xd000, "il programma di avvio lo rimette per ultimo");
    await p.close();
});

/** Interrotta in ogni punto: tra un file e l'altro, dentro ogni file, e mentre si rimette la copia. */
group("scritture interrotte", async (check) => {
    const p = await connected(check, {});
    const factory = await p.tab.evaluate(() => { window.fabbrica = scheda.state.flash.slice(); return true; });
    check(factory, "memoria di fabbrica");
    const refused = async (title, what) => {
        await p.tab.click("#copia");
        const ok = await p.tab.waitForFunction(() => !document.querySelector("#copia").disabled && document.querySelector("#titolo").textContent.startsWith("Sullo schermo"), null, { timeout: 60000 }).then(() => true, () => false);
        const t = await p.tab.textContent("#titolo");
        if (!ok || !title.test(t)) return check(false, `${what}: ${t}`);
        return check((await p.text()).includes("premi Ho già la copia") && await p.tab.isDisabled("#installa"), what);
    };
    const files = programs.sets[0].files;
    for (let n = 1; n < files.length; n++) {
        await p.tab.evaluate((fs) => { scheda.state.flash.set(fabbrica); for (const f of fs) scheda.state.flash.set(Uint8Array.from(atob(f.data), (c) => c.charCodeAt(0)), f.address); }, files.slice(0, n));
        await refused(/nostro programma/, `installazione interrotta dopo «${files[n - 1].name}»`);
    }
    await p.tab.evaluate(() => { scheda.state.flash.set(fabbrica); scheda.state.flash.fill(0xff, 0x2000, 0x8000); });
    await refused(/non è intero/, "interrotta appena cancellato il programma di avvio");
    await p.tab.evaluate((f) => { const b = Uint8Array.from(atob(f.data), (c) => c.charCodeAt(0)); scheda.state.flash.set(b.subarray(0, 1024), 0x2000); }, files[0]);
    await refused(/non è intero/, "interrotta dopo un solo kilobyte");
    await p.tab.evaluate((f) => { const b = Uint8Array.from(atob(f.data), (c) => c.charCodeAt(0)); scheda.state.flash.set(b.subarray(0, 9000), 0x2000); }, files[0]);
    await refused(/nostro programma/, "interrotta a metà del programma di avvio");
    await p.tab.evaluate((fs) => { scheda.state.flash.set(fabbrica); for (const f of fs.slice(5)) scheda.state.flash.set(Uint8Array.from(atob(f.data), (c) => c.charCodeAt(0)), f.address); scheda.state.flash.set(fabbrica.subarray(0, 0x400000)); }, files);
    await refused(/nostro programma/, "copia rimessa a metà, con l'inizio di fabbrica e la radio nostra");
    check((await p.state()).writes.length === 0, "  e non ha mai scritto niente");
    await p.tab.evaluate(() => scheda.state.flash.set(fabbrica));
    await p.tab.click("#copia");
    check(await p.until("Copia finita"), "con la memoria di fabbrica intera invece la salva");
    await p.close();
});

group("ripresa dopo il distacco", async (check) => {
    await install(check, { unplugAt: "write" }, async (p) => {
        check(await p.until("cavo si è staccato", 20000), "cavo staccato mentre scrive: lo dice subito");
        check((await p.text()).includes("premi Collega lo schermo, poi Ho già la copia, poi Installa"), "  e dice i tre tasti da premere");
        check(await p.tab.isDisabled("#installa") && !(await p.tab.isDisabled("#collega")), "  e si può ricominciare");
        const half = await p.tab.evaluate(() => Array.from(scheda.state.flash.subarray(0, 0x140000)));
        // La pagina ricaricata, con la scheda come è rimasta.
        const q = await connected(check, {}, (b) => scheda.state.flash.set(b), half);
        await q.tab.click("#copia");
        check(await q.until("c'è già il nostro programma"), "  ricaricata la pagina, non salva la copia falsa");
        await q.tab.click("#salta");
        await q.tab.click("#installa");
        check(await q.until("Lo schermo è partito") && await same(q, programs.sets[0]), "  Ho già la copia, Installa: finisce il lavoro");
        await q.close();
    });
    // Staccato mentre si rimette quello di fabbrica: non deve mandare a premere Installa, nemmeno dopo aver ricaricato la pagina.
    const r = await connected(check, {});
    const factory = await factoryFile(r, "ritorno.bin");
    const put = (fs) => { for (const f of fs) scheda.state.flash.set(Uint8Array.from(atob(f.data), (c) => c.charCodeAt(0)), f.address); };
    await r.tab.evaluate(put, programs.sets[0].files);
    await r.tab.evaluate(() => scheda.unplugAt("write"));
    await r.tab.setInputFiles("#file", factory);
    check(await r.until("cavo si è staccato", 60000), "cavo staccato mentre rimette il programma di fabbrica: lo dice subito");
    const returns = async () => { const t = await r.tab.textContent("#spiega"); return t.includes("scegli di nuovo il file") && !t.includes("Installa"); };
    check(await returns(), "  e manda a scegliere di nuovo il file, non a premere Installa");
    await r.tab.reload();
    await r.tab.evaluate(put, programs.sets[0].files.slice(5));
    await r.tab.click("#collega");
    check(await r.until("Schermo trovato") && await returns(), "  anche ricaricando la pagina");
    await r.tab.click("#copia");
    check(await r.until("c'è già il nostro programma") && await returns(), "  anche chiedendo un'altra copia");
    await r.tab.setInputFiles("#file", factory);
    check(await r.until("Rimesso, ed è uguale", 300000), "  e scegliendo il file finisce");
    await r.tab.click("#collega");
    check(await r.until("Schermo trovato") && (await r.text()).includes("Adesso salva la copia"), "  e dopo è come all'inizio");
    await r.close();
    const p = await connected(check, { unplugAt: "read" });
    await p.tab.click("#copia");
    check(await p.until("cavo si è staccato", 20000) && !(await p.text()).includes("Ho già la copia"), "cavo staccato mentre copia: lo dice subito, e non manda a dire che la copia c'è");
    await p.close();
});

group("chip e scritture", async (check) => {
    await install(check, { revision: 103 }, async (p) => {
        check(await p.until("Lo schermo è partito"), "scheda 1.3: installa");
        check(await same(p, programs.sets[1]), "in memoria c'è il programma per il chip prima della 3.0");
    });
    const refuse = async (o, title, what) => {
        const p = await open(check, o);
        await p.tab.click("#collega");
        check(await p.until(title), what);
        check((await p.state()).writes.length === 0 && await p.tab.isDisabled("#copia") && await p.tab.isDisabled("#installa"), "  e non scrive niente");
        await p.close();
    };
    await refuse({ chipId: 13 }, "non è lo schermo", "un altro chip: rifiutato");
    await refuse({ flashCode: 0x18 }, "misura giusta: 16MB", "memoria da 16 MB: rifiutata");
    await refuse({ revision: 1 }, "versione del chip (0.1)", "chip di prova 0.1: rifiutato");
    await refuse({ revision: 400 }, "versione del chip (4.0)", "chip 4.0, che non esisteva: rifiutato");
    await refuse({ vid: 0x303a }, "presa sbagliata", "cavo nell'altra presa: lo dice");
    await refuse({ dead: true }, "non risponde", "scheda muta: dice di premere BOOT");
    await refuse({ busy: true }, "occupata", "porta occupata: lo dice");
    await refuse({ none: true }, "Non hai scelto", "nessuna porta scelta: lo dice");
    await install(check, { tornWrite: 1 }, async (p) => check(await p.until("Lo schermo è partito") && await same(p, programs.sets[0]), "un byte scritto male: lo riscrive da solo"));
    await install(check, { tornWrite: 9 }, async (p) => {
        check(await p.until("scrittura si è interrotta", 120000), "un byte scritto male nove volte: lo dice, e non dice che è andata bene");
        await p.tab.click("#collega");
        await p.until("Schermo trovato");
        await p.tab.click("#installa");
        check(await p.until("Lo schermo è partito") && await same(p, programs.sets[0]), "  e installando di nuovo lo corregge");
    });
    await install(check, { speaks: ["I (1) display: PROVA tocco=si radio=si versione=1.4.0 bluetooth=no"] }, async (p) => {
        check(await p.until("il Bluetooth non parte"), "Bluetooth fermo: lo dice");
        check((await p.tab.textContent("#spiega")).startsWith("Non toccare altro sullo schermo"), "  e per prima cosa dice di non toccare altro");
        await p.shot("4-bluetooth-fermo");
    });
    const dark = "PROVA tocco=si radio=si versione=2.13.1 bluetooth=si pannello=no causa=comandi di accensione: ESP_ERR_TIMEOUT";
    await install(check, { speaks: [`I (1) display: ${dark}`, `I (11000) display: ${dark}`] }, async (p) => {
        check(await p.until("il pannello non si accende (comandi di accensione: ESP_ERR_TIMEOUT)"), "pannello spento: lo dice, con la causa");
        check((await p.text()).includes("Resta nero, ma non è rovinato"), "  e dice che cosa fare");
        await p.shot("6-pannello-spento");
    });
    await install(check, { speaks: ["I (1) display: PROVA tocco=no radio=si versione=2.13.1 bluetooth=no pannello=no causa=collegamento: bloccato"] }, async (p) => check(await p.until("il pannello non si accende (collegamento: bloccato), il tocco non risponde e il Bluetooth non parte"), "tre guasti insieme: li dice tutti"));
    await install(check, { speaks: ["I (1) display: PROVA tocco=si radio=si versione=1.4.0 bluetooth=si"] }, async (p) => check(await p.until("Lo schermo è partito e il Bluetooth"), "un programma che del pannello non dice niente: va bene lo stesso"));
    await install(check, { speaks: ["I (1) display: PROVA tocco=no radio=no versione= bluetooth=no"] }, async (p) => check(await p.until("il tocco non risponde e la radio non risponde"), "tocco e radio fermi: lo dice"));
});

group("sempre da capo", async (check) => {
    const table = programs.sets[0].files[1];
    // Come è adesso: il nostro programma vecchio che si ferma a ogni partenza, e la copia di fabbrica già salvata.
    const p = await connected(check, { revision: 302, loops: true }, (f) => scheda.state.flash.set(Uint8Array.from(atob(f.data), (c) => c.charCodeAt(0)), f.address), table);
    check((await p.text()).includes("salta il punto 2 e premi Installa") && !(await p.tab.isDisabled("#installa")), "scheda che riparte da sola con il nostro programma: si collega, e manda dritto a Installa");
    await p.shot("7-riparte-trovato");
    await p.tab.click("#ascolta");
    check(await p.until("si ferma e ci riprova"), "ascoltandola se ne accorge");
    check((await p.text()).includes("abort() was called at PC 0x4008bc71"), "  e dice con quale messaggio si ferma");
    await p.shot("8-riparte-da-capo");
    await p.tab.waitForFunction(() => document.querySelector("#registro").textContent.includes("giro 12"));
    await p.tab.click("#copiaMessaggi");
    const text = await p.tab.evaluate(() => navigator.clipboard.readText()), count = text.match(/ESP-ROM:/g).length;
    check(count <= 5 && text.includes("giro 0") && text.includes("partenze uguali)"), `  i messaggi copiati hanno ${count} partenze: la prima, le ultime e quante ne mancano`);
    await p.tab.click("#installa");
    check(await p.until("Lo schermo è partito e il Bluetooth") && await same(p, programs.sets[0]), "  e si installa bene");
    await p.close();
    const least = "PROVA tocco=no radio=si versione=2.13.1 bluetooth=si pannello=si avvio=minimo causa=strisce: il programma si è fermato, abort() was called at PC 0x4008bc71";
    await install(check, { speaks: ["ESP-ROM:a", "ESP-ROM:a", "ESP-ROM:a", `I (1) minimap: ${least}`] }, async (q) => {
        check(await q.until("non è riuscito a partire del tutto"), "modo minimo: lo dice");
        check((await q.text()).includes("strisce: il programma si è fermato") && (await q.text()).includes("con un avviso sullo schermo"), "  con la causa");
    });
    await install(check, { speaks: ["I (1) minimap: PROVA tocco=si radio=si versione=2.13.1 bluetooth=si pannello=si avvio=completo causa="] }, async (q) => check(await q.until("Lo schermo è partito e il Bluetooth"), "avvio completo: va bene"));
    // La radio che non risponde: lo schermo riparte da solo qualche volta, ed è previsto.
    const again = ["ESP-ROM:a", "E (1) radio: il C6 non risponde", "W (2) minimap: la radio non va: riavvio, tentativo 1"];
    await install(check, { speaks: [...again, ...again, "ESP-ROM:a"] }, async (q) => {
        check(await q.until("La radio non risponde ancora, lo schermo ci riprova."), "la radio che non risponde: dice che sta riprovando");
        const text = await q.text();
        check(!text.includes("si ferma e ci riprova") && text.includes("Se fra due minuti"), "  senza spaventare, e dice che cosa fare dopo");
        await q.shot("9-radio-riprova");
    });
    const fine = "I (1) minimap: PROVA tocco=si radio=si versione=2.13.1 bluetooth=si pannello=si avvio=completo causa=";
    const fell = ["ESP-ROM:a", fine, "W (9) eh_host_xport: TRANSPORT_FAILURE: forcing host reset", "abort() was called at PC 0x40011e99 on core 0"];
    await install(check, { speaks: [...fell, ...fell, "ESP-ROM:a"] }, async (q) => {
        check(await q.until("La radio non risponde ancora, lo schermo ci riprova."), "la radio che cade dopo che andava tutto: non resta scritto che va bene");
    });
    await install(check, { speaks: [...fell, "ESP-ROM:a", fine] }, async (q) => check(await q.until("Lo schermo è partito e il Bluetooth"), "  e se poi va lo dice di nuovo"));
    await install(check, { speaks: [...fell, "ESP-ROM:a", "I (1) minimap: PROVA tocco=si radio=no versione= bluetooth=no pannello=si avvio=completo causa=in funzione: il programma si è fermato, è caduto il collegamento con la radio"] }, async (q) => {
        check(await q.until("Lo schermo è partito, ma la radio non risponde.") && (await q.text()).includes("è caduto il collegamento con la radio"), "  finite le prove dice che manca la radio, e perché");
    });
});

group("appunti", async (check) => {
    const files = programs.sets[0].files, notes = files.find((f) => f.name === "nvs");
    // Due pagine scritte come le scrive ESP-IDF, le altre vuote.
    const written = Buffer.alloc(0x8000, 0xff);
    for (const [at, state] of [[0, 0xfffffffc], [4096, 0xfffffffe]]) {
        written.writeUInt32LE(state, at);
        written.writeUInt32LE(at / 4096, at + 4);
        written[at + 8] = 0xfe;
        written.writeUInt32LE(crc32(written.subarray(at + 4, at + 28), 0xffffffff), at + 28);
        written.fill(0x42, at + 64, at + 512);
    }
    const put = ({ fs, at, b }) => {
        for (const f of fs) scheda.state.flash.set(Uint8Array.from(atob(f.data), (c) => c.charCodeAt(0)), f.address);
        if (b) scheda.state.flash.set(Uint8Array.from(atob(b), (c) => c.charCodeAt(0)), at);
    };
    const now = async (p) => Buffer.from(await p.tab.evaluate(({ at, n }) => Array.from(scheda.state.flash.subarray(at, at + n)), { at: notes.address, n: 0x8000 }));
    const others = { files: files.filter((f) => f !== notes) };
    const old = { fs: files.slice(0, 5), at: notes.address, b: written.toString("base64") };
    const p = await connected(check, {}, put, old);
    check((await p.text()).includes("Il telefono abbinato e il verso dell'immagine restano"), "c'è già il nostro programma: prima di installare dice che cosa resta");
    await p.shot("10-appunti");
    await p.tab.click("#installa");
    check(await p.until("Lo schermo è partito") && (await now(p)).equals(written) && await same(p, others), "  gli appunti restano identici, il resto è nuovo");
    check((await p.text()).includes("Se lo schermo aspetta il telefono già abbinato"), "  e dice come vedere la prova dello schermo");
    await p.shot("11-appunti-tenuti");
    await p.tab.click("#collega");
    await p.until("Schermo trovato");
    await p.tab.check("#daCapo");
    await p.tab.click("#installa");
    check(await p.until("Lo schermo è partito") && await same(p, programs.sets[0]) && !(await p.text()).includes("già abbinato"), "ricomincia da zero: gli appunti si svuotano");
    check(!(await p.tab.isChecked("#daCapo")), "  e la volta dopo non è più scelto");
    await p.close();
    const r = await connected(check, { unplugAt: "write" }, put, old);
    await r.tab.click("#installa");
    check(await r.until("cavo si è staccato", 20000) && (await now(r)).equals(written), "cavo staccato mentre installa: gli appunti ci sono ancora");
    await r.close();
    const broken = Buffer.from(written);
    broken[4096 + 5] ^= 1;
    for (const [what, b] of [["la prima installazione si era fermata prima degli appunti: lì c'è ancora roba di fabbrica", null], ["appunti rovinati", broken]]) {
        const q = await connected(check, {}, put, b === null ? { fs: files.slice(0, 2) } : { ...old, b: b.toString("base64") });
        check(!(await q.text()).includes("restano"), `${what}: non promette niente`);
        await q.tab.click("#installa");
        check(await q.until("Lo schermo è partito") && await same(q, programs.sets[0]), "  e li svuota");
        await q.close();
    }
});

group("velocità", async (check) => {
    const speeds = async (p) => (await p.state()).bauds.filter((b, i, all) => b !== 115200 || i === all.length - 1).join(" ");
    await install(check, { noisyAbove: 500000 }, async (p) => {
        check(await p.until("Lo schermo è partito", 120000) && await same(p, programs.sets[0]), "scrittura disturbata a 921600: installa lo stesso");
        const s = await p.state();
        check(s.bauds.includes(460800) && s.bauds.lastIndexOf(921600) < s.bauds.indexOf(460800), `  scende a 460800 e ci resta (${s.bauds.join(" ")})`);
        check(s.bauds.filter((b) => b === 921600).length === 3, "  al terzo errore");
    });
    await install(check, { noisyAbove: 200000 }, async (p) => {
        check(await p.until("Lo schermo è partito", 120000) && await same(p, programs.sets[0]), "disturbata anche a 460800: installa a 115200");
        const s = await p.state();
        check(s.bauds.includes(460800) && s.bauds.at(-1) === 115200, `  (${await speeds(p)})`);
    });
    await install(check, { noisyAbove: 0 }, async (p) => {
        check(await p.until("scrittura si è interrotta", 120000), "disturbata sempre: si arrende e lo dice");
        check((await p.text()).includes("CH343SER") && (await p.text()).includes("poi Ho già la copia"), "  e dice il driver e i tasti da premere");
    });
    const d = await open(check, { deafAbove: 500000 });
    await d.tab.click("#collega");
    check(await d.until("Schermo trovato") && (await d.state()).bauds.at(-1) === 460800, "non risponde alla velocità alta: si collega più piano");
    await d.close();
    const r = await connected(check, { noisyAbove: 500000 });
    const before = await sum(r), down = r.tab.waitForEvent("download", { timeout: 600000 });
    await r.tab.click("#copia");
    await (await down).saveAs(join(folder, "piano.bin"));
    const minutes = (await r.tab.evaluate(() => lette)).find((t) => t.includes("Vado più piano")) ?? "";
    check(minutes !== "", "lettura disturbata: scende, e lo scrive accanto ai minuti");
    check(Number(minutes.match(/circa (\d+) minuti/)?.[1]) >= 12, `  con i minuti della velocità nuova: «${minutes}»`);
    check(sumOf(join(folder, "piano.bin")) === before, "  e la copia è giusta");
    await r.close();
    const z = await connected(check, { noisyAbove: 0 });
    await z.tab.click("#copia");
    check(await z.until("lettura della memoria si è interrotta", 120000) && (await z.text()).includes("CH343SER"), "lettura disturbata sempre: lo dice, con il driver");
    await z.close();
});

group("file da rimettere", async (check) => {
    const p = await connected(check, { dropReads: 2 });
    const whole = await factoryFile(p, "fabbrica.bin");
    const { path } = await save(p, "persi.bin");
    check(readFileSync(path).equals(readFileSync(whole)), "byte persi mentre copia: rilegge quel pezzo e la copia è giusta");
    const official = join(folder, "ufficiale.bin"), short = join(folder, "corta.bin"), wrong = join(folder, "sbagliata.bin"), mine = join(folder, "nostra.bin"), other = join(folder, "altro-chip.bin");
    copyFileSync(whole, short);
    truncateSync(short, 1000000);
    copyFileSync(whole, official);
    truncateSync(official, 16 * 1024 * 1024);
    const b = readFileSync(whole);
    const put = (path, change, size = b.length) => { const c = Buffer.from(b); change(c); writeFileSync(path, c.subarray(0, size)); };
    put(wrong, (c) => { c[0x2000] = 0; });
    put(mine, (c) => { for (const f of programs.sets[0].files) Buffer.from(f.data, "base64").copy(c, f.address); });
    put(other, (c) => { c.writeUInt16LE(100, 0x200f); c.writeUInt16LE(199, 0x2011); }, 16 * 1024 * 1024);
    for (const [f, title, what] of [[short, "non è una copia", "file troppo corto: non lo rimette"], [wrong, "non è una copia", "file che non comincia bene: non lo rimette"],
        [mine, "contiene il nostro programma", "copia falsa, con dentro il nostro programma: non la rimette"], [other, "un altro chip", "immagine ufficiale per i chip prima della 3.0: non la mette su un 3.1"]]) {
        await p.tab.waitForFunction(() => !document.querySelector("#rimetti").disabled);
        await p.tab.evaluate(() => (document.querySelector("#titolo").textContent = ""));
        await p.tab.setInputFiles("#file", f);
        check(await p.until(title), what);
    }
    check((await p.state()).writes.length === 0, "  e non scrive niente");
    // Con il nostro programma già dentro, come succederà davvero.
    await p.tab.evaluate((fs) => { for (const f of fs) scheda.state.flash.set(Uint8Array.from(atob(f.data), (c) => c.charCodeAt(0)), f.address); scheda.state.flash.fill(0x55, 0x1800000, 0x1900000); }, programs.sets[0].files);
    await p.tab.setInputFiles("#file", official);
    check(await p.until("Rimesso, ed è uguale", 300000), "immagine ufficiale da 16 MB: la rimette");
    const half = readFileSync(official), after = readFileSync(await factoryFile(p, "dopo.bin"));
    check(after.subarray(0, half.length).equals(half) && after.subarray(half.length).every((x) => x === 0xff), "  uguale nei primi 16 MB, e il resto è vuoto");
    await p.close();
});

const wanted = process.argv[3];
const todo = groups.filter((g) => !wanted || g.name.includes(wanted));
await Promise.all([0, 1].map(async () => {
    for (let g; (g = todo.shift()) !== undefined;) {
        const lines = [`\n${g.name}`], from = Date.now();
        const check = (ok, what) => {
            lines.push(`${ok ? "ok  " : "MALE"} ${what}`);
            if (!ok) bad++;
        };
        await g.run(check).catch((e) => check(false, `interrotto: ${e.message}`));
        console.log(`${lines.join("\n")}\n     ${((Date.now() - from) / 1000).toFixed(0)} s`);
    }
}));
await browser.close();
console.log(bad === 0 ? "\nTUTTO BENE" : `\n${bad} PROVE ANDATE MALE`);
process.exit(bad === 0 ? 0 : 1);
