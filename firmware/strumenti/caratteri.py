"""Mette i caratteri nel firmware come contorni, e le loro larghezze nell'app, che compone le scritte e deve misurarle allo stesso modo.

    python3 strumenti/caratteri.py normale.ttf medio.ttf grassetto.ttf

Servono i file di Roboto 3 (SIL Open Font License, vedi components/minimap/licenze) e fonttools. Scrive components/minimap/src/font_data.cpp e
app/src/main/java/it/minimapnav/DisplayFont.kt.
"""
import pathlib
import sys

from fontTools.pens.recordingPen import DecomposingRecordingPen
from fontTools.ttLib import TTFont

HERE = pathlib.Path(__file__).resolve().parent.parent
# Lettere latine con gli accenti, e i segni che l'app scrive.
WANTED = set(range(0x20, 0x7F)) | set(range(0xA1, 0x180)) | {0x2013, 0x2014, 0x2018, 0x2019, 0x201C, 0x201D, 0x2022, 0x2026, 0x20AC, 0x2212}
UNITS = 2048


def outline(glyphs, name):
    """I contorni in curve di secondo grado: ogni punto (x, y, sta sulla linea). La y va in giù, come sullo schermo."""
    pen = DecomposingRecordingPen(glyphs)
    glyphs[name].draw(pen)
    out = []
    for op, args in pen.value:
        if op == "moveTo":
            out.append([(*args[0], 1)])
        elif op == "lineTo":
            out[-1].append((*args[0], 1))
        elif op == "qCurveTo":
            if args[-1] is None:
                out.append([(*p, 0) for p in args[:-1]])
            else:
                out[-1] += [(*p, 0) for p in args[:-1]] + [(*args[-1], 1)]
        elif op == "closePath":
            if len(out[-1]) > 1 and out[-1][0] == out[-1][-1]:
                out[-1].pop()
    return [[(round(x), -round(y), on) for x, y, on in c] for c in out]


def main(paths):
    data, tables, widths = [], [], []
    for path in paths:
        font = TTFont(path)
        assert font["head"].unitsPerEm == UNITS
        cmap, glyphs = font.getBestCmap(), font.getGlyphSet()
        rows = []
        for code in sorted(WANTED & set(cmap)):
            contours = outline(glyphs, cmap[code])
            rows.append((code, glyphs[cmap[code]].width, len(data)))
            data.append(len(contours))
            for c in contours:
                data.append(len(c))
                # Il bit più basso della x dice se il punto sta sulla linea.
                for x, y, on in c:
                    data += [x * 2 + on, y]
        tables.append(rows)
        widths.append(rows)
    cpp = ["// Scritto da strumenti/caratteri.py: non modificare a mano. Caratteri Roboto, SIL Open Font License 1.1 (vedi licenze/).", '#include "minimap/font.h"', "",
           "namespace minimap {", "", "namespace {", "const int16_t kData[] = {"]
    cpp += ["    " + " ".join(f"{v}," for v in data[i:i + 24]) for i in range(0, len(data), 24)]
    cpp.append("};")
    for n, rows in enumerate(tables):
        cpp.append(f"const Font::Glyph kGlyphs{n}[] = {{")
        cpp += ["    " + " ".join(f"{{{c}, {w}, {o}}}," for c, w, o in rows[i:i + 8]) for i in range(0, len(rows), 8)]
        cpp.append("};")
    cpp += ["}  // namespace", "", f"const Font kFonts[{len(tables)}] = {{"]
    cpp += [f"    {{kGlyphs{n}, {len(rows)}, kData}}," for n, rows in enumerate(tables)]
    cpp += ["};", "", "}  // namespace minimap", ""]
    (HERE / "components/minimap/src/font_data.cpp").write_text("\n".join(cpp))

    kt = ["package it.minimapnav", "", "/**", " * Quanto sono larghe le scritte sul display, che ha i suoi caratteri: l'app compone l'interfaccia e deve misurarle allo stesso modo.",
          " * Scritto da firmware/strumenti/caratteri.py: non modificare a mano.", " */", "object DisplayFont {", "    /** Le stesse grandezze e lo stesso ordine del firmware. */",
          "    enum class Face { REGULAR, MEDIUM, BOLD }", "", "    /** La larghezza di [text] alto [size]. Un segno che il display non ha vale come lo spazio. */",
          "    fun width(text: String, size: Double, face: Face): Double = WIDTHS[face.ordinal].let { w -> text.sumOf { (w[it] ?: w.getValue(' ')).toDouble() } * size / UNITS }", "",
          "    /** true se il display sa scrivere [c]. */", "    fun has(c: Char): Boolean = c in WIDTHS[0]", "", f"    private const val UNITS = {UNITS}.0",
          "    private val WIDTHS = listOf("]
    for rows in widths:
        same = {}
        for c, w, _ in rows:
            same.setdefault(w, []).append(c)
        kt.append("        read(")
        text = " ".join(f"{w}:" + "".join(f"{c:04x}" for c in cs) for w, cs in sorted(same.items()))
        kt += [f'            "{text[i:i + 150]}"' + (" +" if i + 150 < len(text) else "") for i in range(0, len(text), 150)]
        kt.append("        ),")
    kt += ["    )", "", "    /** Larghezza, due punti, e i caratteri larghi così in esadecimale. */",
           "    private fun read(s: String): Map<Char, Int> = s.split(' ').flatMap { g -> g.substringAfter(':').chunked(4).map { it.toInt(16).toChar() to g.substringBefore(':').toInt() } }.toMap()",
           "}", ""]
    (HERE.parent / "app/src/main/java/it/minimapnav/DisplayFont.kt").write_text("\n".join(kt))
    print(f"{len(tables[0])} caratteri per tipo, {len(data) * 2 / 1024:.0f} KB")


main(sys.argv[1:])
