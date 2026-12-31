#pragma once

#include "minimap/boots.h"

/**
 * L'avvio, passo per passo: scrive nei messaggi quanta memoria resta, tiene a mente dove si è arrivati e, se il display si ferma, che cosa l'ha fermato. Alla
 * terza partenza finita male il programma non riprova più da capo: [minimal]. Il conto è [minimap::Boots].
 */
namespace boot {

/** Prima di ogni altra cosa. */
void start();
/** È arrivata la corrente o si è premuto RESET: non è un riavvio da solo. */
bool fresh();
/** Un numero diverso per ogni programma. */
uint32_t program();

/** Tre partenze finite male: si accende solo il minimo. [bare]: si è fermato anche quello, restano solo i messaggi sul cavo. */
bool minimal();
bool bare();
/** Il pannello ha fermato anche il modo minimo: non lo si tocca più. */
bool dark();
/** Il passo a cui si era fermata l'ultima partenza finita male, e che cosa è successo su una riga sola. Vuoto se l'ultima era andata bene. */
minimap::Boots::Step failed();
const char* cause();
/** L'ultima partenza è finita per colpa della radio, a quanto si sa. */
bool radioFell();

/** Comincia un passo. [care]: chi conta le prove se ci si ferma qui. */
void at(minimap::Boots::Step step, minimap::Boots::Care care = minimap::Boots::Mine);
/** Quanta memoria resta, nei messaggi. */
void memory(const char* when);
/** Finché esiste, chi lo ha creato sta usando la radio: se si ferma o si blocca lì dentro la colpa non è sua. */
class InRadio {
public:
    InRadio();
    ~InRadio();
    InRadio(const InRadio&) = delete;
    InRadio& operator=(const InRadio&) = delete;
};
/** Tutto è in funzione da abbastanza tempo: le partenze di prima non contano più. */
void stable();

/** Così non si può andare avanti: si riparte, e questa partenza conta fra quelle finite male. */
[[noreturn]] void fail(const char* what);
/** Un riavvio voluto. */
[[noreturn]] void restart();

}  // namespace boot
