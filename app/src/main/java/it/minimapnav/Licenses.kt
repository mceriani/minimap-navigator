package it.minimapnav

/**
 * Testi mostrati alla voce "Licenze" del menu, in quest'ordine: i dati della mappa, poi MapLibre con le librerie Android che
 * porta con sé e quelle dentro il suo motore, poi il calcolo dei percorsi e i caratteri. Quelli di MapLibre sono i file pubblicati da MapLibre per questa versione
 * (platform/android/LICENSE.md e LICENSES.core.md): vanno aggiornati insieme alla libreria.
 */
val LICENSE_FILES = listOf(
    "licenze/NOTICE.txt",
    "licenze/maplibre-android-13.8.0.txt",
    "licenze/maplibre-motore-13.8.0.txt",
    "licenze/valhalla-e-caratteri.txt",
)
