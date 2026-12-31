/**
 * Prova la pagina vera, creata/installa-schermo.html, aperta da file dentro Chromium con la scheda finta.
 *   CHROME=/percorso/chrome node prove/prove.mjs [cartella per le schermate]
 */
import { build } from "esbuild";
import { chromium } from "playwright-core";
import { mkdtempSync, readFileSync, statSync, writeFileSync, truncateSync, copyFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { dirname, join } from "node:path";
import { fileURLToPath, pathToFileURL } from "node:url";

const here = dirname(fileURLToPath(import.meta.url));
const page = join(here, "../creata/installa-schermo.html");
const shots = process.argv[2];
const fake = (await build({ entryPoints: [join(here, "finta.js")], bundle: true, format: "iife", write: false, logLevel: "error" })).outputFiles[0].text;
const programs = JSON.parse(readFileSync(page, "utf8").match(/<script id="programmi" type="application\/json">(.*?)<\/script>/s)[1]);
const browser = await chromium.launch({ executablePath: process.env.CHROME });
let bad = 0;
const check = (ok, what) => {
    console.log(`${ok ? "ok  " : "MALE"} ${what}`);
    if (!ok) bad++;
};

/** Apre la pagina con una scheda finta fatta come dice [o]. */
async function open(o) {
    const context = await browser.newContext({ acceptDownloads: true, viewport: { width: 900, height: 1100 } });
    await context.grantPermissions(["clipboard-read", "clipboard-write"]).catch(() => {});
    const tab = await context.newPage();
    tab.on("pageerror", (e) => check(false, `errore nella pagina: ${e}`));
    if (o !== null) await tab.addInitScript(`${fake}; finta(${JSON.stringify(o)});`);
    await tab.goto(pathToFileURL(page).href);
    return {
        tab,
        title: () => tab.textContent("#titolo"),
        until: (text, ms = 60000) => tab.waitForFunction((t) => document.querySelector("#titolo").textContent.includes(t), text, { timeout: ms }).then(() => true, async () => (console.log("     invece:", await tab.textContent("#titolo"), await tab.textContent("#spiega")), false)),
        state: () => tab.evaluate(() => ({ writes: scheda.state.writes, resets: scheda.state.resets, efuse: scheda.state.efuse })),
        shot: async (name) => shots && tab.screenshot({ path: join(shots, `${name}.png`), fullPage: true }),
        close: () => context.close(),
    };
}
const same = (p, set) => p.tab.evaluate((files) => files.every((f) => { const b = atob(f.data); for (let i = 0; i < b.length; i++) if (scheda.state.flash[f.address + i] !== b.charCodeAt(i)) return false; return true; }), set.files);

{
    const p = await open(null);
    check(await p.tab.evaluate(() => isSecureContext && "serial" in navigator && typeof navigator.serial.requestPort === "function"), "aperta da file, il browser vero ha la porta seriale");
    await p.shot("0-aperta");
    await p.close();
}
let copy;
{
    const p = await open({ revision: 301 });
    check(await p.tab.isDisabled("#copia") && await p.tab.isDisabled("#installa"), "prima di collegarsi non si può fare altro");
    await p.tab.click("#collega");
    check(await p.until("Schermo trovato"), "scheda 3.1 riconosciuta");
    check(await p.tab.isDisabled("#installa"), "non si installa senza la copia, se non lo si dice");
    check((await p.state()).writes.length === 0, "collegarsi non scrive niente");
    await p.shot("1-trovato");
    const before = await p.tab.evaluate(() => Array.from(new Uint32Array(scheda.state.flash.buffer)).reduce((a, b) => (a * 31 + b) >>> 0, 0));
    const from = Date.now(), down = p.tab.waitForEvent("download", { timeout: 300000 });
    await p.tab.click("#copia");
    await p.tab.waitForTimeout(1500);
    await p.shot("2-copia");
    const d = await down;
    copy = join(mkdtempSync(join(tmpdir(), "copia-")), "copia.bin");
    await d.saveAs(copy);
    check(statSync(copy).size === 32 * 1024 * 1024 && new Uint32Array(new Uint8Array(readFileSync(copy)).buffer).reduce((a, b) => (a * 31 + b) >>> 0, 0) === before, `copia uguale alla memoria, ${d.suggestedFilename()}, ${((Date.now() - from) / 1000).toFixed(0)} s di solo calcolo`);
    check(await p.until("Copia finita") && (await p.state()).writes.length === 0, "la copia non scrive niente");
    await p.tab.click("#installa");
    check(await p.until("Lo schermo è partito e il Bluetooth"), "installa, riavvia e legge che va");
    await p.shot("3-installato");
    check(await same(p, programs.sets[0]), "in memoria c'è il programma per il chip 3.x");
    const s = await p.state();
    check(s.resets.at(-1) === "app", "alla fine lo schermo è acceso, non fermo in attesa");
    check(s.efuse === 0, "nessuna scrittura negli eFuse");
    await p.tab.click("#copiaMessaggi");
    const text = await p.tab.evaluate(() => navigator.clipboard.readText());
    check(text.includes("PROVA tocco=si") && text.includes("controllo ota_0: uguale") && !text.includes("\u001b"), "il tasto copia tutti i messaggi, senza codici di colore");
    // E torna indietro.
    await p.tab.setInputFiles("#file", copy);
    check(await p.until("Rimesso, ed è uguale", 200000), "rimette il programma di fabbrica");
    check(before === await p.tab.evaluate(() => Array.from(new Uint32Array(scheda.state.flash.buffer)).reduce((a, b) => (a * 31 + b) >>> 0, 0)), "la memoria è tornata identica");
    await p.close();
}
async function install(o, then) {
    const p = await open(o);
    await p.tab.click("#collega");
    await p.until("Schermo trovato");
    await p.tab.click("#salta");
    await p.tab.click("#installa");
    await then(p);
    await p.close();
}
await install({ revision: 103 }, async (p) => {
    check(await p.until("Lo schermo è partito"), "scheda 1.3: installa");
    check(await same(p, programs.sets[1]), "in memoria c'è il programma per il chip prima della 3.0");
});
const refuse = async (o, title, what) => {
    const p = await open(o);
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
await install({ tornWrite: 1 }, async (p) => check(await p.until("Lo schermo è partito") && await same(p, programs.sets[0]), "un byte scritto male: lo riscrive da solo"));
await install({ tornWrite: 3 }, async (p) => {
    check(await p.until("scrittura si è interrotta"), "un byte scritto male tre volte: lo dice, e non dice che è andata bene");
    await p.tab.click("#collega");
    await p.until("Schermo trovato");
    await p.tab.click("#installa");
    check(await p.until("Lo schermo è partito") && await same(p, programs.sets[0]), "  e installando di nuovo lo corregge");
});
await install({ unplugAt: "write" }, async (p) => {
    check(await p.until("cavo si è staccato", 8000), "cavo staccato mentre scrive: lo dice subito");
    check(await p.tab.isDisabled("#installa") && !(await p.tab.isDisabled("#collega")), "  e si può ricominciare");
});
{
    const p = await open({ unplugAt: "read" });
    await p.tab.click("#collega");
    await p.until("Schermo trovato");
    await p.tab.click("#copia");
    check(await p.until("cavo si è staccato", 8000), "cavo staccato mentre copia: lo dice subito");
    await p.close();
    const q = await open({ dropReads: 2 });
    await q.tab.click("#collega");
    await q.until("Schermo trovato");
    const down = q.tab.waitForEvent("download", { timeout: 300000 });
    await q.tab.click("#copia");
    await (await down).saveAs(copy + "2");
    check(readFileSync(copy + "2").equals(readFileSync(copy)), "byte persi mentre copia: rilegge quel pezzo e la copia è giusta");
    // Copie che non si possono rimettere.
    const short = copy + "3", wrong = copy + "4";
    copyFileSync(copy, short);
    truncateSync(short, 1000000);
    const b = readFileSync(copy);
    b[0x2000] = 0;
    writeFileSync(wrong, b);
    for (const f of [short, wrong]) {
        await q.tab.setInputFiles("#file", f);
        check(await q.until("non è una copia"), "file sbagliato: non lo rimette");
    }
    check((await q.state()).writes.length === 0, "  e non scrive niente");
    await q.close();
}
await install({ speaks: ["I (1) display: PROVA tocco=si radio=si versione=1.4.0 bluetooth=no"] }, async (p) => {
    check(await p.until("il Bluetooth non parte"), "Bluetooth fermo: lo dice");
    await p.shot("4-bluetooth-fermo");
});
await install({ speaks: ["I (1) display: PROVA tocco=no radio=no versione= bluetooth=no"] }, async (p) => check(await p.until("il tocco non risponde e la radio non risponde"), "tocco e radio fermi: lo dice"));
await browser.close();
console.log(bad === 0 ? "TUTTO BENE" : `${bad} PROVE ANDATE MALE`);
process.exit(bad === 0 ? 0 : 1);
