#pragma once

#include <cstdint>

/**
 * La PPA, la parte del chip fatta per spostare immagini: porta una striscia dalla memoria del chip all'immagine del pannello, da 4 a 3 byte per pixel e se serve girata
 * di mezzo giro, mentre i due processori disegnano già la successiva. Loro per scrivere nella memoria esterna devono prima leggere quello che c'è, e aspettano; lei no.
 *
 * Quello che fa è esattamente [minimap::packRow]. Prima di usarla si controlla all'accensione che i byte siano gli stessi; se non lo sono, se non risponde o se dà un
 * errore più tardi, si torna per sempre ai processori: l'immagine è la stessa, solo più lenta.
 */
namespace writer {

/** Quanti disegnano insieme: ognuno ha la sua coda. */
constexpr int kWho = 2;

/**
 * Accende la PPA, la prova e la cronometra. Non ferma mai niente: dà che cosa non va, o nullptr se la si usa. [deaf]: il pannello resta senza pixel anche quando nessuno
 * disegna, quindi quel segno non dice niente di lei e non lo si guarda.
 */
const char* start(bool deaf);
/** Quello che dà [start] se il pannello è rimasto senza pixel mentre lei lavorava. */
extern const char* const kStarves;

/** La si usa. [use] la spegne o la riaccende, per confrontare; non la riaccende se non funziona. */
bool on();
void use(bool wanted);
/** Non ha risposto: non si usa più. */
void broken(const char* why);

/**
 * Comincia a portare [rows] righe da [strip] all'immagine [image], che si vedranno da [top] in giù. Quando ha finito chiama [done] con [what], da un'interruzione. [strip]
 * fino ad allora non si tocca. false se non è partita, e allora [done] non arriva.
 */
bool send(int who, const uint32_t* strip, uint8_t* image, int top, int rows, bool turned, void* what);
/** Chi va avvisato alla fine di ogni striscia. Restituisce true se ha svegliato qualcuno di più importante. */
extern bool (*done)(void* what);

}  // namespace writer
