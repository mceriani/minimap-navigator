#pragma once

#include <deque>
#include <functional>
#include <map>
#include <memory>
#include <unordered_map>

#include "minimap/messages.h"
#include "minimap/packets.h"

namespace minimap {

/** Scrive un firmware nuovo. Sulla scheda è la memoria flash, nelle prove un finto. */
class Updater {
public:
    enum Error : uint8_t { None, NoRoom, WriteFailed, BadHash, WrongChip, WrongPlace, NotNow };
    virtual ~Updater() = default;
    /** Comincia, o riprende se è lo stesso di un invio interrotto: [written] dice da dove. */
    virtual Error begin(const UpdateBegin& m, uint32_t& written) = 0;
    virtual Error write(uint32_t at, const uint8_t* p, size_t n) = 0;
    /** Controlla tutto. Se va bene il display si riavvia poco dopo. */
    virtual Error finish() = 0;
    virtual void cancel() = 0;
};

/** I pezzi di mappa in memoria, con il nome che garantisce il contenuto: quelli già visti non si chiedono più. */
class PieceStore {
public:
    explicit PieceStore(size_t most) : most_(most) {}
    std::shared_ptr<const Piece> find(uint64_t hash);
    bool has(uint64_t hash) const { return pieces_.count(hash) != 0; }
    /** false se non c'è posto nemmeno togliendo quelli che nessuno in [keep] usa. */
    bool add(Piece&& p, const std::vector<const SceneMessage*>& keep);
    void clear() {
        pieces_.clear();
        used_ = 0;
    }
    size_t used() const { return used_; }

private:
    struct Kept {
        std::shared_ptr<const Piece> piece;
        uint64_t turn;
    };
    size_t most_, used_ = 0;
    uint64_t turn_ = 0;
    std::unordered_map<uint64_t, Kept> pieces_;
};

/** Quello che serve per disegnare una scena. Non cambia più, quindi si può passare a chi la prepara in sottofondo. */
struct SceneParts {
    /** Il collegamento da cui viene: in un altro lo stesso numero può voler dire un'altra scena. */
    uint32_t session;
    SceneMessage scene;
    std::shared_ptr<const Style> style;
    std::vector<std::shared_ptr<const Piece>> pieces;
    /** Palazzi e prati della scena di prima, finché non arrivano i suoi: stanno negli stessi punti, solo con i bordi di uno zoom poco diverso. */
    std::vector<std::shared_ptr<const Piece>> lent;
    /** true se non manca più niente, nemmeno i pezzi che potevano arrivare dopo. */
    bool whole = false;
};

struct SessionConfig {
    DeviceHello hello;
    /** Manda un pacchetto; false se la coda è piena. */
    std::function<bool(const Bytes&)> send;
    std::function<Status()> status;
    /** L'app vuole l'immagine girata di tanti quarti di giro in senso orario. */
    std::function<void(uint8_t)> turn;
    Updater* updater = nullptr;
};

/**
 * Il dialogo con il telefono: riceve i pacchetti, tiene lo stato che l'app ha mandato e richiede quello che si è perso. Non disegna e non sa che ore sono:
 * il tempo, in millisecondi, lo dà chi chiama.
 */
class Session {
public:
    explicit Session(SessionConfig config);

    /** Il collegamento c'è ed è cifrato. [most]: il pacchetto più lungo che si può mandare. */
    void connect(size_t most, uint32_t now);
    void disconnect();
    /** La versione del firmware del chip della radio, che si sa solo quando risponde. */
    void radioVersion(const std::string& v) { config_.hello.c6 = v; }
    void packetSize(size_t most) { most_ = most; }
    void packet(const uint8_t* p, size_t n, uint32_t now);
    /** Da chiamare spesso, almeno ogni 20 ms. */
    void tick(uint32_t now);

    /** Un tasto toccato. false se ce n'è già uno senza risposta. */
    bool touch(uint8_t action, uint32_t token, uint32_t now);
    /** Questa scena è sullo schermo. Si può ripetere a ogni fotogramma. */
    void shown(const SceneParts& s);
    /** Cancella tutto quello che dice dove si è. */
    void forget();

    bool connected() const { return connected_; }
    /** Il telefono ha salutato, con una versione che si capisce. */
    bool greeted() const { return greeted_ && phone_.major == kMajor; }
    bool wrongVersion() const { return greeted_ && phone_.major != kMajor; }
    const Hello& phone() const { return phone_; }

