/**
 * Una scheda finta al posto della porta seriale del browser: risponde come il programma di avvio dell'ESP32-P4 e come quello che esptool-js ci carica sopra.
 * Serve a provare la pagina intera, guasti compresi. NON prova la scheda vera: dice solo che la pagina fa le cose giuste nell'ordine giusto.
 */
import { Inflate } from "pako";
import { md5 } from "../scheda.js";

const MEGA = 1024 * 1024;
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));
const le = (...words) => new Uint8Array(Uint32Array.from(words).buffer);
const join = (...parts) => {
    const all = new Uint8Array(parts.reduce((n, p) => n + p.length, 0));
    let at = 0;
    for (const p of parts) all.set(p, at), (at += p.length);
    return all;
};

/** [o]: {revision, chipId, flashCode, vid, dead, tornWrite, dropReads, unplugAt, speaks, noisyAbove, deafAbove}: sopra [noisyAbove] baud si perdono dati, sopra [deafAbove] non risponde;
 * [loops]: il programma sulla scheda si ferma e riparte da capo per sempre, anche mentre ci si collega. */
export function board(o = {}) {
    const flash = new Uint8Array(32 * MEGA);
    // La memoria di fabbrica: un programma di avvio per la revisione di questo chip, il resto numeri qualunque.
    for (let i = 0, x = 7; i < flash.length; i++) flash[i] = (x = (x * 1103515245 + 12345) & 0x7fffffff) >> 16;
    const major = Math.floor((o.revision ?? 301) / 100), minor = (o.revision ?? 301) % 100;
    // Un'intestazione di 24 byte, un pezzo di 64, e il byte di controllo in fondo al blocco da 16.
    flash.set([0xe9, 1, 2, 0x5f], 0x2000);
    flash.set([0, 0, 0xf0, 0x4f, 64, 0, 0, 0], 0x2018);
    flash[0x206f] = flash.subarray(0x2020, 0x2060).reduce((a, b) => a ^ b, 0xef);
    flash.set([18, 0, 0, (major * 100) & 255, (major * 100) >> 8, (major * 100 + 99) & 255, (major * 100 + 99) >> 8], 0x200c);

    const events = new EventTarget();
    const state = { flash, opens: 0, writes: [], resets: [], reads: 0, efuse: 0, bauds: [], baud: 0 };
    const regs = new Map([[0x5012d044, 0x11223344], [0x5012d048, 0x5566], [0x5012d04c, minor | ((major & 3) << 4) | ((major >> 2) << 23)]]);
    let mode = "off", stub = false, inbound = [], out = null, open = false, dtr = false, rts = false, defl = null, reading = null, talk = 0;

    const noisy = () => o.noisyAbove !== undefined && state.baud > o.noisyAbove;
    const send = (b) => open && out.enqueue(b);
    const packet = (b) => {
        const r = [0xc0];
        for (const x of b) x === 0xc0 ? r.push(0xdb, 0xdc) : x === 0xdb ? r.push(0xdb, 0xdd) : r.push(x);
        r.push(0xc0);
        send(Uint8Array.from(r));
    };
    const answer = (op, val = 0, data = new Uint8Array(0), status = 0) => {
        const body = join(data, stub ? Uint8Array.of(status, 0) : Uint8Array.of(status, 0, 0, 0));
        packet(join(Uint8Array.of(1, op, body.length & 255, body.length >> 8), le(val), body));
    };

    async function speak(run) {
        const words = new TextEncoder();
        const lines = o.speaks ?? ["ESP-ROM:esp32p4", "\u001b[0;32mI (300) display: avvio\u001b[0m", "I (4100) display: PROVA tocco=si radio=si versione=2.13.1 bluetooth=si pannello=si causa="];
        for (let k = 0; o.loops && !state.writes.length; k++) {
            for (const l of ["ESP-ROM:esp32p4-eco5-20250430", "rst:0xc (SW_CPU_RESET),boot:0x30f (SPI_FAST_FLASH_BOOT)", "I (499) minimap: versione 0.1.0, chip 302", "", "abort() was called at PC 0x4008bc71 on core 0", `giro ${k}`, "Rebooting..."]) {
                await sleep(5);
                if (run !== talk || mode !== "app") return;
                send(words.encode(l + "\r\n"));
            }
        }
        for (const l of lines) {
            await sleep(60);
            if (run !== talk || mode !== "app") return;
            send(words.encode(l + "\r\n"));
        }
    }

    function reset() {
        stub = false;
        defl = null;
        reading = null;
        inbound = [];
        talk++;
        mode = dtr && !rts ? "rom" : "app";
        state.resets.push(mode);
        if (mode === "app") speak(talk);
        else send(new TextEncoder().encode("ESP-ROM:esp32p4\r\nboot:0x307 (DOWNLOAD(USB/UART0/SPI))\r\nwaiting for download\r\n"));
    }

    function nextBlock() {
        const r = reading;
        while (r.sent < r.size && r.sent - r.acked < r.block * r.flight) {
            const n = Math.min(r.block, r.size - r.sent), b = flash.slice(r.at + r.sent, r.at + r.sent + n);
            r.sent += n;
            if ((o.dropReads > 0 || noisy()) && r.sent > 5 * r.block) {
                o.dropReads--;
                packet(b.subarray(0, 1000));
            } else packet(b);
        }
        if (r.acked === r.size) {
            packet(md5(flash.subarray(r.at, r.at + r.size)));
            reading = null;
        }
    }

    function handle(p) {
        if (o.dead || mode !== "rom" || state.baud > (o.deafAbove ?? Infinity)) return;
        if (reading !== null) {
            reading.acked = new DataView(p.buffer).getUint32(0, true);
            state.reads++;
            if (o.unplugAt === "read" && state.reads > 200) return unplug();
            return nextBlock();
        }
        const op = p[1], v = new DataView(p.buffer, 8), w = (k) => v.getUint32(k * 4, true);
        switch (op) {
            case 0x08: for (let i = 0; i < 8; i++) answer(op, stub ? 0 : 0x20120707); return;
            case 0x14: return answer(op, 0, join(le(0), new Uint8Array(8), le(o.chipId ?? 18), le(0)));
            case 0x0a: return answer(op, regs.get(w(0)) ?? 0);
            case 0x09:
                if (w(0) >= 0x5012d000 && w(0) < 0x5012e000) state.efuse++;
                if (w(0) === 0x5008d000) {
                    if ((regs.get(0x5008d020) & 0xff) === 0x9f) regs.set(0x5008d058, 0x40c8 | ((o.flashCode ?? 0x19) << 16));
                } else regs.set(w(0), w(1));
                return answer(op);
            case 0x06: answer(op); stub = true; return packet(new TextEncoder().encode("OHAI"));
            case 0x13: { const d = md5(flash.subarray(w(0), w(0) + w(1))); return answer(op, 0, stub ? d : new TextEncoder().encode(Array.from(d, (x) => x.toString(16).padStart(2, "0")).join(""))); }
            case 0xd2: answer(op); reading = { at: w(0), size: w(1), block: w(2), flight: w(3), sent: 0, acked: 0 }; return nextBlock();
            case 0x10: {
                const d = (defl = { at: w(3), size: w(0), inflate: new Inflate() });
                state.writes.push([d.at, d.size]);
                // Si cancella a settori interi, come la memoria vera.
                flash.fill(0xff, d.at & ~4095, (d.at + d.size + 4095) & ~4095);
                d.inflate.onData = (b) => { flash.set(b, d.at); d.at += b.length; };
                return answer(op);
            }
            case 0x11: {
                const data = p.subarray(24, 24 + w(0));
                if (noisy() || data.reduce((a, b) => a ^ b, 0xef) !== p[4]) return answer(op, 0, undefined, 1);
                defl.inflate.push(data);
                if (o.unplugAt === "write" && defl.at > 0x40000) return unplug();
                return answer(op);
            }
            case 0x12:
                if (o.tornWrite > 0 && defl.at > 0x40000) { o.tornWrite--; flash[0x30000] ^= 1; }
                return answer(op);
            case 0x05: case 0x07: case 0x0d: case 0x0f: case 0x0b: return answer(op);
            default: return answer(op, 0, Uint8Array.of(), 1);
        }
    }

    function unplug() {
        mode = "off";
        state.unplugged = true;
        try { out.error(new DOMException("The device has been lost.", "NetworkError")); } catch {}
        open = false;
        const e = new Event("disconnect", { bubbles: true });
        port.dispatchEvent(e);
        const f = new Event("disconnect");
        Object.defineProperty(f, "target", { value: port });
        events.dispatchEvent(f);
    }

    const port = Object.assign(new EventTarget(), {
        readable: null, writable: null,
        getInfo: () => ({ usbVendorId: o.vid ?? 0x1a86, usbProductId: 0x55d3 }),
        async open({ baudRate }) {
            if (o.busy) throw new DOMException("Failed to open serial port.", "NetworkError");
            if (state.unplugged) throw new DOMException("Failed to open serial port.", "NetworkError");
            if (open) throw new DOMException("The port is already open.", "InvalidStateError");
            open = true;
            state.opens++;
            state.baud = baudRate;
            if (state.bauds.at(-1) !== baudRate) state.bauds.push(baudRate);
            const fresh = () => (port.readable = new ReadableStream({ start: (c) => { out = c; }, cancel: () => { if (open) fresh(); } }));
            fresh();
            let packetNow = null, esc = false;
            // Una scheda che riparte da sola parla già prima che qualcuno prema RESET.
            if (o.loops && mode === "off") (mode = "app"), speak(++talk);
            port.writable = new WritableStream({
                async write(b) {
                    for (const x of b) {
                        if (x === 0xc0) {
                            if (packetNow !== null && packetNow.length > 0) { inbound = packetNow; packetNow = null; handle(Uint8Array.from(inbound)); } else packetNow = [];
                        } else if (packetNow !== null) {
                            if (esc) { packetNow.push(x === 0xdc ? 0xc0 : 0xdb); esc = false; } else if (x === 0xdb) esc = true; else packetNow.push(x);
                        }
                    }
                },
            });
        },
        async close() {
            if (!open) throw new DOMException("The port is already closed.", "InvalidStateError");
            if (port.readable?.locked) throw new TypeError("Cannot cancel a locked stream");
            open = false;
            port.readable = port.writable = null;
        },
        async setSignals(s) {
            const was = rts && !dtr;
            if (s.dataTerminalReady !== undefined) dtr = s.dataTerminalReady;
            if (s.requestToSend !== undefined) rts = s.requestToSend;
            // Il circuito della scheda: RESET premuto solo con RTS alto e DTR basso.
            if (was && !(rts && !dtr)) reset();
        },
    });
    return { port, state, events, unplug, unplugAt: (when) => (o.unplugAt = when) };
}

window.finta = (o) => {
    const b = board(o);
    window.scheda = b;
    const serial = b.events;
    serial.requestPort = async (r) => {
        window.filtri = r.filters;
        if (o.none) throw new DOMException("No port selected by the user.", "NotFoundError");
        return b.port;
    };
    Object.defineProperty(navigator, "serial", { value: serial, configurable: true });
};
