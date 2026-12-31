#pragma once

#include <functional>
#include <map>
#include <memory>
#include <mutex>

#include "minimap/checkup.h"
#include "minimap/overlay.h"
#include "minimap/phases.h"
#include "minimap/playback.h"
#include "minimap/scene.h"
#include "minimap/session.h"

namespace minimap {

/**
 * Lo schermo: decide che cosa si vede in ogni istante e lo disegna. Tre lavori, che sulla scheda stanno in processi diversi:
 * [plan] prepara il fotogramma e va chiamato da chi usa anche [session]; [draw] lo disegna a strisce, anche due alla volta; [build] prepara una mappa nuova
 * in sottofondo.
 */
class Screen {
public:
    static constexpr int kSide = 720;
    /** Il foglio della mappa: più grande dello schermo, perché l'auto si muove e gira prima che ne arrivi un altro. */
    static constexpr int kSheet = 1024;

    /** [sheets] sono due pezzi di memoria grande, ognuno di [Sheet::pixels] pixel per un foglio di lato [kSheet]. */
    Screen(SessionConfig config, uint32_t* sheets[2]);

    Session& session() { return session_; }

    /** Il dito, in pixel dello schermo. Da chiamare a ogni lettura, anche quando non c'è. */
    void finger(bool down, float x, float y, uint32_t now);
    /** Il codice da scrivere sul telefono per collegarsi, o vuoto. */
    void pairing(const std::string& code) { code_ = code; }
    /** Un guasto del display che non passa da solo, o vuoto. */
    void fault(const std::string& what) { fault_ = what; }
    /** Quello che il display sa di sé: si vede finché nessun telefono è abbinato. */
    void checks(const Checks& c) { checks_ = c; }
    /**
     * Di quanti quarti di giro in senso orario è girata l'immagine, da 0 a 3, secondo da che parte stanno le prese: in alto, a sinistra, in basso, a destra di chi guarda.
     * Il quarto di giro si disegna già girato, dal prossimo [plan]: portare al pannello un'immagine dritta scrivendola per colonne vorrebbe dire saltare da un capo
     * all'altro della memoria esterna. Il mezzo giro non costa niente e lo fa chi la porta al pannello, con [packRow], se [upsideDown]. Il tocco si gira da solo.
     * [onTurn] è chiamata quando cambia, dallo schermo o dall'app: va tenuta da parte per la prossima accensione.
     */
    void turn(uint8_t quarters) { turn_ = quarters & 3; }
    uint8_t turn() const { return turn_; }
    bool upsideDown() const { return (turn_ & 2) != 0; }
    std::function<void(uint8_t)> onTurn;
    /** Chiamata quando si tiene premuto "Collega un altro telefono". */
    std::function<void()> onForgetPhone;
    /** Chiamata quando si tiene premuto il tasto che riscrive la radio. */
    std::function<void()> onRepairRadio;
    /** Se c'è, nella prova dello schermo compare anche il tasto della prova di velocità. */
    std::function<void()> onSpeed;
    /**
     * Se c'è, nella prova dello schermo la riga del programma si può tenere premuta, più a lungo degli altri tasti: cambia chi porta l'immagine al pannello. Un tasto vero
     * non serve: lo usa solo chi sa che c'è.
     */
    std::function<void()> onSwitchWriter;
    /** Righe da mostrare al posto di tutto il resto, la prima più grande: la prova di velocità. Un tocco chiama [onSheetTouched]. */
    void sheet(std::vector<std::string> lines) { sheetLines_ = std::move(lines); }
    std::function<void()> onSheetTouched;
    /** Rifà il foglio della mappa anche se quello che c'è andrebbe ancora bene: per misurare quanto pesa mentre si disegna. */
    void redo() { redo_ = true; }
    /** C'è già un telefono abbinato: si può cambiare. */
    bool paired = false;

