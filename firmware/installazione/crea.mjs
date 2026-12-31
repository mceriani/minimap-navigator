/**
 * Mette insieme la pagina: un file solo, con dentro la libreria e i programmi.
 *   node crea.mjs CARTELLA_V3 CARTELLA_V1 CARTELLA_C6 [uscita.html]
 *   node crea.mjs --da PAGINA.html [uscita.html]
 * Il secondo modo rifà solo la pagina: i programmi sono quelli, byte per byte, di una pagina già fatta.
 * Con DISEGNO=foto.jpg la foto di dove si attacca il cavo finisce nel punto 1. Non sta nel repository: è di chi ha lo schermo.
 * Le cartelle sono quelle di "idf.py build" per il chip 3.x, per quello prima della 3.0, e della radio.
 */
import { build } from "esbuild";
import { mkdirSync, readFileSync, statSync, writeFileSync } from "node:fs";
import { createHash } from "node:crypto";
import { dirname, join } from "node:path";
import { fileURLToPath } from "node:url";

const here = dirname(fileURLToPath(import.meta.url));
const args = process.argv.slice(2);
const old = args[0] === "--da" ? readFileSync(args[1], "utf8").match(/<script id="programmi" type="application\/json">(.*?)<\/script>/s)[1] : null;
const [v3, v1, c6] = args;
const out = args[old === null ? 3 : 2] ?? join(here, "creata/installa-schermo.html");
if (old === null && c6 === undefined) throw new Error("servono le tre cartelle: v3 v1 c6");

const partitions = new Map(
    readFileSync(join(here, "../partitions.csv"), "utf8").split("\n").filter((l) => l.trim() && !l.startsWith("#")).map((l) => {
        const [name, , , at, size] = l.split(",").map((x) => x.trim());
        return [name, { at: Number(at), size: Number(size) }];
    }),
);
const place = (name, data) => {
    const p = partitions.get(name);
    if (data.length > p.size) throw new Error(`${name} non ci sta: ${data.length} byte in ${p.size}`);
    return { name, address: p.at, data };
};
const empty = (name) => place(name, Buffer.alloc(partitions.get(name).size, 0xff));
const image = (path, chip) => {
    const b = readFileSync(path);
    if (b[0] !== 0xe9 || b.readUInt16LE(12) !== chip) throw new Error(`${path} non è un programma per il chip ${chip}`);
    return b;
};

const version = old === null ? readFileSync(join(here, "../versione.txt"), "utf8").trim() : JSON.parse(old).version;
const radio = old === null ? image(join(c6, "minimap-radio.bin"), 13) : null;
const sets = old !== null ? JSON.parse(old).sets.map((s) => ({ ...s, files: s.files.map((f) => ({ ...f, data: Buffer.from(f.data, "base64") })) })) : [["chip 3.x", v3], ["chip prima della 3.0", v1]].map(([name, dir]) => {
    const boot = image(join(dir, "bootloader/bootloader.bin"), 18);
    const app = image(join(dir, "minimap-display.bin"), 18);
    // Le revisioni ammesse stanno scritte nel programma: le stesse che controlla il chip quando parte.
    const min = boot.readUInt16LE(15), max = boot.readUInt16LE(17);
    if (app.readUInt16LE(15) !== min || app.readUInt16LE(17) !== max) throw new Error(`${dir}: programma e avvio sono per chip diversi`);
    const inside = app.subarray(32 + 16, 32 + 16 + 32).toString("latin1").replace(/\0.*/s, "");
    if (inside !== version) throw new Error(`${dir}: dentro c'è la versione ${inside}, non ${version}`);
    return {
        name, min, max,
        files: [
            { name: "avvio", address: 0x2000, data: boot },
            { name: "tabella", address: 0xf000, data: readFileSync(join(dir, "partition_table/partition-table.bin")) },
            // Vuoti: lì ci sono gli appunti del programma di fabbrica, che per il nostro non vogliono dire niente.
            empty("nvs"), empty("otadata"), empty("phy_init"),
            place("ota_0", app),
            place("radio", radio),
        ],
    };
});
if (sets[0].min <= sets[1].max) throw new Error("i due programmi vanno sullo stesso chip");

const script = await build({ entryPoints: [join(here, "pagina.js")], bundle: true, format: "esm", minify: true, write: false, target: "chrome110", legalComments: "inline", logLevel: "error" });
const safe = (s) => s.replace(/<\/script/gi, "<\\/script").replace(/<!--/g, "<\\!--");
const data = old ?? JSON.stringify({ version, sets: sets.map((s) => ({ ...s, files: s.files.map((f) => ({ ...f, data: f.data.toString("base64") })) })) });
const picture = process.env.DISEGNO;
const page = readFileSync(join(here, "pagina.html"), "utf8")
    .replace("<!-- DISEGNO -->\n", () => (picture ? `<img alt="Il retro dello schermo: il cavo va nella presa a destra, USB TO UART. Non in quella di fianco e non in quella grande." src="data:image/${picture.endsWith(".png") ? "png" : "jpeg"};base64,${readFileSync(picture).toString("base64")}">\n` : ""))
    .replace("<!-- PROGRAMMI -->", () => `<script id="programmi" type="application/json">${data}</script>`)
    .replace("/* PAGINA */", () => safe(script.outputFiles[0].text));
mkdirSync(dirname(out), { recursive: true });
writeFileSync(out, page);
// Di riserva, per esptool dal terminale: gli stessi byte in un file solo per chip, da scrivere a 0x2000.
for (const s of sets) {
    const last = s.files.at(-1), whole = Buffer.alloc(last.address + last.data.length - 0x2000, 0xff);
    for (const f of s.files) f.data.copy(whole, f.address - 0x2000);
    writeFileSync(join(dirname(out), `riserva-chip-da-${s.min}-a-${s.max}.bin`), whole);
}
for (const s of sets) {
    console.log(`${s.name}: revisioni ${s.min}-${s.max}`);
    for (const f of s.files) console.log(`  0x${f.address.toString(16).padStart(6, "0")} ${String(f.data.length).padStart(8)} ${createHash("md5").update(f.data).digest("hex")} ${f.name}`);
}
console.log(`${out}, ${(statSync(out).size / 1e6).toFixed(1)} MB, sha256 ${createHash("sha256").update(page).digest("hex")}`);
