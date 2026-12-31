#include "minimap/checkup.h"

#include "minimap/font.h"
#include "minimap/screen.h"

namespace minimap {

namespace {

constexpr float kMiddle = Screen::kSide / 2.0f;
const Color kWhite{0xffffff, 255}, kInk{0x090b0f, 224}, kSoft{0xdfe3e8, 255}, kGood{0x7ee08a, 255}, kBad{0xff8a7a, 255}, kWait{0xffd479, 255};

void line(Drawing& d, std::initializer_list<Pt> pts, float width, Rgb color) {
    const std::vector<Pt> p(pts);
    addLine(d.rings(), p.data(), static_cast<int>(p.size()), width / 2, true);
    d.paint(color, 255);
}

void word(Drawing& d, const std::string& text, Face face, float size, float y, Color c, float room = 560) { addLabel(d, text, face, size, {kMiddle, y}, 1, room, c, 0, kInk); }

/** Una città che non esiste: serve a vedere se le righe sono nitide e dritte. */
void city(Drawing& d) {
    addCircle(d.rings(), {kMiddle, kMiddle}, kMiddle + 4);
    d.paint(0x2c3230, 255);
    const Pt water[] = {{0, 560}, {150, 590}, {300, 650}, {420, 720}, {420, 760}, {0, 760}};
    const uint32_t end = 6;
    addArea(d.rings(), water, &end, 1);
    d.paint(0x35586b, 255);
    addRoundRect(d.rings(), 500, 40, 170, 130, 20);
    d.paint(0x3f5a40, 255);
    for (int k = 0; k < 2; k++) {
        // Prima il bordo scuro di tutte, poi le strade: agli incroci si uniscono.
        const float more = k == 0 ? 6 : 0;
        const Rgb small = k == 0 ? 0x171a1c : 0x8b9196, big = k == 0 ? 0x171a1c : 0xc9ced2;
        for (const float x : {120.0f, 230.0f, 490.0f, 600.0f}) line(d, {{x, -20}, {x, 740}}, 14 + more, small);
        for (const float y : {110.0f, 610.0f}) line(d, {{-20, y}, {740, y}}, 14 + more, small);
        line(d, {{360, -20}, {360, 740}}, 30 + more, big);
        line(d, {{-20, 470}, {200, 440}, {360, 360}, {520, 280}, {740, 250}}, 30 + more, big);
    }
}

void triangle(Drawing& d, Pt a, Pt b, Pt c, Rgb color) {
    const Pt p[] = {a, b, c};
    const uint32_t end = 3;
    addArea(d.rings(), p, &end, 1);
    d.paint(color, 255);
}

/**
 * Da che parte è l'alto e da che parte esce il cavo: è quello che decide se l'immagine va girata. Nel verso del pannello le prese stanno in alto, visto sulla scheda
 * vera; quindi girando l'immagine in senso orario per chi guarda vanno in alto, a sinistra, in basso, a destra. Di lato il posto è stretto: una parola per riga.
 */
void sides(Drawing& d, int turn) {
    const auto card = [&](float x, float y, float w, float h, float r) {
        addRoundRect(d.rings(), x, y, w, h, r);
        d.paint(0x0c0e12, 232);
    };
    const char* const here = "PRESE USB QUI";
    if (turn == 0) {
        card(286, 10, 148, 76, 24);
        triangle(d, {kMiddle, 18}, {kMiddle + 22, 48}, {kMiddle - 22, 48}, 0xffffff);
        word(d, "ALTO", Face::Bold, 30, 77, kWhite);
        card(246, 90, 228, 32, 16);
        word(d, here, Face::Bold, 24, 115, kWait);
        return;
    }
    card(286, 12, 148, 96, 26);
    triangle(d, {kMiddle, 24}, {kMiddle + 26, 62}, {kMiddle - 26, 62}, 0xffffff);
    word(d, "ALTO", Face::Bold, 34, 96, kWhite);
    if (turn == 2) {
        card(252, 660, 216, 46, 23);
        word(d, here, Face::Bold, 25, 692, kWait);
        return;
    }
    const float way = turn == 3 ? 1 : -1, x = kMiddle + way * 312;
    addRoundRect(d.rings(), x - 42, 290, 84, 146, 20);
    d.paint(0x0c0e12, 255);
    float y = 324;
    for (const char* const w : {"PRESE", "USB", "QUI"}) {
        addLabel(d, w, Face::Bold, 23, {x, y}, 1, 76, kWait, 0, kInk);
        y += 28;
    }
    triangle(d, {x + way * 18, 408}, {x - way * 14, 392}, {x - way * 14, 424}, kWait.rgb);
}

}  // namespace

void Checkup::update(const Checks& c, bool touched, int turn) {
    if (picture_.empty() || turn_ != turn) {
        turn_ = turn;
        ready_ = false;
        Drawing d;
        city(d);
        // Il cerchio sul bordo: se è tutto uguale in giro l'immagine è centrata.
        addArc(d.rings(), {kMiddle, kMiddle}, kMiddle - 7, 0, 360, 3, false);
        d.paint(0xffffff, 255);
        addRoundRect(d.rings(), 70, 124, 580, 458, 36);
        d.paint(0x0c0e12, 232);
        word(d, "Prova dello schermo", Face::Bold, 38, 178, kWhite);
        const struct {
            const char* name;
            Rgb color;
            Color ink;
        } patches[] = {{"ROSSO", 0xe02020, kWhite}, {"VERDE", 0x20b040, kWhite}, {"BLU", 0x2050e0, kWhite}, {"BIANCO", 0xffffff, {0x101010, 255}}};
        float x = 98;
        for (const auto& p : patches) {
            addRoundRect(d.rings(), x, 204, 125, 74, 14);
            d.paint(p.color, 255);
            addLabel(d, p.name, Face::Bold, 25, {x + 62.5f, 250}, 1, 115, p.ink, 0, kInk);
            x += 133;
        }
        sides(d, turn);
        if (turn & 1) d.quarter(Screen::kSide);
        picture_ = Overlay(d, Screen::kSide, Screen::kSide);
    }
    if (ready_ && drawn_ == c && touched_ == touched) return;
    ready_ = true;
    drawn_ = c;
    touched_ = touched;

    Drawing d;
    float y = 332;
    const auto row = [&](const std::string& what, const std::string& text, Checks::State s) {
        addLabel(d, what, Face::Medium, 26, {104, y}, 0, 130, kSoft, 0, kInk);
        addLabel(d, text, Face::Bold, 26, {246, y}, 0, 380, s == Checks::Good ? kGood : s == Checks::Bad ? kBad : kWait, 0, kInk);
        y += 48;
    };
    if (!c.touch) row("Tocco", "non risponde", Checks::Bad);
    else if (touched) row("Tocco", "risponde", Checks::Good);
    else row("Tocco", "tocca lo schermo con un dito", Checks::Wait);
    row("Radio", c.radio == Checks::Good ? "trovata" + (c.radioVersion.empty() ? "" : ", versione " + c.radioVersion) : c.radio == Checks::Bad ? "non risponde" : "la sto cercando...", c.radio);
    row("Bluetooth", c.bluetooth == Checks::Good ? "acceso, il telefono mi vede" : c.bluetooth == Checks::Bad ? "non parte" : "lo sto accendendo...", c.bluetooth);

    std::string verdict;
    Color color = kWait;
    if (!c.touch || c.radio == Checks::Bad || c.bluetooth == Checks::Bad) {
        verdict = "Qualcosa non va";
        color = kBad;
    } else if (c.radio == Checks::Wait || c.bluetooth == Checks::Wait) {
        verdict = "Un momento...";
    } else if (!touched) {
        verdict = "Manca solo il tocco";
    } else {
        verdict = "Tutto a posto";
        color = kGood;
    }
    // Con lo stesso rimedio che si legge quando un telefono è già abbinato.
    const bool mute = c.bluetooth == Checks::Bad;
    word(d, verdict, Face::Bold, 40, mute ? 490 : 506, color);
    if (mute) word(d, "Il Bluetooth non risponde. Stacca e riattacca la corrente.", Face::Medium, 22, 524, kSoft);
    const int minor = c.chip % 100;
    word(d, "Programma " + c.version + ", chip " + std::to_string(c.chip / 100) + "." + std::to_string(minor) + (c.writes.empty() ? "" : ", " + c.writes), Face::Regular, 22, 552, kSoft);
    if (turn & 1) d.quarter(Screen::kSide);
    words_ = Overlay(d, Screen::kSide, Screen::kSide);
}

void addRepair(Drawing& d, const Checks& c) {
    switch (c.repair) {
        case Checks::Offered:
            word(d, "Il Bluetooth non parte", Face::Bold, 44, 190, kWhite);
            word(d, "La radio risponde" + (c.radioVersion.empty() ? "" : " (versione " + c.radioVersion + ")") + ", ma il", Face::Medium, 28, 248, kSoft);
            word(d, "Bluetooth no. Posso riscrivere il suo programma.", Face::Medium, 28, 286, kSoft, 620);
            word(d, "Prima manda i messaggi a chi ti aiuta:", Face::Medium, 28, 346, kWait, 620);
            word(d, "se va storto da qui non si torna indietro.", Face::Medium, 28, 384, kWait, 620);
            break;
        case Checks::Running:
            word(d, "Riscrivo la radio: " + std::to_string(c.repairPercent) + "%", Face::Bold, 44, 340, kWhite);
            word(d, "Non staccare la corrente", Face::Medium, 30, 400, kWait);
            break;
        case Checks::Done:
            word(d, "Radio riscritta", Face::Bold, 44, 340, kGood);
            word(d, "Lo schermo si riaccende da solo", Face::Medium, 30, 400, kSoft);
            break;
        case Checks::Failed:
            word(d, "La radio non si è lasciata riscrivere", Face::Bold, 34, 320, kBad, 640);
            word(d, "Ha ancora il programma di prima.", Face::Medium, 28, 376, kSoft);
            word(d, "Stacca e riattacca la corrente.", Face::Medium, 28, 414, kSoft);
            break;
        default:
            break;
    }
}

}  // namespace minimap