    /** Prepara il prossimo fotogramma. */
    void plan(uint32_t now);
    /** Disegna una striscia del fotogramma preparato. [raster] è largo [kSide]. */
    void draw(Raster& raster, uint32_t* pixels, Phases* phases = nullptr) const;
    /** Il fotogramma preparato è diverso dall'ultimo passato a [shown]: se no quello che si vede va già bene. */
    bool changed() const { return look_ != shownLook_; }
    /** Il fotogramma preparato è arrivato sul pannello. */
    void shown() { shownLook_ = look_; }
    /** Sul pannello è andato qualcos'altro: il prossimo fotogramma va disegnato comunque. */
    void hidden() { shownLook_.clear(); }
    /** true se quello che si vede cambia da solo, quindi conviene disegnare di continuo. */
    bool lively() const { return lively_; }
    /** Da 0 a 100. */
    int brightness() const { return brightness_; }

    /** Prepara una mappa, se ce n'è una da fare. Può durare qualche decimo di secondo. false se non c'era niente. */
    bool build();

    /** Che cosa si sta mostrando, per le prove. */
    struct View {
        /** Che cosa dice lo schermo sulla sua situazione. */
        enum Notice : uint8_t { None, Waiting, Code, WrongVersion, Lost, Coming, NoAnswer, Updating, Fault, Check, Repair, Sheet } notice = Waiting;
        bool map = false, dim = false, guidance = false, route = false, greyCar = false;
        uint16_t scene = 0;
        /** I gruppi che si vedono. */
        std::vector<uint8_t> groups;
        float zoom = 0, heading = 0, doneDm = 0;
        /** Quanta parte del raggio del cerchio sporge dalla mappa arrivata: 0 se è tutto coperto. */
        float bare = 0;
        World at{};
    };
    const View& view() const { return view_; }

private:
    struct Zone {
        float x, y, w, h;
        uint8_t action;
        uint32_t token;
    };
    /** Un gruppo dell'app già disegnato. */
    struct Ready {
        std::shared_ptr<const Group> group;
        uint32_t turn = 0;
        Overlay overlay;
        std::vector<Zone> zones, free;
    };
    struct Placed {
        const Sprite* sprite;
        Pt at;
        int alpha;
    };
    struct Seen {
        float alpha = 0;
        uint32_t at = 0;
        bool shown = false;
        uint32_t what = 0;
        World world{};
    };
    struct Label {
        Sprite sprite;
        uint32_t used = 0;
    };

    void situation(uint32_t now);
    /** Quanto il cerchio visto da [m] sporge dalla mappa di [s], in parti del raggio; e quanti pixel ci sono tra due punti. */
    float bare(const MapScene& s, const Moment& m) const;
    float pixelsBetween(World a, World b, float zoom) const;
    void map(const Moment& m, uint32_t now);
    void overlays(uint32_t now);
    void vectors(const Moment& m);
    /** Un segno che c'era già, spostato di poco, resta visibile com'era. */
    void inherit(Seen& e, float pixelsPerUnit) const;
    /** Quanto si ingrandisce la scena per lo zoom di adesso. */
    float scaleAt(const Moment& m) const;
    void place(const Moment& m, uint32_t now);
    void order(const Moment& m);
    void notice(uint32_t now);
    const Sprite* sprite(const MapScene::Sign& s, bool mayMake);
    void prepareGroup(Ready& r, const std::shared_ptr<const Group>& g);
    void dress(Drawing& d, const Element& e) const;
    bool guidanceWorks(uint32_t now) const;

    Session session_;
    Playback playback_;
    View view_;
    bool lively_ = false;
    int brightness_ = 100;

    // --- Situazione
    bool everLive_ = false, live_ = false;
    uint32_t liveAt_ = 0, connectedAt_ = 0, planned_ = 0;
    uint32_t invalidSince_ = 0;
    bool hasMoment_ = false;
    Moment moment_{};
    /** Dov'è l'auto secondo il telefono: di solito è [moment_], ma dopo un salto lontano si aspetta la mappa di lì. */
    Moment aim_{};
    uint32_t heldAt_ = 0;
    std::string code_, fault_;
    Checks checks_;
    Checkup checkup_;
    /** Un dito ha già toccato lo schermo, e dov'è adesso. */
    bool touched_ = false, spotted_ = false;
    Pt fingerAt_{};

