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
        versionCode = 3
        versionName = "0.3"
        // Commit da cui è stata compilata l'app, mostrato in piccolo sullo schermo.
        buildConfigField("String", "GIT_SHA", "\"" + (System.getenv("GITHUB_SHA")?.take(7) ?: "locale") + "\"")
    }

    // La chiave vera è app/firma.p12, chiusa con una password che sta solo nei segreti di GitHub: la usa solo il lavoro che
    // pubblica (vedi build.yml). Senza,
    // cioè sui rami, sull'emulatore e sul computer, si firma con la chiave di prova che Android crea da solo.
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
    testImplementation("junit:junit:4.13.2")
    // Versione vera di org.json per le prove sul computer (quella di Android lì non funziona).
    testImplementation("org.json:json:20240303")
}
