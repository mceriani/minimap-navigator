/** I messaggi dello schermo: riconoscere quando riparte sempre da capo, e tenere corto quello che si copia. */

/** La prima riga che scrive il chip ogni volta che riparte. */
const START = /ESP-ROM:/;
export const starts = (line) => START.test(line);

/** Una riga senza le cose che cambiano ogni volta: l'ora, i millisecondi dall'accensione. */
const plain = (line) => line.replace(/^\d\d:\d\d:\d\d /, "").replace(/^([EWI]) \(\d+\)/, "$1");
/** Le righe che dicono perché una partenza è finita. */
const reasons = (lines) => lines.map(plain).filter((l) => /abort\(\)|Guru|assert|panic|^E |^rst:/.test(l) && !/partenza finita male|troppe partenze/.test(l)).join("\n");
/** L'ultima cosa detta prima di fermarsi, da far leggere a chi guarda. Vuota se non ha detto niente. */
export const reason = (lines) => plain(lines.findLast((l) => /abort\(\)|Guru|assert/.test(l)) ?? lines.findLast((l) => /^E /.test(plain(l))) ?? "").replace(/^E /, "");

/** Quella partenza è finita per colpa della radio: di queste lo schermo ne fa qualcuna da solo, poi va avanti senza. */
export const radioTrouble = (lines) => lines.some((l) => /la radio non va: riavvio|TRANSPORT_FAILURE|è caduto il collegamento con la radio/.test(l));

/**
 * Se ci sono tante partenze di fila tiene la prima, le ultime due e quelle finite in un modo nuovo: le altre dicono sempre le stesse cose. Al loro posto una riga dice
 * quante erano.
 */
export function shorten(lines) {
    const at = lines.flatMap((l, i) => (starts(l) ? [i] : []));
    if (at.length <= 3) return lines;
    const runs = at.map((from, k) => lines.slice(from, at[k + 1] ?? lines.length));
    const out = lines.slice(0, at[0]), seen = new Set();
    let left = 0;
    runs.forEach((run, k) => {
        const why = reasons(run), again = seen.has(why);
        seen.add(why);
        if (k > 0 && k < runs.length - 2 && again) return left++;
        if (left > 0) out.push(`(qui ho tolto ${left === 1 ? "un'altra partenza uguale" : `altre ${left} partenze uguali`})`);
        left = 0;
        out.push(...run);
    });
    return out;
}