    struct KeptGroup {
        std::shared_ptr<const Group> group;
        uint16_t crc;
        uint32_t since;
    };
    const std::map<uint8_t, KeptGroup>& groups() const { return groups_; }
    /** Cambia a ogni gruppo o simbolo arrivato. */
    uint32_t groupsTurn() const { return groupsTurn_; }
    /** Da quando l'interfaccia non è quella annunciata; 0 se coincide. */
    uint32_t groupsWrongSince() const { return groupsWrong_; }
    std::shared_ptr<const Symbol> symbol(uint16_t number) const;
    /** Per l'interfaccia: solo se l'ha mandato l'app di adesso. Per un'altra lo stesso numero può essere un'altra freccia. */
    std::shared_ptr<const Symbol> groupSymbol(uint16_t number) const;
    std::shared_ptr<const Style> style() const { return style_; }

    struct Arrived {
        Pose pose;
        uint32_t at;
    };
    /** Le ultime posizioni, dalla più vecchia. */
    const std::deque<Arrived>& poses() const { return poses_; }

    /**
     * La scena da preparare, se ha i pezzi necessari e non è già stata presa così com'è. [canWait]: quella sullo schermo va ancora bene, si aspettano anche gli altri pezzi. [before]:
     * quella sullo schermo, che presta quello che manca.
     */
    std::shared_ptr<const SceneParts> takeScene(uint32_t now, const SceneParts* before = nullptr, bool canWait = false);
    const SceneMessage& wantedScene() const { return wanted_; }
    /** true se [before] è di questo collegamento e il suo stile è ancora quello di adesso, a parte le classi aggiunte. */
    bool follows(const SceneParts& before) const;
    uint16_t shownScene() const { return shown_; }

    enum class TouchState : uint8_t { None, Waiting, Answered, Unanswered };
    TouchState touchState() const { return touchState_; }
    uint32_t touchToken() const { return touchToken_; }
    /** Quando [touchState] è cambiato l'ultima volta. */
    uint32_t touchAt() const { return touchAt_; }

    /** Byte del firmware nuovo già scritti e in tutto; zero se non se ne sta ricevendo uno. */
    uint32_t updateDone() const { return updateDone_; }
    uint32_t updateSize() const { return updateSize_; }

private:
    void message(uint8_t channel, const Bytes& m, uint16_t crc, uint32_t now);
    void lost(uint8_t channel, LostReason reason, uint32_t now);
    void put(const Bytes& m) { out_.send(m, most_, config_.send); }
    void greet(const Hello& m, uint32_t now);
    void sceneArrived(SceneMessage&& m, uint32_t now);
    void tellMissing(uint32_t now);
    void checkAnnounced(uint32_t now);
    void update(Type t, Reader& r);
    bool knowsSymbols(const Group& g) const;

    SessionConfig config_;
    Assembler in_;
    Splitter out_;
    size_t most_ = 20;
    bool connected_ = false, greeted_ = false;
    Hello phone_{};

    std::shared_ptr<const Style> style_;
    struct KeptSymbol {
        std::shared_ptr<const Symbol> symbol;
        uint32_t session;
        uint32_t turn;
    };
    std::map<uint16_t, KeptSymbol> symbols_;
    uint32_t symbolsTurn_ = 0, symbolsAsked_ = 0;
    std::map<uint8_t, KeptGroup> groups_;
    uint32_t groupsTurn_ = 0;
    std::deque<Arrived> poses_;
    PieceStore pieces_;

    SceneMessage wanted_{}, before_{};
    void lend(const SceneParts& from, SceneParts& to) const;
    uint16_t shown_ = 0;
    /** Quanti pezzi della scena voluta c'erano quando è stata presa; -1 se non è ancora stata presa. */
    int taken_ = -1;
    uint32_t takenAt_ = 0, wantedAt_ = 0, pieceAt_ = 0, missingAt_ = 0;

    uint32_t groupsWrong_ = 0, sceneWrong_ = 0, groupsAsked_ = 0, sceneAsked_ = 0;
    struct Loss {
        bool waiting = false, sent = false;
        LostReason reason = LostReason::Gap;
        uint32_t at = 0;
    };
    Loss losses_[kChannels];
    uint32_t toldPosition_ = 0, toldAt_ = 0, statusAt_ = 0;

    uint16_t touchNumber_ = 0;
    TouchState touchState_ = TouchState::None;
    uint8_t touchAction_ = 0;
    uint32_t touchToken_ = 0, touchAt_ = 0, touchFrom_ = 0, touchSent_ = 0;

    bool updating_ = false;
    uint8_t updatePart_ = 0;
    uint32_t updateDone_ = 0, updateSize_ = 0, updateTold_ = 0;
};

}  // namespace minimap
