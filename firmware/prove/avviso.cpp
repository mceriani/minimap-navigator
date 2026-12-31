/**
 * Prepara main/avviso.bin, la frase che il display mostra quando per tre volte non è riuscito a partire. È già disegnata, due bit per pixel, 720 per riga: chi la
 * mostra non usa niente dello schermo vero, che potrebbe essere la causa. "make avviso" la rifà; "avviso prova <file>" controlla che sia quella e ne fa un'immagine PGM.
 */
#include <fstream>
#include <iostream>
#include <iterator>
#include <vector>

#include "minimap/font.h"
#include "minimap/raster.h"

using namespace minimap;

namespace {
constexpr int kSide = 720, kRows = 320;
struct Line {
    const char* text;
    Face face;
    float size, y;
};
const Line kLines[] = {
    {"Il display non è partito", Face::Bold, 46, 56},
    {"Stacca e riattacca la corrente.", Face::Medium, 34, 136},
    {"Se succede ancora, collegalo", Face::Medium, 34, 200},
    {"al computer con il cavo USB", Face::Medium, 34, 244},
    {"e apri la pagina di installazione.", Face::Medium, 34, 288},
};

std::vector<char> picture() {
    std::vector<uint32_t> pixels(kSide * kRows);
    Raster r(kSide, kRows);
    r.strip(0, kRows);
    for (const Line& l : kLines) {
        Rings rings;
        addText(rings, l.text, l.face, l.size, {(kSide - textWidth(l.text, l.face, l.size)) / 2, l.y});
        size_t from = 0;
        for (const uint32_t end : rings.ends) {
            for (size_t i = from; i < end; i++) r.edge(toFix(rings.pts[i]), toFix(rings.pts[i + 1 < end ? i + 1 : from]));
            from = end;
        }
        r.fill(0xffffff, 255, pixels.data());
    }
    std::vector<char> out(kSide * kRows / 4);
    for (size_t i = 0; i < pixels.size(); i++) out[i / 4] = static_cast<char>(out[i / 4] | ((pixels[i] & 255) + 42) / 85 << (i % 4 * 2));
    return out;
}
}  // namespace

int main(int n, char** a) {
    const std::vector<char> p = picture();
    const std::string file = n > 1 ? a[n - 1] : "../main/avviso.bin";
    if (n < 3) {
        std::ofstream(file, std::ios::binary).write(p.data(), static_cast<std::streamsize>(p.size()));
        return 0;
    }
    std::ifstream in("../main/avviso.bin", std::ios::binary);
    const bool same = std::vector<char>(std::istreambuf_iterator<char>(in), {}) == p;
    std::ofstream out(file, std::ios::binary);
    out << "P5 " << kSide << " " << kRows << " 255\n";
    for (int i = 0; i < kSide * kRows; i++) out.put(static_cast<char>((p[i / 4] >> (i % 4 * 2) & 3) * 85));
    std::cout << (same ? "sì  " : "NO  ") << "main/avviso.bin è la frase di avviso.cpp\n";
    return same ? 0 : 1;
}