    // --- Verso
    uint8_t turn_ = 0;
    /** Il fotogramma preparato, e tutto quello che è già disegnato, sono girati di un quarto. */
    bool quarter_ = false;
    void turnTo(uint8_t quarters);
    /** Da dove si vede a dove si disegna. */
    Pt drawnAt(Pt p) const { return quarter_ ? Pt{kSide - p.y, p.x} : p; }
    /** Un disegno in pixel dello schermo, pronto da copiare. */
    Overlay ready(Drawing& d) const;

    // --- Mappa: la scena che si vede, e quella che si prepara
    std::shared_ptr<const MapScene> scene_;
    struct Order {
        std::shared_ptr<const SceneParts> parts;
        World centre;
        int sheet;
    };
    std::mutex mutex_;
    std::unique_ptr<Order> order_;
    std::shared_ptr<const MapScene> done_;
    bool building_ = false;
    std::atomic<bool> stop_{false};
    std::unique_ptr<Sheet> sheets_[2];
    Raster builder_;
    /** L'ultima scena presa dalla sessione. */
    std::shared_ptr<const SceneParts> wanted_;

    // --- Fotogramma
    bool drawMap_ = false;
    int dim_ = 0;
    int32_t u_ = 0, v_ = 0, du_ = 0, dv_ = 0;
    uint32_t outside_ = 0;
    Drawing vectors_;
    Frame frame_;
    std::vector<Placed> placed_;
    struct Shown {
        const Overlay* overlay;
        int alpha;
    };
    std::vector<Shown> shown_;
    /** Tutto quello da cui dipende il fotogramma preparato, e lo stesso dell'ultimo mostrato. */
    std::vector<uint32_t> look_, shownLook_;
    /** Quante mappe si sono viste: due fogli diversi possono avere lo stesso numero di scena. */
    uint32_t scenes_ = 0;
    void remember();
    std::vector<std::string> sheetLines_;
    std::map<uint8_t, Ready> ready_;
    std::map<uint32_t, Seen> seen_;
    std::map<uint64_t, Label> labels_;
    std::vector<Zone> free_;
    Overlay car_, greyCar_, notice_, pressed_, hold_[3];
    Sprite spot_;
    std::shared_ptr<const Symbol> carSymbol_;
    int16_t carAt_[2] = {};
    std::string noticeText_;
    const void* style_ = nullptr;

    // --- Dito
    bool down_ = false;
    int held_ = -1;
    uint32_t heldSince_ = 0;
    struct Arm {
        uint32_t token = 0, since = 0;
        bool lifted = false, known = false;
    };
    /** Per ogni azione: da quando c'è quel gettone, e se il dito si è alzato da allora. */
    std::map<uint8_t, Arm> arms_;
    Zone zone_{};
    /** I tasti da tenere premuti di questo fotogramma: che cosa c'è scritto, [below] sotto se sta su due righe, e dove. */
    struct Hold {
        const char* text;
        const char* below;
        float x, y, w, h;
        std::function<void()> act;
        /** Per quanto va tenuto premuto. [hidden]: si vede solo mentre lo si preme. */
        uint32_t ms = 3000;
        bool hidden = false;
    };
    std::vector<Hold> holds() const;
    /** Quale dei tasti è sotto (x, y), o -1. */
    int holdAt(float x, float y) const;
    /** Quale si sta premendo, e da quando. */
    int holding_ = -1;
    uint32_t holdSince_ = 0;
    /** Il tasto da tenere premuto che si vede, da quando, e l'ultima volta che il dito è stato giù. */
    const char* holdShown_ = nullptr;
    uint32_t holdShownAt_ = 0, downAt_ = 0;
    bool holdLifted_ = false;
    void watchHold(uint32_t now);
    /** Chi ha già un telefono abbinato ha chiesto di vedere la prova dello schermo. */
    bool checkAsked_ = false;
    bool redo_ = false;
};

}  // namespace minimap
