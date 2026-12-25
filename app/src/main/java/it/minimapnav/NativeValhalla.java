package it.minimapnav;

import com.valhalla.valhalla.ValhallaActor;
import com.valhalla.valhalla.http.ValhallaHttpClient;
import java.io.File;

/**
 * Valhalla compilato per Android (valhalla-mobile). È in Java perché la libreria tiene per sé, in Kotlin, la classe che passa richieste e
 * risposte come testo: quella pubblica le trasforma in oggetti, e l'app usa già il testo, uguale a quello del server in rete.
 */
final class NativeValhalla implements Valhalla {
    private final ValhallaActor actor;

    /** @param config il file di impostazioni, con la cartella delle strade. */
    NativeValhalla(File config) {
        actor = new ValhallaActor(config.getPath(), new ValhallaHttpClient());
    }

    @Override public String route(String request) { return actor.route(request); }
    @Override public void close() { actor.close(); }
}
