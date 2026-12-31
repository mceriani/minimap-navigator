#include "minimap/screen.h"

#include <algorithm>
#include <bit>
#include <cmath>
#include <utility>

#include "minimap/font.h"

namespace minimap {

namespace {

constexpr float kMiddle = Screen::kSide / 2.0f;
constexpr float kHalfSheet = Screen::kSheet / 2.0f;
constexpr int kBuildRows = 32;
constexpr float kQuarter = 1.5707963f;

// I tempi della tabella "Dati vecchi" del protocollo.
constexpr uint32_t kLostMs = 2500, kForgetMs = 30000, kInvalidMs = 2500, kWrongGroupsMs = 1000;
constexpr uint32_t kNewTokenMs = 1000, kNoAnswerMs = 4000, kLiftMs = 150;
/** Un salto: più pixel di quanti l'auto ne faccia in un fotogramma. E quanto si aspetta la mappa del posto nuovo. */
constexpr float kJumpPixels = 60;
constexpr uint32_t kJumpMs = 4000;
/** Icone e nomi compaiono e spariscono in questo tempo. */
/** La differenza più grande tra lo zoom della posizione e quello della scena. */
constexpr float kMostZoom = 3;
/** Fino a quanto si sovrappongono due pezzi della linea, e che distanza tra loro è solo un arrotondamento. */
constexpr float kOverlapDm = 15, kSeamDm = 2;
/** Quanti punti dietro il centro dell'auto un segno del percorso è passato. */
constexpr float kPassed = 8;
constexpr float kFadeMs = 250;
/** Entro quanti pixel un'icona uguale di una scena nuova è la stessa di prima: non riappare piano. */
constexpr float kSameSign = 30;
/** Dove si centra il foglio: tra l'auto e il centro del cerchio, perché girando il cerchio si sposta attorno all'auto. */
constexpr float kAhead = 0.6f;
/** Di quanti pixel il centro del cerchio può allontanarsi dal centro del foglio prima di prepararne un altro. */
constexpr float kDrift = 95;
/** Una scena con priorità sotto a questa sta anche sulla linea del percorso: sono i semafori da contare. */
constexpr int kOnRoute = 16;

const Color kWhite{0xffffff, 255}, kInk{0x090b0f, 224}, kSoft{0xdfe3e8, 255};
constexpr Rgb kNight = 0x0b0d10, kCard = 0x0c0e12;

float quarters(int v) { return static_cast<float>(v) / 4; }
bool hit(float x, float y, float zx, float zy, float w, float h) { return x >= zx && x <= zx + w && y >= zy && y <= zy + h; }

/** Una scritta su una fascetta scura, centrata in alto a [y]. */
void pill(Drawing& d, const std::string& text, float y, float size) {
    const float w = std::min(textWidth(text, Face::Bold, size), 560.0f);
    addRoundRect(d.rings(), kMiddle - w / 2 - 28, y - size * 1.05f, w + 56, size * 2.1f, size * 1.05f);
    d.paint(kCard, 235);
    addLabel(d, text, Face::Bold, size, {kMiddle, y + size * 0.36f}, 1, 560, kWhite, 0, kInk);
}

}  // namespace

Screen::Screen(SessionConfig config, uint32_t* sheets[2])
    : session_([&] {
          config.turn = [this](uint8_t quarters) { turnTo(quarters); };
          return std::move(config);
      }()),
      builder_(kSheet + Sheet::kSpare, kBuildRows) {
    for (int i = 0; i < 2; i++) sheets_[i] = std::make_unique<Sheet>(kSheet, sheets[i]);
}

// ---------------------------------------------------------------- che cosa si vede

bool Screen::guidanceWorks(uint32_t now) const {
    if (!live_ || view_.dim) return false;
    if (invalidSince_ != 0 && now - invalidSince_ >= kInvalidMs) return false;
    return session_.groupsWrongSince() == 0 || now - session_.groupsWrongSince() < kWrongGroupsMs;
}

float Screen::pixelsBetween(World a, World b, float zoom) const {
    const float perUnit = 512 * static_cast<float>(scene_->parts->style->pixelsPerDp) / 256 * std::exp2(zoom - 32);
    return std::hypot(static_cast<float>(static_cast<int32_t>(a.x - b.x)), static_cast<float>(static_cast<int32_t>(a.y - b.y))) * perUnit;
}

float Screen::bare(const MapScene& scene, const Moment& m) const {
    const SceneMessage& s = scene.parts->scene;
    const Style& style = *scene.parts->style;
    const float dx = static_cast<float>(static_cast<int32_t>(m.at.x - s.centre.x)), dy = static_cast<float>(static_cast<int32_t>(m.at.y - s.centre.y));
    const float radius = static_cast<float>(s.radiusDm) / 10 * unitsPerMeter(m.at);
    const float perUnit = 512 * static_cast<float>(style.pixelsPerDp) / 256 * std::exp2(m.zoom - 32);
    const float ahead = (quarters(style.carY) - kMiddle) / perUnit, cs = std::cos(m.heading), sn = std::sin(m.heading);
    return std::max(0.0f, (std::hypot(dx + ahead * sn, dy - ahead * cs) - radius) * perUnit / kMiddle + 1);
}

void Screen::situation(uint32_t now) {
    view_ = View();
    const auto& poses = session_.poses();
    const bool fresh = session_.greeted() && !poses.empty() && session_.groupsWrongSince() == 0 && (poses.back().pose.scene == 0 || session_.shownScene() != 0);
    if (fresh) live_ = true;
    if (!session_.greeted()) live_ = false;
    const bool recent = !poses.empty() && now - poses.back().at < kLostMs;
    // Appena ricollegati si aspetta che ci sia tutto; ma se poi manca qualcosa, la mappa di prima resta.
    if (session_.greeted() && poses.empty()) live_ = false;
    if (live_ && recent) {
        liveAt_ = now;
        everLive_ = true;
    } else if (everLive_ && now - liveAt_ >= kForgetMs) {
        // Dov'era l'auto non deve restare in memoria.
        everLive_ = live_ = false;
        session_.forget();
        scene_ = nullptr;
        wanted_ = nullptr;
        hasMoment_ = false;
        seen_.clear();
        labels_.clear();
        ready_.clear();
        playback_.reset();
        stop_ = true;
        const std::lock_guard<std::mutex> lock(mutex_);
        order_ = nullptr;
        if (done_ != nullptr) building_ = false;
        done_ = nullptr;
    }
    view_.dim = everLive_ && !(live_ && recent);

    // Senza segnale è l'app a tenere ferma l'auto, e la mappa la prepara per quel punto: si mostra sempre quello che dice lei. Se si tenesse il proprio ultimo
    // punto, dopo un collegamento caduto o un'app riaperta la mappa potrebbe essere di un altro posto.
    Moment m{};
    bool held = false;
    if (live_ && !view_.dim && playback_.at(poses, session_.phone().delayMs, now, m)) {
        aim_ = m;
        // Il segnale torna dopo qualche chilometro, e lì la mappa non c'è ancora: si resta dov'era, con l'auto grigia, e si salta quando c'è. Se non arriva si va lo
        // stesso: sapere dov'è l'auto conta più del disegno.
        const bool jump = hasMoment_ && scene_ != nullptr && bare(*scene_, m) > 0 && bare(*scene_, moment_) <= 0 && pixelsBetween(m.at, moment_.at, moment_.zoom) > kJumpPixels;
        if (!jump) heldAt_ = 0;
        else if (heldAt_ == 0) heldAt_ = now == 0 ? 1 : now;
        held = jump && now - heldAt_ < kJumpMs;
        if (!held) moment_ = m;
        hasMoment_ = true;
        if ((m.pose.flags & Pose::Valid) != 0) invalidSince_ = held ? invalidSince_ : 0;
        else if (invalidSince_ == 0) invalidSince_ = now == 0 ? 1 : now;
    }
    if (!session_.greeted()) playback_.reset();
    view_.bare = 0;
    view_.greyCar = invalidSince_ != 0 || held;
    view_.map = everLive_ && hasMoment_ && scene_ != nullptr;
    view_.guidance = guidanceWorks(now);
    if (hasMoment_) {
        view_.zoom = moment_.zoom;
        view_.heading = moment_.heading;
        view_.doneDm = moment_.doneDm;
        view_.at = moment_.at;
    }

    // Al primo giro, senza telefono, anche un guasto si legge nella prova: lì si vede che cosa va e che cosa no.
    if (everLive_ || session_.connected()) checkAsked_ = false;
    const bool first = (!paired || checkAsked_) && !everLive_ && !session_.connected() && !checks_.version.empty();
    if (!sheetLines_.empty() && code_.empty() && !everLive_) view_.notice = View::Sheet;
    else if (checks_.repair != Checks::None) view_.notice = View::Repair;
    else if (!fault_.empty()) view_.notice = first ? View::Check : View::Fault;
    else if (!code_.empty()) view_.notice = View::Code;
    else if (session_.updateSize() != 0) view_.notice = View::Updating;
    else if (session_.wrongVersion()) view_.notice = View::WrongVersion;
    else if (view_.dim) view_.notice = View::Lost;
    else if (!everLive_) view_.notice = first ? View::Check : View::Waiting;
    else if (session_.touchState() == Session::TouchState::Unanswered && now - session_.touchAt() < kNoAnswerMs) view_.notice = View::NoAnswer;
    else if (view_.map) {
        const SceneMessage& s = scene_->parts->scene;
        const float dx = static_cast<float>(static_cast<int32_t>(moment_.at.x - s.centre.x)), dy = static_cast<float>(static_cast<int32_t>(moment_.at.y - s.centre.y));
        const float radius = static_cast<float>(s.radiusDm) / 10 * unitsPerMeter(moment_.at);
        const bool out = std::hypot(dx, dy) > radius;
        view_.bare = bare(*scene_, moment_);
        view_.notice = out ? View::Coming : View::None;
    } else {
        view_.notice = hasMoment_ && moment_.pose.scene != 0 ? View::Coming : View::None;
    }
}

void Screen::plan(uint32_t now) {
    {
        const std::lock_guard<std::mutex> lock(mutex_);
        if (done_ != nullptr) {
            // Tutta in una volta: da questo fotogramma si vede la mappa nuova. Il foglio di prima si può riusare.
            scene_ = std::move(done_);
            scenes_++;
            done_ = nullptr;
            building_ = false;
        }
    }
    if (quarter_ != ((turn_ & 1) != 0)) {
        // Quello che è già disegnato è nell'altro verso.
        quarter_ = !quarter_;
        ready_.clear();
        labels_.clear();
        carSymbol_ = nullptr;
        noticeText_.clear();
    }
    situation(now);
    watchHold(now);
    // Il telefono sa che una scena è sullo schermo quando lo è davvero.
    if (scene_ != nullptr) session_.shown(*scene_->parts);
    if (hasMoment_ || !session_.poses().empty()) order(hasMoment_ ? aim_ : Moment{session_.poses().back().pose.at, 0, 0, 0, 0, 0, session_.poses().back().pose});

    shown_.clear();
    placed_.clear();
    free_.clear();
    vectors_.clear();
    drawMap_ = view_.map;
    dim_ = view_.dim ? 128 : 0;
    const uint32_t passed = now - planned_;
    planned_ = now;
    lively_ = view_.map && !view_.dim;
    // Prima i gruppi: dicono dove la mappa deve lasciare libero.
    overlays(now);
    if (view_.map) {
        map(moment_, now);
        vectors(moment_);
        place(moment_, passed);
    }
    notice(now);
    remember();
}

/** Le linee dipendono solo dalla mappa, da dove si guarda, dal percorso fatto e dai posti da lasciare liberi: non serve confrontare i loro punti. */
void Screen::remember() {
    look_.clear();
    const auto number = [this](float v) { look_.push_back(std::bit_cast<uint32_t>(v)); };
    look_.push_back(turn_);
    look_.push_back(drawMap_ ? scenes_ : 0);
    if (drawMap_) {
        for (const int32_t v : {u_, v_, du_, dv_}) look_.push_back(static_cast<uint32_t>(v));
        look_.push_back(outside_);
        look_.push_back(static_cast<uint32_t>(dim_) << 1 | (view_.route ? 1u : 0u));
        for (const float v : {moment_.doneDm, moment_.colouredDm}) number(v);
        for (const Zone& z : free_) for (const float v : {z.x, z.y, z.w, z.h}) number(v);
    }
    for (const Placed& p : placed_) {
        look_.push_back(p.sprite->id());
        look_.push_back(static_cast<uint32_t>(p.alpha));
        number(p.at.x);
        number(p.at.y);
    }
    for (const Shown& s : shown_) {
        if (s.overlay->empty()) continue;
        look_.push_back(s.overlay->id());
        look_.push_back(static_cast<uint32_t>(s.alpha));
    }
    if (spotted_) for (const float v : {fingerAt_.x, fingerAt_.y}) number(v);
}

/** Chiede una mappa nuova quando ne è arrivata una, o quando l'auto è andata troppo in là su quella che c'è. */
void Screen::order(const Moment& m) {
    const uint32_t now = planned_;
    const bool good = view_.map && !view_.dim && heldAt_ == 0 && view_.bare <= 0 && scene_->parts->scene.route == session_.wantedScene().route && session_.follows(*scene_->parts);
    if (auto s = session_.takeScene(now, scene_ != nullptr ? scene_->parts.get() : nullptr, good)) {
        // Quella che si sta preparando è già vecchia solo se ha un altro numero: se arrivano altri pezzi si finisce, che è meglio di niente.
        if (building_ && wanted_ != nullptr && wanted_->scene.number != s->scene.number && scene_ != nullptr) stop_ = true;
        wanted_ = std::move(s);
        const std::lock_guard<std::mutex> lock(mutex_);
        order_ = nullptr;
    }
    if (wanted_ == nullptr) return;
    const float zoom = static_cast<float>(wanted_->scene.zoom) / 2048;
    const float perUnit = 512 * static_cast<float>(wanted_->style->pixelsPerDp) / 256 * std::exp2(zoom - 32);
    const float ahead = quarters(wanted_->style->carY) - kMiddle, side = quarters(wanted_->style->carX) - kMiddle;
    const float cs = std::cos(m.heading), sn = std::sin(m.heading);
    // Dall'auto al centro del cerchio, sulla mappa: sullo schermo è (-side, -ahead).
    const Pt middle = {-side * cs + ahead * sn, -side * sn - ahead * cs};
    if (scene_ != nullptr && scene_->parts == wanted_ && !redo_) {
        const Pt car = scene_->place(m.at);
        const float far = std::hypot(car.x + middle.x, car.y + middle.y);
        if (far < kDrift) return;
        // Da fermi, e senza girare, un foglio nuovo sarebbe uguale: serve solo se avvicina il centro.
        if (far < std::hypot(middle.x, middle.y) * (1 - kAhead) + 8) return;
    }
    const std::lock_guard<std::mutex> lock(mutex_);
    if (building_ || order_ != nullptr) return;
    const World centre = {m.at.x + static_cast<uint32_t>(static_cast<int32_t>(std::lround(middle.x * kAhead / perUnit))),
                          m.at.y + static_cast<uint32_t>(static_cast<int32_t>(std::lround(middle.y * kAhead / perUnit)))};
    const int sheet = scene_ != nullptr && scene_->sheet == sheets_[0].get() ? 1 : 0;
    redo_ = false;
    order_ = std::make_unique<Order>(Order{wanted_, centre, sheet});
    building_ = true;
    stop_ = false;
}

bool Screen::build() {
    std::unique_ptr<Order> o;
    {
        const std::lock_guard<std::mutex> lock(mutex_);
        o = std::move(order_);
        if (o == nullptr) {
            // Un ordine tolto prima di cominciarlo.
            if (building_ && done_ == nullptr) building_ = false;
            return false;
        }
    }
    auto s = prepare(std::move(o->parts), o->centre, *sheets_[o->sheet], builder_, kBuildRows, stop_);
    const std::lock_guard<std::mutex> lock(mutex_);
    if (s != nullptr && !stop_) done_ = std::move(s);
    else building_ = false;
    return true;
}

// ---------------------------------------------------------------- mappa

float Screen::scaleAt(const Moment& m) const {
    // L'app rifà la scena ogni 0,1 livelli di zoom. Con numeri rovinati la differenza può essere enorme, e i conti del foglio non starebbero più in 32 bit.
    return std::exp2(std::clamp(m.zoom - scene_->zoom, -kMostZoom, kMostZoom));
}

void Screen::map(const Moment& m, uint32_t) {
    const Style& style = *scene_->parts->style;
    const float scale = scaleAt(m);
    const Pt car = scene_->place(m.at);
    const float cx = quarters(style.carX), cy = quarters(style.carY);
    const float cs = std::cos(m.heading) / scale, sn = std::sin(m.heading) / scale;
    // Il punto del foglio sotto il centro del primo pixel dello schermo.
    const float dx = 0.5f - cx, dy = 0.5f - cy;
    const float u = kHalfSheet + car.x + dx * cs - dy * sn - 0.5f, v = kHalfSheet + car.y + dx * sn + dy * cs - 0.5f;
    const auto fixed = [](float a) { return static_cast<int32_t>(std::clamp(a, -16000.0f, 16000.0f) * 65536); };
    u_ = fixed(u);
    v_ = fixed(v);
    du_ = fixed(cs);
    dv_ = fixed(sn);
    if (quarter_) {
        // Lungo una riga del pannello si scende nell'immagine: si parte dal fondo e si va dove prima si andava in basso.
        u_ -= (kSide - 1) * dv_;
        v_ += (kSide - 1) * du_;
        du_ = std::exchange(dv_, -du_);
    }
    outside_ = style.background;
    if (!view_.dim && m.pose.brightness != 255) brightness_ = std::clamp<int>(m.pose.brightness, 5, 100);
    else if (!view_.dim) brightness_ = 100;
    view_.scene = scene_->number();
}

void Screen::vectors(const Moment& m) {
    const Style& style = *scene_->parts->style;
    const Camera c = {scene_->place(m.at), {quarters(style.carX), quarters(style.carY)}, -m.heading, scaleAt(m)};
    const float cs = std::cos(c.turn) * c.scale, sn = std::sin(c.turn) * c.scale;
    const auto onScreen = [&](Pt p) { return Pt{c.car.x + (p.x - c.at.x) * cs - (p.y - c.at.y) * sn, c.car.y + (p.x - c.at.x) * sn + (p.y - c.at.y) * cs}; };
    // La linea di un percorso che non è più quello non si mostra mai.
    const uint16_t route = scene_->parts->scene.route;
    view_.route = route != 0 && route == m.pose.route && !view_.dim && live_;

    std::vector<Pt> part;
    for (const MapScene::Over& o : scene_->over) {
        if (o.pass.kind == Pass::Veil) {
            vectors_.veil(o.pass.color, o.pass.alpha);
            continue;
        }
        for (const Shape& s : o.shapes) {
            if (o.yields) {
                // Una freccia sotto un numero o tagliata dal bordo non si capisce: si toglie intera.
                Pt mid{0, 0};
                for (const Pt p : s.pts) mid = {mid.x + p.x, mid.y + p.y};
                const Pt q = onScreen({mid.x / static_cast<float>(s.pts.size()), mid.y / static_cast<float>(s.pts.size())});
                const float reach = std::hypot(s.pts[0].x - mid.x / static_cast<float>(s.pts.size()), s.pts[0].y - mid.y / static_cast<float>(s.pts.size())) * c.scale + 4;
                if (std::hypot(q.x - kMiddle, q.y - kMiddle) + reach > kMiddle) continue;
                if (std::any_of(free_.begin(), free_.end(), [&](const Zone& z) { return hit(q.x, q.y, z.x - reach, z.y - reach, z.w + 2 * reach, z.h + 2 * reach); })) continue;
            }
            vectors_.add(o.pass, s);
        }
        if (view_.route) {
            // I tratti arrivano divisi in pezzi che si sovrappongono di un metro: si uniscono in una linea sola, se no a ogni giunta i bordi sfumati si
            // sommerebbero e sulla linea si vedrebbe un nodo.
            const float from = o.ahead ? m.doneDm : -1e9f, to = o.ahead ? m.colouredDm : 1e9f;
            float reached = from;
            const auto finish = [&] {
                if (part.size() > 1) addLine(vectors_.rings(), part.data(), static_cast<int>(part.size()), o.pass.width / 2, o.pass.caps, o.pass.join);
                part.clear();
            };
            for (const uint16_t i : o.route) {
                const MapScene::Stretch& s = scene_->route[i];
                if (s.along.empty()) continue;
                const float first = static_cast<float>(s.along.front());
                if (first < reached - kOverlapDm || first > reached + kSeamDm) {
                    finish();
                    reached = from;
                }
                for (size_t k = 1; k < s.pts.size(); k++) {
                    const float a = static_cast<float>(s.along[k - 1]), b = static_cast<float>(s.along[k]);
                    if (b < reached || a > to || b < a || (b == a && !part.empty())) continue;
                    const auto at = [&](float dm) {
                        const float f = b > a ? std::clamp((dm - a) / (b - a), 0.0f, 1.0f) : 0;
                        return Pt{s.pts[k - 1].x + (s.pts[k].x - s.pts[k - 1].x) * f, s.pts[k - 1].y + (s.pts[k].y - s.pts[k - 1].y) * f};
                    };
                    if (part.empty()) part.push_back(at(std::max(from, a)));
                    part.push_back(at(std::min(to, b)));
                    reached = std::min(to, b);
                }
            }
            finish();
        }
        vectors_.paint(o.pass.color, o.pass.alpha);
    }
    frame_.place(vectors_, {c.at, drawnAt(c.car), quarter_ ? c.turn + kQuarter : c.turn, c.scale}, kSide, kSide);
}

const Sprite* Screen::sprite(const MapScene::Sign& s, bool mayMake) {
    // Lo stesso nome in due posti è un disegno solo.
    uint64_t key = fnv64(reinterpret_cast<const uint8_t*>(s.text.data()), s.text.size()) ^ static_cast<uint64_t>(s.symbol) << 48;
    key = key * 31 + s.pass->cls;
    const auto it = labels_.find(key);
    if (it != labels_.end()) {
        it->second.used = planned_;
        return &it->second.sprite;
    }
    if (!mayMake) return nullptr;
    const float ppdp = static_cast<float>(scene_->parts->style->pixelsPerDp) / 256;
    Drawing d;
    if (s.text.empty()) {
        const auto symbol = session_.symbol(s.symbol);
        if (symbol == nullptr) return nullptr;
        addSymbol(d, *symbol, {0, 0}, static_cast<float>(symbol->side) / 16 * ppdp * static_cast<float>(s.pass->size) / 256, s.angle, s.pass->color);
    } else {
        const float size = static_cast<float>(s.pass->size) / 16 * ppdp;
        addLabel(d, s.text, static_cast<Face>(s.pass->face), size, {0, size * 0.3555f}, 1, 420, {s.pass->color.rgb, 255}, static_cast<float>(s.pass->haloWidth) / 16 * ppdp * 2,
                 {s.pass->halo, 255});
    }
    if (labels_.size() >= 96) {
        // Via quello che non si usa da più tempo, ma mai uno di questo fotogramma: qualcuno lo sta indicando.
        auto oldest = labels_.begin();
        for (auto k = labels_.begin(); k != labels_.end(); ++k) if (planned_ - k->second.used > planned_ - oldest->second.used) oldest = k;
        if (oldest->second.used == planned_) return nullptr;
        labels_.erase(oldest);
    }
    if (quarter_) d.quarter(0);
    Label& l = labels_[key];
    l.sprite = Sprite(d);
    l.used = planned_;
    return &l.sprite;
}

void Screen::inherit(Seen& e, float pixelsPerUnit) const {
    float best = kSameSign;
    const Seen* from = nullptr;
    for (const auto& [key, o] : seen_) {
        if (&o == &e || o.what != e.what) continue;
        const float d = std::hypot(static_cast<float>(static_cast<int32_t>(o.world.x - e.world.x)), static_cast<float>(static_cast<int32_t>(o.world.y - e.world.y))) * pixelsPerUnit;
        if (d >= best) continue;
        best = d;
        from = &o;
    }
    if (from == nullptr) return;
    e.alpha = from->alpha;
    e.shown = from->shown;
}

void Screen::place(const Moment& m, uint32_t passed) {
    if (style_ != scene_->parts->style.get()) {
        // Colori nuovi: nomi e icone si rifanno.
        style_ = scene_->parts->style.get();
        labels_.clear();
    }
    const Style& style = *scene_->parts->style;
    const Pt at = scene_->place(m.at);
    const float scale = scaleAt(m), cs = std::cos(-m.heading) * scale, sn = std::sin(-m.heading) * scale;
    const float cx = quarters(style.carX), cy = quarters(style.carY);
    const auto onScreen = [&](Pt p) { return Pt{cx + (p.x - at.x) * cs - (p.y - at.y) * sn, cy + (p.x - at.x) * sn + (p.y - at.y) * cs}; };

    struct Box {
        float x0, y0, x1, y1;
        bool touches(const Box& b) const { return x0 < b.x1 && b.x0 < x1 && y0 < b.y1 && b.y0 < y1; }
    };
    std::vector<Box> taken, line;
    for (const Zone& z : free_) taken.push_back({z.x, z.y, z.x + z.w, z.y + z.h});
    // L'auto si disegna sopra. I segni del percorso le stanno accanto finché non ci si passa; gli altri le lasciano il posto.
    const Box carBox = {cx - 26, cy - 34, cx + 26, cy + 28};
    if (view_.route) {
        // La linea resta pulita: tanti quadretti in fila, uno ogni mezzo quadretto.
        constexpr float kHalf = 15, kEvery = 20;
        for (const MapScene::Stretch& s : scene_->route) {
            float left = 0;
            for (size_t k = 1; k < s.pts.size(); k++) {
                const Pt a = onScreen(s.pts[k - 1]), b = onScreen(s.pts[k]);
                const float length = std::hypot(b.x - a.x, b.y - a.y);
                if (std::min(a.x, b.x) > kSide || std::max(a.x, b.x) < 0 || std::min(a.y, b.y) > kSide || std::max(a.y, b.y) < 0) continue;
                for (; left < length; left += kEvery) {
                    const Pt p = {a.x + (b.x - a.x) * left / length, a.y + (b.y - a.y) * left / length};
                    line.push_back({p.x - kHalf, p.y - kHalf, p.x + kHalf, p.y + kHalf});
                }
                left -= length;
            }
        }
    }

    struct Candidate {
        const MapScene::Sign* sign;
        Seen* seen;
        Pt at;
    };
    std::vector<Candidate> near;
    for (const MapScene::Sign& s : scene_->signs) {
        const Pt p = onScreen(s.at);
        if (std::hypot(p.x - kMiddle, p.y - kMiddle) > kMiddle) continue;
        const auto [it, fresh] = seen_.try_emplace(s.key);
        if (fresh) {
            it->second.what = s.what;
            it->second.world = s.world;
            inherit(it->second, scene_->pixelsPerUnit * scale);
        }
        near.push_back({&s, &it->second, p});
    }
    // A pari importanza passa prima chi si vede già: girando la mappa due nomi vicini non si alternano.
    std::stable_sort(near.begin(), near.end(), [](const Candidate& a, const Candidate& b) {
        return a.sign->priority != b.sign->priority ? a.sign->priority < b.sign->priority : a.seen->shown > b.seen->shown;
    });
    int made = 0;
    const float step = 255 * static_cast<float>(std::min<uint32_t>(passed, 100)) / kFadeMs;
    for (const Candidate& c : near) {
        const size_t before = labels_.size();
        const Sprite* s = sprite(*c.sign, made < 2);
        made += labels_.size() != before;
        c.seen->at = planned_;
        if (s == nullptr) continue;
        const float room = c.sign->text.empty() ? 2 : 8;
        // Il disegno può essere già girato: qui conta l'ingombro che si vede.
        const float left = quarter_ ? s->top() : s->left(), top = quarter_ ? -s->right() : s->top(), right = quarter_ ? s->bottom() : s->right(), bottom = quarter_ ? -s->left() : s->bottom();
        const Box b = {c.at.x + left - room, c.at.y + top - room, c.at.x + right + room, c.at.y + bottom + room};
        // Tutto dentro il cerchio: mezzo nome non serve.
        const float ex = std::max(std::fabs(b.x0 - kMiddle), std::fabs(b.x1 - kMiddle)), ey = std::max(std::fabs(b.y0 - kMiddle), std::fabs(b.y1 - kMiddle));
        bool fits = std::hypot(ex, ey) < kMiddle && std::none_of(taken.begin(), taken.end(), [&](const Box& t) { return t.touches(b); });
        // Un semaforo del percorso appena passato si toglie: di fianco all'auto sembrerebbe ancora da raggiungere. La bandierina no, lì ci si ferma.
        if (fits && carBox.touches(b) && (c.sign->priority >= kOnRoute || (c.sign->priority > 0 && c.at.y > cy + kPassed))) fits = false;
        if (fits && c.sign->priority >= kOnRoute) fits = std::none_of(line.begin(), line.end(), [&](const Box& t) { return t.touches(b); });
        c.seen->shown = fits;
        if (fits) taken.push_back(b);
        c.seen->alpha = std::clamp(c.seen->alpha + (fits ? step : -step), 0.0f, 255.0f);
        const int alpha = static_cast<int>(c.seen->alpha) * c.sign->pass->color.alpha / 255;
        // Mentre spariscono restano dove sono, ma non sotto le scritte.
        if (alpha > 0) placed_.push_back({s, drawnAt(c.at), alpha});
    }
    for (auto it = seen_.begin(); it != seen_.end();) it = it->second.at != planned_ ? seen_.erase(it) : std::next(it);
    // I primi stanno sopra.
    std::reverse(placed_.begin(), placed_.end());
}

// ---------------------------------------------------------------- interfaccia

Overlay Screen::ready(Drawing& d) const {
    if (quarter_) d.quarter(kSide);
    return Overlay(d, kSide, kSide);
}

void Screen::dress(Drawing& d, const Element& e) const {
    const float x = quarters(e.x), y = quarters(e.y), size = quarters(e.size);
    switch (e.kind) {
        case Element::Box:
            addRoundRect(d.rings(), x, y, quarters(e.w), quarters(e.h), size);
            d.paint(e.color.rgb, e.color.alpha);
            if (e.border > 0) {
                Rings r;
                addRoundRect(r, x, y, quarters(e.w), quarters(e.h), size);
                if (!r.pts.empty()) addBorder(d.rings(), r.pts.data(), static_cast<int>(r.pts.size()), quarters(e.border) / 2);
                d.paint(e.borderColor.rgb, e.borderColor.alpha);
            }
            break;
        case Element::Text:
            addLabel(d, e.text, static_cast<Face>(e.face), size, {x, y}, e.mode, quarters(e.w), e.color, quarters(e.border), e.borderColor);
            break;
        case Element::Symbol:
            if (const auto s = session_.groupSymbol(e.symbol)) addSymbol(d, *s, {x, y}, size, static_cast<float>(e.angle) * (6.2831853f / 65536), e.color);
            break;
        case Element::Line:
            addLine(d.rings(), e.pts.data(), static_cast<int>(e.pts.size()), size / 2, (e.mode & 1) != 0);
            d.paint(e.color.rgb, e.color.alpha);
            break;
        case Element::Arc:
            addArc(d.rings(), {x, y}, quarters(e.w), static_cast<float>(e.start) / 64, static_cast<float>(e.sweep) / 64, size / 2, (e.mode & 1) != 0);
            d.paint(e.color.rgb, e.color.alpha);
            break;
        default:
            break;
    }
}

void Screen::prepareGroup(Ready& r, const std::shared_ptr<const Group>& g) {
    const bool symbols = std::any_of(g->elements.begin(), g->elements.end(), [](const Element& e) { return e.kind == Element::Symbol; });
    if (r.group == g && (!symbols || r.turn == session_.groupsTurn())) return;
    r.group = g;
    r.turn = session_.groupsTurn();
    r.zones.clear();
    r.free.clear();
    Drawing d;
    for (const Element& e : g->elements) {
        const Zone z = {quarters(e.x), quarters(e.y), quarters(e.w), quarters(e.h), e.mode, e.token};
        if (e.kind == Element::Touch) r.zones.push_back(z);
        else if (e.kind == Element::Free) r.free.push_back(z);
        else dress(d, e);
    }
    r.overlay = ready(d);
}

void Screen::overlays(uint32_t now) {
    const auto& groups = session_.groups();
    for (auto it = ready_.begin(); it != ready_.end();) it = groups.count(it->first) == 0 ? ready_.erase(it) : std::next(it);
    std::map<uint8_t, Arm> arms;
    if (live_ && !view_.dim) {
        for (const auto& [number, kept] : groups) {
            const Group& g = *kept.group;
            if (g.lifeDs != 0 && now - kept.since >= g.lifeDs * 100u) continue;
            const Pose& p = moment_.pose;
            // Una svolta superata, o di un percorso che non c'è più, non si mostra mai.
            if (g.route != 0 && hasMoment_ && g.route != p.route) continue;
            if (g.untilDm != 0 && hasMoment_ && moment_.doneDm > static_cast<float>(g.untilDm)) continue;
            if ((g.options & Group::Guidance) != 0 && !view_.guidance) continue;
            Ready& r = ready_[number];
            prepareGroup(r, kept.group);
            shown_.push_back({&r.overlay, 255});
            view_.groups.push_back(number);
            free_.insert(free_.end(), r.free.begin(), r.free.end());
            for (const Zone& z : r.zones) {
                Arm a = arms_.count(z.action) != 0 ? arms_[z.action] : Arm();
                if (!a.known || a.token != z.token) a = {z.token, now, !down_, true};
                arms[z.action] = a;
            }
        }
    }
    arms_ = std::move(arms);
}

void Screen::notice(uint32_t now) {
    if (!view_.map && !code_.empty()) lively_ = false;
    if (view_.map && !view_.dim) {
        const Style& style = *scene_->parts->style;
        const auto symbol = session_.symbol(style.carSymbol);
        if (symbol != nullptr && (symbol != carSymbol_ || carAt_[0] != style.carX || carAt_[1] != style.carY)) {
            carSymbol_ = symbol;
            carAt_[0] = style.carX;
            carAt_[1] = style.carY;
            const Pt at = {quarters(style.carX), quarters(style.carY)};
            const float side = static_cast<float>(symbol->side) / 16 * static_cast<float>(style.pixelsPerDp) / 256;
            Drawing d;
            addSymbol(d, *symbol, at, side, 0, kWhite);
            car_ = ready(d);
            Symbol grey = *symbol;
            for (SymbolPart& p : grey.parts) p.color.rgb = blend(p.color.rgb, 0x6b7280, 170);
            d.clear();
            addSymbol(d, grey, at, side, 0, {0x9aa0a8, 255});
            greyCar_ = ready(d);
        }
        // L'auto sta sotto le scritte: se una le finisce sopra deve restare leggibile.
        if (symbol != nullptr) shown_.insert(shown_.begin(), {view_.greyCar ? &greyCar_ : &car_, 255});
    }

    // Il tasto si accende appena toccato e finché non arriva la risposta.
    const bool waiting = session_.touchState() == Session::TouchState::Waiting;
    if ((held_ >= 0 || waiting) && live_ && !view_.dim) {
        Drawing d;
        addRoundRect(d.rings(), zone_.x, zone_.y, zone_.w, zone_.h, std::min(zone_.w, zone_.h) * 0.3f);
        d.paint(0xffffff, 70);
        pressed_ = ready(d);
        shown_.push_back({&pressed_, 255});
    }

    std::string text;
    switch (view_.notice) {
        case View::None:
        case View::Check:
        case View::Sheet:
        case View::Repair: break;
        case View::Waiting: text = session_.greeted() ? "In arrivo dal telefono" : "In attesa del telefono"; break;
        case View::Code: text = code_; break;
        case View::WrongVersion: text = "Aggiornamento necessario"; break;
        case View::Lost: text = "Collegamento perso"; break;
        case View::Coming: text = "Mappa in arrivo"; break;
        case View::NoAnswer: text = "Nessuna risposta dal telefono"; break;
        case View::Fault: text = fault_; break;
        case View::Updating: text = "Aggiornamento " + std::to_string(session_.updateDone() / std::max<uint32_t>(1, session_.updateSize() / 100)) + "%"; break;
    }
    spotted_ = false;
    if (view_.notice == View::Check) {
        checkup_.update(checks_, touched_, turn_);
        shown_.push_back({&checkup_.picture(), 255});
        shown_.push_back({&checkup_.words(), 255});
        if (down_) {
            if (spot_.right() <= 0) {
                Drawing d;
                addCircle(d.rings(), {0, 0}, 44);
                d.paint(0xffd000, 150);
                addArc(d.rings(), {0, 0}, 44, 0, 360, 2, false);
                d.paint(0xffffff, 255);
                spot_ = Sprite(d);
            }
            spotted_ = true;
        }
        // Il segno deve seguire il dito.
        lively_ = down_;
    } else if (view_.notice != View::Code && !checkup_.picture().empty() && paired) {
        // Non serve più, e pesa due megabyte.
        checkup_ = Checkup();
    }
    const std::vector<Hold> buttons = holds();
    std::string key = std::to_string(view_.notice) + text + (view_.notice == View::Repair ? std::to_string(checks_.repair) + ":" + std::to_string(checks_.repairPercent) : "");
    for (const Hold& h : buttons) key += h.text;
    if (view_.notice == View::Sheet) for (const std::string& l : sheetLines_) key += "\n" + l;
    if (key != noticeText_) {
        noticeText_ = key;
        Drawing d;
        if (view_.notice == View::Repair) {
            addRepair(d, checks_);
        } else if (view_.notice == View::Sheet) {
            // In mezzo al cerchio, con le righe più lunghe dove è più largo.
            float y = kMiddle - static_cast<float>(sheetLines_.size()) * 23 + 20;
            for (size_t i = 0; i < sheetLines_.size(); i++, y += 46) {
                const float reach = std::max(std::fabs(y - kMiddle), std::fabs(y - 24 - kMiddle)), room = 2 * std::sqrt(std::max(0.0f, 340 * 340 - reach * reach));
                addLabel(d, sheetLines_[i], i == 0 ? Face::Bold : Face::Medium, i == 0 ? 40 : 28, {kMiddle, y}, 1, room, i == 0 ? kWhite : kSoft, 0, kInk);
            }
        } else if (view_.notice == View::Code) {
            addLabel(d, "Codice da scrivere sul telefono", Face::Medium, 30, {kMiddle, 300}, 1, 600, kSoft, 0, kInk);
            addLabel(d, text, Face::Bold, 110, {kMiddle, 420}, 1, 640, kWhite, 0, kInk);
        } else if (view_.notice == View::Waiting || view_.notice == View::Updating || view_.notice == View::WrongVersion || view_.notice == View::Fault) {
            addLabel(d, "Minimap", Face::Bold, 64, {kMiddle, 330}, 1, 600, kWhite, 0, kInk);
            addLabel(d, text, Face::Medium, 32, {kMiddle, 400}, 1, 600, kSoft, 0, kInk);
            if (view_.notice == View::Updating) addLabel(d, "Non spegnere", Face::Medium, 28, {kMiddle, 450}, 1, 600, kSoft, 0, kInk);
        } else if (!text.empty()) {
            pill(d, text, view_.notice == View::NoAnswer ? 330 : 300, 32);
        }
        notice_ = ready(d);
        for (size_t i = 0; i < std::size(hold_); i++) {
            d.clear();
            if (i < buttons.size()) {
                const Hold& h = buttons[i];
                addRoundRect(d.rings(), h.x, h.y, h.w, h.h, h.h / 2);
                d.paint(0x262930, 255);
                const float middle = h.x + h.w / 2;
                if (h.below == nullptr) {
                    addLabel(d, h.text, Face::Medium, 26, {middle, h.y + h.h / 2 + 9}, 1, h.w - 30, kSoft, 0, kInk);
                } else {
                    addLabel(d, h.text, Face::Medium, 20, {middle, h.y + 24}, 1, h.w - 44, kSoft, 0, kInk);
                    addLabel(d, h.below, Face::Bold, 22, {middle, h.y + 48}, 1, h.w - 30, kWhite, 0, kInk);
                }
            }
            hold_[i] = ready(d);
        }
    }
    if (!notice_.empty()) shown_.push_back({&notice_, 255});
    // Tenendo premuto si schiarisce piano: si capisce che bisogna aspettare.
    for (size_t i = 0; i < buttons.size(); i++) {
        const bool pressing = holdSince_ != 0 && holding_ == static_cast<int>(i);
        // Quello nascosto copre una scritta: sbiadendo si leggerebbero tutte e due.
        if (pressing || !buttons[i].hidden) shown_.push_back({&hold_[i], pressing && !buttons[i].hidden ? 255 - static_cast<int>(std::min<uint32_t>(now - holdSince_, buttons[i].ms) * 150 / buttons[i].ms) : 255});
    }
}

std::vector<Screen::Hold> Screen::holds() const {
    if (view_.notice == View::Waiting && paired && !session_.connected()) {
        return {{"Collega un altro telefono", nullptr, 190, 520, 340, 76, onForgetPhone}, {"Prova dello schermo", nullptr, 215, 612, 290, 54, [this] { const_cast<Screen*>(this)->checkAsked_ = true; }}};
    }
    if (view_.notice == View::Repair && checks_.repair == Checks::Offered) return {{"Tieni premuto: riscrivi", nullptr, 190, 520, 340, 76, onRepairRadio}};
    if (view_.notice != View::Check) return {};
    // Le prese passano dall'alto a sinistra, in basso, a destra.
    const auto turned = [this] { const_cast<Screen*>(this)->turnTo((turn_ + 1) & 3); };
    if (!onSpeed) return {{"Tieni premuto: gira l'immagine", nullptr, 160, 592, 400, 58, turned}};
    std::vector<Hold> all = {{"Tieni premuto:", "gira l'immagine", 154, 590, 202, 60, turned}, {"Tieni premuto:", "prova velocità", 364, 590, 202, 60, onSpeed}};
    if (onSwitchWriter && !checks_.writes.empty()) all.push_back({"Ancora: cambio e riparto", nullptr, 140, Checkup::kFootTop, 440, Checkup::kFootHigh, onSwitchWriter, 6000, true});
    return all;
}

int Screen::holdAt(float x, float y) const {
    const std::vector<Hold> all = holds();
    for (size_t i = 0; i < all.size(); i++) if (hit(x, y, all[i].x, all[i].y, all[i].w, all[i].h)) return static_cast<int>(i);
    return -1;
}

/** Un tasto appena comparso non eredita il dito dell'altro: uno di questi riscrive la radio, e da lì non si torna indietro. */
void Screen::watchHold(uint32_t now) {
    const std::vector<Hold> all = holds();
    const char* const hold = all.empty() ? nullptr : all.front().text;
    if (hold == holdShown_) return;
    holdShown_ = hold;
    holdShownAt_ = now;
    holdSince_ = 0;
    holdLifted_ = false;
}

// ---------------------------------------------------------------- dito

void Screen::turnTo(uint8_t quarters) {
    if (quarters == turn_) return;
    turn_ = quarters & 3;
    if (onTurn) onTurn(turn_);
}

void Screen::finger(bool down, float x, float y, uint32_t now) {
    if (upsideDown()) {
        x = kSide - 1 - x;
        y = kSide - 1 - y;
    }
    if ((turn_ & 1) != 0) x = std::exchange(y, kSide - 1 - x);
    if (!down) for (auto& [action, a] : arms_) a.lifted = true;
    const bool pressed = down && !down_, released = !down && down_;
    down_ = down;

    if (down) {
        touched_ = true;
        fingerAt_ = {x, y};
    }

    // Conta solo un dito che si è alzato davvero dopo che il tasto è comparso, e che ci resta sopra. Il chip del tocco ogni tanto perde un dito fermo per un attimo.
    watchHold(now);
    if (down) {
        const int on = holdAt(x, y);
        if (pressed && holdLifted_ && now - holdShownAt_ >= kNewTokenMs && on >= 0) {
            holdSince_ = now == 0 ? 1 : now;
            holding_ = on;
        }
        if (holdSince_ != 0 && on != holding_) holdSince_ = 0;
        downAt_ = now;
        holdLifted_ = false;
    } else {
        holdSince_ = 0;
        if (now - downAt_ >= kLiftMs) holdLifted_ = true;
    }
    const std::vector<Hold> all = holdSince_ != 0 ? holds() : std::vector<Hold>();
    if (holdSince_ != 0 && holding_ < static_cast<int>(all.size()) && now - holdSince_ >= all[static_cast<size_t>(holding_)].ms) {
        holdSince_ = 0;
        if (all[static_cast<size_t>(holding_)].act) all[static_cast<size_t>(holding_)].act();
    }
    if (pressed && view_.notice == View::Sheet && onSheetTouched) onSheetTouched();

    if (pressed) {
        for (const uint8_t number : view_.groups) for (const Zone& z : ready_[number].zones) {
            if (!hit(x, y, z.x, z.y, z.w, z.h)) continue;
            const auto a = arms_.find(z.action);
            // Un tasto appena comparso, o che ha appena cambiato significato, non risponde a un dito già lì.
            if (a == arms_.end() || a->second.token != z.token || !a->second.lifted || now - a->second.since < kNewTokenMs) continue;
            held_ = z.action;
            zone_ = z;
        }
        return;
    }
    if (held_ < 0) return;
    // Il tasto è sparito o è cambiato sotto il dito, o il dito è scivolato fuori: non vale.
    const auto a = arms_.find(static_cast<uint8_t>(held_));
    if (a == arms_.end() || a->second.token != zone_.token || (down && !hit(x, y, zone_.x - 20, zone_.y - 20, zone_.w + 40, zone_.h + 40))) {
        held_ = -1;
        return;
    }
    if (released) {
        held_ = -1;
        session_.touch(zone_.action, zone_.token, now);
    }
}

// ---------------------------------------------------------------- disegno

void Screen::draw(Raster& raster, uint32_t* pixels, Phases* phases) const {
    const int top = raster.top(), rows = raster.rows();
    uint32_t since = phases != nullptr && phases->clock != nullptr ? phases->clock() : 0;
    const auto spent = [&](uint32_t Phases::*where) { if (phases != nullptr) phases->add(where, since); };
    if (!drawMap_) {
        raster.clear(kNight, pixels);
    } else {
        for (int k = 0; k < rows; k++) {
            // Fuori dal cerchio lo schermo non c'è.
            const float dy = static_cast<float>(top + k) + 0.5f - kMiddle;
            const int half = static_cast<int>(std::ceil(std::sqrt(std::max(0.0f, kMiddle * kMiddle - dy * dy)))), x = kSide / 2 - half;
            const int32_t y = top + k;
            uint32_t* const row = pixels + static_cast<ptrdiff_t>(k) * kSide;
            std::fill(row, row + x, kNight);
            std::fill(row + x + 2 * half, row + kSide, kNight);
            scene_->sheet->sample(row + x, 2 * half, u_ - dv_ * y + du_ * x, v_ + du_ * y + dv_ * x, du_, dv_, outside_);
        }
        spent(&Phases::map);
        frame_.draw(raster, pixels);
        if (dim_ > 0) raster.cover(0, dim_, pixels);
    }
    spent(&Phases::lines);
    const Strip s = {pixels, kSide, top, rows};
    for (const Placed& p : placed_) p.sprite->draw(s, p.at, p.alpha);
    for (const Shown& o : shown_) o.overlay->draw(s, o.alpha);
    if (spotted_) spot_.draw(s, drawnAt(fingerAt_), 255);
    spent(&Phases::signs);
}

}  // namespace minimap
