plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "it.minimapnav"
    // Lo chiede la libreria di Valhalla. Come si comporta l'app lo decide targetSdk, che resta quello di prima.
    compileSdk = 36

    defaultConfig {
        applicationId = "it.minimapnav"
        minSdk = 30
        targetSdk = 35
        versionCode = 6
        versionName = "0.6"
        // Commit da cui è stata compilata l'app, mostrato in piccolo sullo schermo. Chi la firma lavora su una copia dei file, in
        // un altro repository, e il commit giusto lo passa con APP_COMMIT.
        val commit = System.getenv("APP_COMMIT") ?: System.getenv("GITHUB_SHA")
        // Il motore dei percorsi sul telefono pesa: solo per i processori dei telefoni di oggi e dell'emulatore.
        ndk { abiFilters += listOf("arm64-v8a", "x86_64") }
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        // Percorsi, ricerca e mappa da scaricare. Nelle prove si passano gli indirizzi di un motore finto o in locale, per non disturbare i
        // server pubblici: solo allora si accettano anche indirizzi non protetti.
        val testRoutes = System.getenv("PROVA_PERCORSI")
        val testSearch = System.getenv("PROVA_RICERCA")
        val testMap = System.getenv("PROVA_MAPPA")
        buildConfigField("String", "ROUTES", "\"" + (testRoutes ?: "https://valhalla1.openstreetmap.de/route") + "\"")
        buildConfigField("String", "SEARCH", "\"" + (testSearch ?: "https://photon.komoot.io/api/") + "\"")
        // Dove si prende la mappa: la pubblica ogni notte scripts/mappa/prepara.sh. Qualunque sito che dia i file va bene.
        buildConfigField("String", "MAP", "\"" + (testMap ?: "https://github.com/mceriani/minimap-navigator/releases/download/mappa") + "\"")
        // Google per le code: nelle prove uno finto, perché ogni richiesta vera si conta.
        val testTraffic = System.getenv("PROVA_TRAFFICO")
        buildConfigField("String", "TRAFFIC", "\"" + (testTraffic ?: "https://routes.googleapis.com/directions/v2:computeRoutes") + "\"")
        manifestPlaceholders["cleartext"] = listOf(testRoutes, testSearch, testMap, testTraffic).any { it?.startsWith("http://") == true }.toString()
        buildConfigField("String", "GIT_SHA", "\"" + (commit?.take(7) ?: "locale") + "\"")
    }

    // Serve per togliere dalla libreria di Valhalla i dati per chi la sviluppa: senza, l'app peserebbe 130 MB in più.
    System.getenv("ANDROID_NDK_LATEST_HOME")?.let { ndkVersion = file(it).name }

    // La chiave vera non sta in questo repository: chi firma l'app da installare ne passa il file con FIRMA_FILE e la password con
    // FIRMA_PASSWORD. Senza, cioè sull'emulatore e sul computer, si usa la chiave di prova che Android crea da solo.
    val secretKey = System.getenv("FIRMA_FILE")
    signingConfigs {
        if (secretKey != null) create("vera") {
            storeFile = file(secretKey)
            storePassword = System.getenv("FIRMA_PASSWORD")
            storeType = "PKCS12"
            keyAlias = "minimap"
            keyPassword = System.getenv("FIRMA_PASSWORD")
        }
    }

    buildTypes {
        // È la variante che si installa e che si prova sull'emulatore: non si può ispezionare via cavo ed è più veloce.
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName(if (secretKey != null) "vera" else "debug")
        }
    }
    buildFeatures {
        buildConfig = true
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
    testOptions {
        unitTests.all {
            it.testLogging {
                events("passed", "failed")
                showStandardStreams = true
                exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
            }
        }
    }
}

dependencies {
    // Motore che disegna la mappa (libero, licenza BSD). Le strade arrivano da OpenFreeMap (dati OpenStreetMap).
    // Variante OpenGL: la revisione ha segnalato problemi della variante Vulkan su GPU PowerVR (Pixel 10).
    implementation("org.maplibre.gl:android-sdk-opengl:13.8.0")
    // La stessa versione che usa MapLibre: serve per dargli i riquadri del telefono.
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    // Calcola i percorsi sul telefono (Valhalla 3.9.2, licenza MIT). Senza le librerie per trasformare le risposte in oggetti: non si usano.
    implementation("io.github.rallista:valhalla-mobile:0.6.6") { isTransitive = false }
    testImplementation("junit:junit:4.13.2")
    // Le prove che girano su Android vero: scripts/prova-senza-rete.sh.
    androidTestImplementation("androidx.test:runner:1.6.2")
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
    // Versione vera di org.json per le prove sul computer (quella di Android lì non funziona).
    testImplementation("org.json:json:20240303")
}
