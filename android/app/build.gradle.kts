plugins {
    id("com.android.application")
}

// Versione dell'app: la stessa del plugin (buildspec.json) per tenerle allineate.
val appVersion: String = run {
    val spec = rootProject.file("../buildspec.json").readText()
    Regex("\"version\"\\s*:\\s*\"(\\d+\\.\\d+\\.\\d+)\"\\s*,\\s*\"author\"").find(spec)?.groupValues?.get(1) ?: "0.0.1"
}
// Versione per il Play Store (gradle bundleRelease -Pplay=true): niente aggiornamento automatico dell'app,
// che su Google Play non è permesso (gli aggiornamenti arrivano dal Play Store).
val playBuild: Boolean = (findProperty("play") as String?) == "true"
val appVersionCode: Int = appVersion.split(".").map { it.toInt() }.let { it[0] * 10000 + it[1] * 100 + it[2] }

android {
    namespace = "com.kappagprime.primebroadcaster"
    compileSdk = 37

    defaultConfig {
        applicationId = "com.kappagprime.primebroadcaster"
        minSdk = 29
        targetSdk = 37
        versionCode = appVersionCode
        versionName = appVersion
        // Aggiornamenti: commit compilato e canale («prova» dai rami di lavoro, «ultima» da main)
        buildConfigField("String", "COMMIT", "\"${System.getenv("GITHUB_SHA") ?: ""}\"")
        buildConfigField("boolean", "PLAY", playBuild.toString())
        buildConfigField("String", "CHANNEL", "\"${if (System.getenv("GITHUB_REF_NAME") == "main") "ultima" else "prova"}\"")
        ndk {
            // Per ora solo i telefoni a 64 bit (Pixel compresi): APK più leggero.
            abiFilters += listOf("arm64-v8a")
            // nomi delle funzioni native dentro il file del Play Store: i blocchi segnalati da Google si leggono
            debugSymbolLevel = "SYMBOL_TABLE"
        }
    }

    signingConfigs {
        create("release") {
            val ks = System.getenv("PB_KEYSTORE_FILE")
            if (!ks.isNullOrEmpty()) {
                storeFile = file(ks)
                storePassword = System.getenv("PB_KEYSTORE_PASSWORD")
                keyAlias = System.getenv("PB_KEY_ALIAS")
                keyPassword = System.getenv("PB_KEY_PASSWORD")
            }
        }
    }

    buildTypes {
        getByName("release") {
            // via il codice e le risorse delle librerie che l'app non usa (regole in proguard-rules.pro)
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = if (System.getenv("PB_KEYSTORE_FILE").isNullOrEmpty())
                signingConfigs.getByName("debug") else signingConfigs.getByName("release")
        }
    }

    // aggiornamento automatico (permesso, ricevitore, condivisione del file) solo fuori dal Play Store
    if (!playBuild) {
        sourceSets.getByName("main").manifest.srcFile("src/main/AndroidManifest.xml")
        sourceSets.getByName("release").manifest.srcFile("src/github/AndroidManifest.xml")
        sourceSets.getByName("debug").manifest.srcFile("src/github/AndroidManifest.xml")
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        buildConfig = true
    }

    packaging {
        jniLibs {
            useLegacyPackaging = false
        }
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.17.0")
    implementation("androidx.appcompat:appcompat:1.7.1")
    implementation("com.google.android.material:material:1.12.0")
    // WebSocket per la regia e per la chat di Twitch
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    // Diretta dal telefono: invio RTMPS a Twitch (con riconnessione automatica)
    implementation("com.github.pedroSG94.RootEncoder:rtmp:2.8.2")
    // Invio al PC in SRT (rete «IRL»: regge le reti che perdono pacchetti, poi il bonding Wi-Fi + 4G)
    // SRT vero (libsrt di Haivision) per l'invio IRL
    implementation("io.github.thibaultbee.srtdroid:srtdroid-core:1.10.1")
}
