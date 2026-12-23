package it.minimapnav

/**
 * Testi mostrati alla voce "Licenze" del menu, in quest'ordine: i dati della mappa, poi MapLibre con le librerie Android che
 * porta con sé e quelle dentro il suo motore, infine JTS. I due di MapLibre sono i file che pubblica lei per questa versione
 * (platform/android/LICENSE.md e LICENSES.core.md): vanno aggiornati insieme alla libreria.
 */
val LICENSE_FILES = listOf(
    "licenze/NOTICE.txt",
    "licenze/maplibre-android-13.8.0.txt",
    "licenze/maplibre-motore-13.8.0.txt",
    "licenze/jts-1.20.0.txt",
)
