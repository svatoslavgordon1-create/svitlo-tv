plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

val keystoreFile: String? = System.getenv("SVITLO_KEYSTORE_FILE")

android {
    namespace = "io.github.svatoslavgordon1create.svitlotv"
    compileSdk = 34

    defaultConfig {
        applicationId = "io.github.svatoslavgordon1create.svitlotv"
        minSdk = 24
        targetSdk = 34
        versionCode = (project.findProperty("versionCode") as String?)?.toInt() ?: 1
        versionName = (project.findProperty("versionName") as String?) ?: "1.0"
        // empty in public builds; the owner's private build passes -PgeminiKey=... so the key arrives preinstalled
        val geminiKey = ((project.findProperty("geminiKey") as String?) ?: "").replace("\"", "")
        buildConfigField("String", "GEMINI_KEY", "\"$geminiKey\"")
    }

    signingConfigs {
        create("release") {
            if (keystoreFile != null) {
                storeFile = file(keystoreFile)
                storeType = "pkcs12"
                storePassword = System.getenv("SVITLO_KEYSTORE_PASSWORD")
                keyAlias = System.getenv("SVITLO_KEY_ALIAS")
                keyPassword = System.getenv("SVITLO_KEYSTORE_PASSWORD")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = if (keystoreFile != null) signingConfigs.getByName("release") else signingConfigs.getByName("debug")
        }
    }

    buildFeatures {
        buildConfig = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
        // the Claude SDK uses java.time and friends: make them work on older Android TVs
        isCoreLibraryDesugaringEnabled = true
    }
    kotlinOptions {
        jvmTarget = "17"
    }
    packaging {
        resources {
            excludes += setOf(
                "META-INF/DEPENDENCIES", "META-INF/LICENSE*", "META-INF/NOTICE*", "META-INF/INDEX.LIST",
                "META-INF/*.version", "META-INF/versions/9/OSGI-INF/MANIFEST.MF", "META-INF/FastDoubleParser-*"
            )
        }
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    // official Claude SDK, for "Світло за настроєм"
    implementation("com.anthropic:anthropic-java:3.8.0")
    coreLibraryDesugaring("com.android.tools:desugar_jdk_libs:2.0.4")
}
