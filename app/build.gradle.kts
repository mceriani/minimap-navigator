plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "it.minimapnav"
    compileSdk = 35

    defaultConfig {
        applicationId = "it.minimapnav"
        minSdk = 30
        targetSdk = 35
        versionCode = 4
        versionName = "0.4"
        // Commit da cui è stata compilata l'app, mostrato in piccolo sullo schermo. Chi la firma lavora su una copia dei file, in
        // un altro repository, e il commit giusto lo passa con APP_COMMIT.
        val commit = System.getenv("APP_COMMIT") ?: System.getenv("GITHUB_SHA")
        // Percorsi e ricerca. Nelle prove si passano gli indirizzi di un motore finto o in locale, per non disturbare i server pubblici: solo
        // allora si accettano anche indirizzi non protetti.
        val testRoutes = System.getenv("PROVA_PERCORSI")
        val testSearch = System.getenv("PROVA_RICERCA")
        buildConfigField("String", "ROUTES", "\"" + (testRoutes ?: "https://valhalla1.openstreetmap.de/route") + "\"")
        buildConfigField("String", "SEARCH", "\"" + (testSearch ?: "https://photon.komoot.io/api/") + "\"")
        manifestPlaceholders["cleartext"] = (testRoutes ?: testSearch ?: "https").startsWith("http://").toString()
        buildConfigField("String", "GIT_SHA", "\"" + (commit?.take(7) ?: "locale") + "\"")
    }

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
    // Conti sulle aree (unire strade, arrotondare isolati) per la vista inclinata. Java puro, licenza EPL 2.0 oppure EDL 1.0.
    implementation("org.locationtech.jts:jts-core:1.20.0")
    testImplementation("junit:junit:4.13.2")
    // Versione vera di org.json per le prove sul computer (quella di Android lì non funziona).
    testImplementation("org.json:json:20240303")
}
