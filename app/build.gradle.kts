plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "cz.velometry.karoo.rr"
    compileSdk = 34

    defaultConfig {
        applicationId = "cz.velometry.karoo.rr"
        // Karoo 2 = Android 8.1 (API 27), Karoo 3 = novější; nic pod API 26 nepotřebujeme
        minSdk = 26
        targetSdk = 34
        versionCode = 15
        versionName = "0.6.3"
    }

    // Stálý klíč z proměnných prostředí (CI: tajemství KAROO_*); bez něj se i release podepíše ladicím klíčem
    // – instalace jde, ale novou verzi s jiným klíčem Android nepřijme jako aktualizaci.
    val keystore = System.getenv("KAROO_KEYSTORE")?.let { file(it) }?.takeIf { it.exists() }
    signingConfigs {
        if (keystore != null) create("stable") {
            storeFile = keystore
            storePassword = System.getenv("KAROO_KEYSTORE_PASSWORD")
            keyAlias = System.getenv("KAROO_KEY_ALIAS")
            keyPassword = System.getenv("KAROO_KEY_PASSWORD")
        }
    }
    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = if (keystore != null) signingConfigs.getByName("stable") else signingConfigs.getByName("debug")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    buildFeatures { buildConfig = true }
}

dependencies {
    implementation(project(":rrcore"))
    implementation("io.hammerhead:karoo-ext:1.1.10")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
}
