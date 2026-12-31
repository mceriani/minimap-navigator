#include "minimap/session.h"

#include <algorithm>
#include <unordered_set>

namespace minimap {

namespace {
constexpr uint32_t kTellBytes = 2048, kTellMs = 50;
constexpr uint32_t kMissingMs = 1000, kStatusMs = 2000;
constexpr uint32_t kLostEveryMs = 200;
/** La posizione passa davanti alla coda: per poco annuncia qualcosa che sta ancora arrivando. */
constexpr uint32_t kAnnouncedMs = 300, kAskAgainMs = 1000;
constexpr uint32_t kTouchAgainMs = 300, kTouchMs = 3000;
constexpr uint32_t kUpdateTell = 32 * 1024;
/** I pezzi arrivati dopo si aggiungono a gruppi: ogni volta il foglio va ridisegnato. */
constexpr uint32_t kMoreMs = 700;
/** Quanto si aspettano i pezzi non necessari finché la scena di prima va ancora bene. */
constexpr uint32_t kPatienceMs = 3000;
constexpr size_t kMostLent = 200;
constexpr size_t kPoses = 32;
/** Oltre si buttano i più vecchi, ma mai quelli con un numero basso, che servono per tutto il viaggio: auto, semafori, bandierina. */
constexpr size_t kSymbols = 256;
constexpr uint16_t kFixedSymbols = 32;

/** Un istante che vale "mai" è zero, quindi zero non può essere un istante. */
uint32_t stamp(uint32_t now) { return now == 0 ? 1 : now; }
}  // namespace

std::shared_ptr<const Piece> PieceStore::find(uint64_t hash) {
    const auto it = pieces_.find(hash);
    if (it == pieces_.end()) return nullptr;
    it->second.turn = ++turn_;
    return it->second.piece;
}

bool PieceStore::add(Piece&& p, const std::vector<const SceneMessage*>& keep) {
    if (has(p.hash)) return true;
    const size_t size = p.content.size() + 64;
    while (used_ + size > most_) {
        auto oldest = pieces_.end();
        for (auto it = pieces_.begin(); it != pieces_.end(); ++it) {
            if (oldest != pieces_.end() && it->second.turn >= oldest->second.turn) continue;
            const bool needed = std::any_of(keep.begin(), keep.end(), [&](const SceneMessage* s) {
                return std::any_of(s->pieces.begin(), s->pieces.end(), [&](const SceneMessage::Entry& e) { return e.hash == it->first; });
            });
            if (!needed) oldest = it;
        }
        if (oldest == pieces_.end()) return false;
        used_ -= oldest->second.piece->content.size() + 64;
        pieces_.erase(oldest);
    }
    used_ += size;
    const uint64_t hash = p.hash;
    pieces_[hash] = {std::make_shared<const Piece>(std::move(p)), ++turn_};
    return true;
}

Session::Session(SessionConfig config) : config_(std::move(config)), pieces_(config_.hello.pieceMemory) {}

void Session::connect(size_t most, uint32_t now) {
    disconnect();
    connected_ = true;
    most_ = std::max<size_t>(most, 20);
    in_.reset();
    out_.reset();
    toldPosition_ = 0;
    toldAt_ = statusAt_ = now;
    for (Loss& l : losses_) l = Loss();
}

void Session::disconnect() {
    connected_ = greeted_ = false;
    // Un tocco senza risposta non si ripete nel collegamento dopo: nel frattempo può voler dire un'altra cosa.
    if (touchState_ == TouchState::Waiting) touchState_ = TouchState::Unanswered;
    updating_ = false;
    updateSize_ = updateDone_ = 0;
}

void Session::forget() {
    poses_.clear();
    groups_.clear();
    groupsTurn_++;
    pieces_.clear();
    wanted_ = before_ = SceneMessage{};
    shown_ = 0;
    taken_ = -1;
}

void Session::packet(const uint8_t* p, size_t n, uint32_t now) {
    if (!connected_) return;
    const Assembler::Outcome o = in_.add(p, n);
    if (o.gap) lost(o.channel, LostReason::Gap, now);
    if (o.what == Assembler::Outcome::Lost && !o.gap) lost(o.channel, o.reason, now);
    if (o.what == Assembler::Outcome::Message) message(o.channel, in_.message(o.channel), in_.crc(o.channel), now);
    if (in_.position() - toldPosition_ >= kTellBytes) {
        toldPosition_ = in_.position();
        toldAt_ = now;
        if (greeted_) put(writeReceived(toldPosition_));
    }
}

void Session::lost(uint8_t channel, LostReason reason, uint32_t now) {
    Loss& l = losses_[channel];
    // Se ce n'è già uno che aspetta resta il primo motivo: è quello che ha fatto perdere gli altri.
    if (!l.waiting) l.reason = reason;
    l.waiting = true;
    if (l.sent && now - l.at < kLostEveryMs) return;
    l.waiting = false;
    l.sent = true;
    l.at = now;
    if (greeted_) put(writeLost(channel, l.reason));
}

void Session::message(uint8_t channel, const Bytes& m, uint16_t crc, uint32_t now) {
    const Type type = static_cast<Type>(m[0]);
    Reader r(m.data() + 1, m.size() - 1);
    if (type == Type::Hello) {
        Hello h;
        if (read(r, h)) greet(h, now);
        else lost(channel, LostReason::Content, now);
        return;
    }
    // Prima del saluto non si sa con che versione si parla.
    if (!greeted_) return;
    if (channel == 3) {
        update(type, r);
        return;
    }
    if (phone_.major != kMajor) return;
    bool good = true;
    switch (type) {
        case Type::Style: {
            auto s = std::make_shared<Style>();
            good = read(r, *s);
            if (good) style_ = std::move(s);
            break;
        }
        case Type::Symbol: {
            auto s = std::make_shared<Symbol>();
            good = read(r, *s);
            if (good) {
                const uint16_t number = s->number;
                symbols_[number] = {std::move(s), phone_.session, ++symbolsTurn_};
                groupsTurn_++;
                if (symbols_.size() > kSymbols) {
                    const auto from = symbols_.lower_bound(kFixedSymbols);
                    if (from != symbols_.end()) symbols_.erase(std::min_element(from, symbols_.end(), [](const auto& a, const auto& b) { return a.second.turn < b.second.turn; }));
                }
            }
            break;
        }
        case Type::Scene: {
            SceneMessage s;
            good = read(r, s);
            if (good) sceneArrived(std::move(s), now);
            break;
        }
        case Type::Piece: {
            Piece p;
            good = read(r, p, config_.hello.longestPiece);
            if (good) {
                // Si guarda subito se dentro è tutto in ordine: dopo, chi disegna non ha più nessuno a cui chiederlo di nuovo.
                World o;
                good = eachShape(p.content, o, [](const PieceShape&) {});
            }
            if (!good) break;
            pieceAt_ = now;
            if (!pieces_.add(std::move(p), {&wanted_, &before_})) lost(channel, LostReason::Memory, now);
            break;
        }
        case Type::Pose: {
            Pose p;
            good = read(r, p);
            if (!good) break;
            // Una sessione nuova ha un orologio nuovo: quelle di prima non servono più.
            if (!poses_.empty() && static_cast<int32_t>(p.atMs - poses_.back().pose.atMs) <= 0) poses_.clear();
            poses_.push_back({p, now});
            if (poses_.size() > kPoses) poses_.pop_front();
            checkAnnounced(now);
            break;
        }
        case Type::Turn: {
            const uint8_t turned = r.u8();
            good = !r.bad() && turned <= 1;
            if (!good) break;
            if (config_.turn) config_.turn(turned == 1);
            // L'app lo deve sapere subito, non tra due secondi.
            statusAt_ = now - kStatusMs;
            break;
        }
        case Type::Group: {
            auto g = std::make_shared<Group>();
            good = read(r, *g);
            if (!good) break;
            groupsTurn_++;
            if (g->elements.empty()) {
                groups_.erase(g->number);
            } else {
                if (!knowsSymbols(*g)) lost(channel, LostReason::Unknown, now);
                const uint8_t number = g->number;
                groups_[number] = {std::move(g), crc, now};
            }
            checkAnnounced(now);
            break;
        }
        case Type::Result: {
            TouchResult t;
            good = read(r, t);
            if (good && touchState_ == TouchState::Waiting && t.number == touchNumber_) {
                touchState_ = TouchState::Answered;
                touchAt_ = now;
            }
            break;
        }
        default:
            break;
    }
    if (!good) lost(channel, LostReason::Content, now);
}

void Session::greet(const Hello& m, uint32_t now) {
    const bool fresh = !greeted_ || m.session != phone_.session;
    phone_ = m;
    greeted_ = true;
    if (fresh) {
        // L'app manda di nuovo tutto. I pezzi restano: il nome dice che cosa contengono.
        groups_.clear();
        groupsTurn_++;
        poses_.clear();
        wanted_ = before_ = SceneMessage{};
        shown_ = 0;
        taken_ = -1;
        groupsWrong_ = sceneWrong_ = 0;
        statusAt_ = now;
        if (touchState_ == TouchState::Waiting) touchState_ = TouchState::Unanswered;
        for (Loss& l : losses_) l = Loss();
    }
    put(write(config_.hello));
}

std::shared_ptr<const Symbol> Session::symbol(uint16_t number) const {
    const auto it = symbols_.find(number);
    return it == symbols_.end() ? nullptr : it->second.symbol;
}

std::shared_ptr<const Symbol> Session::groupSymbol(uint16_t number) const {
    const auto it = symbols_.find(number);
    return it == symbols_.end() || it->second.session != phone_.session ? nullptr : it->second.symbol;
}

bool Session::knowsSymbols(const Group& g) const {
    return std::all_of(g.elements.begin(), g.elements.end(), [this](const Element& e) { return e.kind != Element::Symbol || groupSymbol(e.symbol) != nullptr; });
}

void Session::sceneArrived(SceneMessage&& m, uint32_t now) {
    if (style_ == nullptr || style_->hash != m.style) lost(1, LostReason::Unknown, now);
    if (m.number != wanted_.number) {
        if (shown_ != 0 && shown_ == wanted_.number) before_ = std::move(wanted_);
        taken_ = -1;
        wanted_ = std::move(m);
        wantedAt_ = now;
    }
    pieceAt_ = now;
    sceneWrong_ = 0;
    tellMissing(now);
    // L'app l'ha rimandata perché non sa che è già sullo schermo.
    if (shown_ == wanted_.number) put(writeShown(shown_));
}

void Session::tellMissing(uint32_t now) {
    std::vector<bool> missing(wanted_.pieces.size());
    for (size_t i = 0; i < missing.size(); i++) missing[i] = !pieces_.has(wanted_.pieces[i].hash);
    missingAt_ = now;
    put(writeMissing(wanted_.number, missing));
}

std::shared_ptr<const SceneParts> Session::takeScene(uint32_t now, const SceneParts* before, bool canWait) {
    if (wanted_.number == 0 || style_ == nullptr || style_->hash != wanted_.style) return nullptr;
    int have = 0;
    for (const SceneMessage::Entry& e : wanted_.pieces) {
        if (pieces_.has(e.hash)) have++;
        else if (e.needed) return nullptr;
    }
    if (have <= taken_) return nullptr;
    const bool whole = have == static_cast<int>(wanted_.pieces.size());
    if (taken_ >= 0 && !whole && now - takenAt_ < kMoreMs) return nullptr;
    // Se no palazzi, prati e semafori sparirebbero a ogni scena nuova, per tornare un momento dopo.
    if (taken_ < 0 && !whole && canWait && now - wantedAt_ < kPatienceMs) return nullptr;
    taken_ = have;
    takenAt_ = now;
    auto s = std::make_shared<SceneParts>();
    s->session = phone_.session;
    s->scene = wanted_;
    s->style = style_;
    s->whole = whole;
    for (const SceneMessage::Entry& e : wanted_.pieces) if (auto p = pieces_.find(e.hash)) s->pieces.push_back(std::move(p));
    if (!whole && before != nullptr && follows(*before)) lend(*before, *s);
    return s;
}

bool Session::follows(const SceneParts& before) const {
    if (style_ == nullptr || before.session != phone_.session) return false;
    const Style &a = *before.style, &b = *style_;
    if (a.hash == b.hash) return true;
    // Lo stile cresce quando compaiono forme mai viste: i passaggi di prima ci sono ancora tutti, nello stesso ordine.
    if (a.background != b.background || a.pixelsPerDp != b.pixelsPerDp) return false;
    auto it = b.passes.begin();
    for (const StylePass& p : a.passes) {
        it = std::find_if(it, b.passes.end(), [&](const StylePass& q) {
            return q.cls == p.cls && q.kind == p.kind && q.options == p.options && q.color.rgb == p.color.rgb && q.color.alpha == p.color.alpha &&
                   (p.kind != StylePass::Line || a.tables[p.table] == b.tables[q.table]);
        });
        if (it == b.passes.end()) return false;
        ++it;
    }
    return true;
}

void Session::lend(const SceneParts& from, SceneParts& to) const {
    std::unordered_set<uint64_t> listed;
    for (const SceneMessage::Entry& e : to.scene.pieces) listed.insert(e.hash);
    const auto add = [&](const std::shared_ptr<const Piece>& p) {
        if (to.lent.size() < kMostLent && listed.insert(p->hash).second) to.lent.push_back(p);
    };
    std::unordered_set<uint64_t> needed;
    for (const SceneMessage::Entry& e : from.scene.pieces) if (e.needed) needed.insert(e.hash);
    for (const auto& p : from.pieces) if (needed.count(p->hash) == 0) add(p);
    for (const auto& p : from.lent) add(p);
}

void Session::shown(const SceneParts& s) {
    const uint16_t number = s.scene.number;
    if (number == shown_ || s.session != phone_.session) return;
    // Può essere una scena di prima, finita di preparare quando ne era già arrivata un'altra: è comunque quella sullo schermo.
    if (!greeted_ || (number != wanted_.number && number != before_.number)) return;
    shown_ = number;
    if (number == wanted_.number) before_ = SceneMessage{};
    put(writeShown(number));
}

void Session::checkAnnounced(uint32_t now) {
    if (poses_.empty()) return;
    const Pose& p = poses_.back().pose;
    uint16_t crc = 0xFFFF;
    for (const auto& [number, g] : groups_) {
        const uint8_t b[3] = {number, static_cast<uint8_t>(g.crc), static_cast<uint8_t>(g.crc >> 8)};
        crc = crc16(b, 3, crc);
    }
    if (crc == p.groups) groupsWrong_ = 0;
    else if (groupsWrong_ == 0) groupsWrong_ = stamp(now);
    if (p.scene == 0 || p.scene == wanted_.number) sceneWrong_ = 0;
    else if (sceneWrong_ == 0) sceneWrong_ = stamp(now);
}

bool Session::touch(uint8_t action, uint32_t token, uint32_t now) {
    if (!greeted() || touchState_ == TouchState::Waiting) return false;
    touchNumber_++;
    touchAction_ = action;
    touchToken_ = token;
    touchState_ = TouchState::Waiting;
    touchAt_ = touchFrom_ = touchSent_ = now;
    put(writeTouch(touchNumber_, action, token));
    return true;
}

void Session::tick(uint32_t now) {
    if (!connected_ || !greeted_) return;
    if (in_.position() != toldPosition_ && now - toldAt_ >= kTellMs) {
        toldPosition_ = in_.position();
        toldAt_ = now;
        put(writeReceived(toldPosition_));
    }
    for (uint8_t c = 0; c < kChannels; c++) if (losses_[c].waiting && now - losses_[c].at >= kLostEveryMs) lost(c, losses_[c].reason, now);
    if (now - statusAt_ >= kStatusMs && config_.status) {
        statusAt_ = now;
        Status s = config_.status();
        s.scene = shown_;
        put(write(s));
    }
    if (phone_.major != kMajor) return;

    if (groupsWrong_ != 0 && now - groupsWrong_ >= kAnnouncedMs && now - groupsAsked_ >= kAskAgainMs) {
        groupsAsked_ = now;
        lost(1, LostReason::Groups, now);
    }
    if (sceneWrong_ != 0 && now - sceneWrong_ >= kAnnouncedMs && now - sceneAsked_ >= kAskAgainMs) {
        sceneAsked_ = now;
        lost(1, LostReason::Scene, now);
    }
    // Un gruppo a cui manca un simbolo non si può mostrare per intero, anche se è quello giusto.
    if (now - symbolsAsked_ >= kAskAgainMs && std::any_of(groups_.begin(), groups_.end(), [this](const auto& g) { return !knowsSymbols(*g.second.group); })) {
        symbolsAsked_ = now;
        lost(1, LostReason::Unknown, now);
    }
    if (wanted_.number != 0 && now - pieceAt_ >= kMissingMs && now - missingAt_ >= kMissingMs) {
        const bool whole = std::all_of(wanted_.pieces.begin(), wanted_.pieces.end(), [this](const SceneMessage::Entry& e) { return pieces_.has(e.hash); });
        if (!whole) tellMissing(now);
        // Senza il suo stile la scena non si può disegnare, anche se i pezzi ci sono tutti.
        if (style_ == nullptr || style_->hash != wanted_.style) {
            missingAt_ = now;
            lost(1, LostReason::Unknown, now);
        }
    }
    if (touchState_ == TouchState::Waiting) {
        if (now - touchFrom_ >= kTouchMs) {
            touchState_ = TouchState::Unanswered;
            touchAt_ = now;
        } else if (now - touchSent_ >= kTouchAgainMs) {
            touchSent_ = now;
            put(writeTouch(touchNumber_, touchAction_, touchToken_));
        }
    }
}

void Session::update(Type t, Reader& r) {
    Updater* const u = config_.updater;
    const auto fail = [&](Updater::Error e) {
        updating_ = false;
        updateSize_ = updateDone_ = 0;
        put(writeUpdate(updatePart_, 3, 0, e));
    };
    if (t == Type::UpdateBegin) {
        UpdateBegin b;
        updating_ = false;
        if (!read(r, b)) return fail(Updater::WrongPlace);
        updatePart_ = b.part;
        // Il bit della capacità dice se quella parte si può aggiornare.
        const bool allowed = b.part <= 1 && (config_.hello.capabilities >> (3 + b.part) & 1) != 0;
        if (u == nullptr || !allowed) return fail(Updater::NotNow);
        uint32_t written = 0;
        const Updater::Error e = u->begin(b, written);
        if (e != Updater::None) return fail(e);
        updating_ = true;
        updateSize_ = b.size;
        updateDone_ = updateTold_ = written;
        put(writeUpdate(updatePart_, 0, written, 0));
        return;
    }
    if (t == Type::UpdateCancel) {
        if (updating_) u->cancel();
        updating_ = false;
        updateSize_ = updateDone_ = 0;
        return;
    }
    if (!updating_) return;
    if (t == Type::UpdateBlock) {
        const uint32_t at = r.u32();
        const size_t n = r.left();
        const uint8_t* p = r.take(n);
        if (r.bad() || n == 0 || at + n > updateSize_) return fail(Updater::WrongPlace);
        // Dopo un blocco perso arrivano quelli dopo: non sono un errore, si dice da dove riprendere.
        if (at != updateDone_) {
            put(writeUpdate(updatePart_, 1, updateDone_, 0));
            return;
        }
        const Updater::Error e = u->write(at, p, n);
        if (e != Updater::None) return fail(e);
        updateDone_ += static_cast<uint32_t>(n);
        if (updateDone_ - updateTold_ >= kUpdateTell || updateDone_ == updateSize_) {
            updateTold_ = updateDone_;
            put(writeUpdate(updatePart_, 1, updateDone_, 0));
        }
    } else if (t == Type::UpdateEnd) {
        if (updateDone_ != updateSize_) {
            put(writeUpdate(updatePart_, 1, updateDone_, 0));
            return;
        }
        const Updater::Error e = u->finish();
        if (e != Updater::None) return fail(e);
        updating_ = false;
        put(writeUpdate(updatePart_, 2, updateSize_, 0));
    }
}

}  // namespace minimap
